package com.example.conversationtitle.service;

import com.example.conversationtitle.agent.ConversationTitleAgent;
import com.example.conversationtitle.agent.TitleGeneration;
import com.example.conversationtitle.agent.TitleSanitizer;
import com.example.conversationtitle.agent.Transcript;
import com.example.conversationtitle.config.TitleAgentProperties;
import com.example.conversationtitle.store.ConversationTitle;
import com.example.conversationtitle.store.ConversationTitleStore;
import com.example.conversationtitle.store.TitleSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Wires the title sub-agent to the stored conversations and decides when it
 * runs. The main agent only talks to this class.
 *
 * <p>
 * Trigger policy for {@link #onTurnCompleted} and {@link #titleAfterTurn}: call
 * the model the first time a conversation is seen, again for a fallback title
 * once {@code fallback-retry-after} has passed, and otherwise every
 * {@code refresh-interval} new messages (0 = never refresh). While a
 * conversation is being titled, further after-turn calls for it are absorbed.
 * {@link #summarizeConversation} ignores all of that by design: it is the
 * explicit "retitle this now" entry point.
 */
@Service
public class ConversationTitleService {

    private static final Logger log = LoggerFactory.getLogger(ConversationTitleService.class);

    private final ConversationTitleAgent titleAgent;

    private final ConversationTitleStore titleStore;

    private final ChatMemoryRepository chatMemoryRepository;

    private final TitleAgentProperties properties;

    private final Clock clock;

    /** Conversations whose title is being generated right now. */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    public ConversationTitleService(ConversationTitleAgent titleAgent, ConversationTitleStore titleStore,
            ChatMemoryRepository chatMemoryRepository, TitleAgentProperties properties, Clock clock) {
        this.titleAgent = titleAgent;
        this.titleStore = titleStore;
        this.chatMemoryRepository = chatMemoryRepository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Call after each turn of a conversation stored in the shared chat memory.
     * Returns immediately; the title is (re)generated on a background thread
     * when the trigger policy says so. Failures are logged, never thrown.
     */
    @Async("titleExecutor")
    public void onTurnCompleted(String conversationId) {
        try {
            titleAfterTurn(conversationId);
        }
        catch (RuntimeException ex) {
            log.error("Failed to title conversation {}", conversationId, ex);
        }
    }

    /**
     * Same trigger policy as {@link #onTurnCompleted}, but synchronous: returns
     * the title as it stands after applying the policy, which may be an
     * existing one.
     * @return empty when the conversation has no messages yet
     */
    public Optional<ConversationTitle> titleAfterTurn(String conversationId) {
        List<Message> messages = chatMemoryRepository.findByConversationId(conversationId);
        if (messages.isEmpty()) {
            log.debug("Conversation {} has no messages yet, nothing to title", conversationId);
            return Optional.empty();
        }
        Optional<ConversationTitle> existing = titleStore.find(conversationId);
        if (existing.isPresent() && !shouldRegenerate(existing.get(), messages.size(), Instant.now(clock))) {
            return existing;
        }
        if (!inFlight.add(conversationId)) {
            log.debug("Title for conversation {} is already being generated", conversationId);
            return existing;
        }
        try {
            return Optional.of(generate(conversationId, messages));
        }
        finally {
            inFlight.remove(conversationId);
        }
    }

    /**
     * Regenerates the title of a conversation stored in the shared chat memory,
     * ignoring the trigger policy.
     * @return empty when the conversation has no messages yet
     */
    public Optional<ConversationTitle> summarizeConversation(String conversationId) {
        List<Message> messages = chatMemoryRepository.findByConversationId(conversationId);
        return messages.isEmpty() ? Optional.empty() : Optional.of(generate(conversationId, messages));
    }

    /** Background version of {@link #summarizeConversation(String)}. */
    @Async("titleExecutor")
    public CompletableFuture<ConversationTitle> summarizeConversationAsync(String conversationId) {
        CompletableFuture<ConversationTitle> result = summarizeConversation(conversationId)
                .map(CompletableFuture::completedFuture)
                .orElseGet(() -> CompletableFuture.failedFuture(new IllegalStateException(
                        "Conversation " + conversationId + " has no messages")));
        // Fire-and-forget callers never look at the future: log the failure here.
        // One line without the stack trace: "conversation has no messages" is
        // a condition to warn about, not a fault.
        result.exceptionally(ex -> {
            log.warn("Failed to title conversation {}: {}", conversationId, ex.toString());
            return null;
        });
        return result;
    }

    /** Titles the given messages without storing anything. */
    public ConversationTitle summarizeMessages(List<Message> messages) {
        return generate(null, messages);
    }

    /** Titles the given messages and stores the result under the conversation id. */
    public ConversationTitle summarizeMessages(String conversationId, List<Message> messages) {
        return generate(conversationId, messages);
    }

    public Optional<ConversationTitle> find(String conversationId) {
        return titleStore.find(conversationId);
    }

    /** Latest titles first, filtered by a case-insensitive substring of the title. */
    public List<ConversationTitle> search(String query, int limit) {
        return titleStore.search(query, limit);
    }

    /** Call when the conversation itself is deleted, so its title does not linger. */
    public void delete(String conversationId) {
        titleStore.delete(conversationId);
    }

    private boolean shouldRegenerate(ConversationTitle existing, int messageCount, Instant now) {
        if (existing.source() == TitleSource.FALLBACK) {
            return Duration.between(existing.updatedAt(), now).compareTo(properties.getFallbackRetryAfter()) >= 0;
        }
        int interval = properties.getRefreshInterval();
        return interval > 0 && messageCount - existing.messageCount() >= interval;
    }

    private ConversationTitle generate(String conversationId, List<Message> messages) {
        if (!Transcript.hasText(messages)) {
            throw new IllegalArgumentException("对话中没有可归纳的文本消息");
        }
        // Timestamps are stored as epoch milliseconds. Cut to that precision here
        // too, so a title just written equals the one read back.
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS);
        TitleGeneration result;
        try {
            result = titleAgent.generate(messages);
        }
        catch (RuntimeException ex) {
            // A failed model call must not leave the conversation untitled:
            // store a fallback and let a later turn retry the model.
            String fallback = TitleSanitizer.fallback(messages, properties.getMaxLength());
            log.warn("Title model failed for conversation {} ({}); using the fallback title '{}'",
                    conversationId, ex.toString(), fallback);
            return save(conversationId, fallback, TitleSource.FALLBACK, messages.size(), null, now);
        }
        return save(conversationId, result.title(), TitleSource.MODEL, messages.size(), result.model(), now);
    }

    private ConversationTitle save(String conversationId, String title, TitleSource source, int messageCount,
            String model, Instant now) {
        if (conversationId == null) {
            return new ConversationTitle(null, title, source, messageCount, model, now, now);
        }
        return titleStore.upsert(new ConversationTitle(conversationId, title, source, messageCount, model, now, now));
    }

}
