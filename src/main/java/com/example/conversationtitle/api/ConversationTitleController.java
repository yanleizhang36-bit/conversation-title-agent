package com.example.conversationtitle.api;

import com.example.conversationtitle.service.ConversationTitleService;
import com.example.conversationtitle.store.ConversationTitle;
import jakarta.validation.Valid;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/titles")
public class ConversationTitleController {

    /** Spring AI's JDBC chat memory keeps conversation ids in VARCHAR(36). */
    static final int MAX_CONVERSATION_ID_LENGTH = 36;

    private static final int MAX_LIMIT = 100;

    private final ConversationTitleService service;

    public ConversationTitleController(ConversationTitleService service) {
        this.service = service;
    }

    /**
     * Titles a conversation supplied in the body. Works without the chat memory
     * store; the title is stored only when a {@code conversationId} is given.
     */
    @PostMapping
    public ConversationTitle summarizeMessages(@Valid @RequestBody TitleRequest request) {
        List<Message> messages;
        try {
            messages = request.messages().stream().map(ConversationTitleController::toMessage).toList();
            String conversationId = request.conversationId() == null || request.conversationId().isBlank() ? null
                    : request.conversationId();
            return conversationId == null ? service.summarizeMessages(messages)
                    : service.summarizeMessages(conversationId, messages);
        }
        catch (IllegalArgumentException ex) {
            throw badRequest(ex.getMessage());
        }
    }

    /**
     * Titles a conversation that lives in the shared chat memory.
     * @param auto apply the after-turn trigger policy instead of always
     * calling the model; returns the existing title when it is still fresh
     * @param async return 202 at once and generate on a background thread
     */
    @PostMapping("/{conversationId}")
    public ResponseEntity<Object> summarizeConversation(@PathVariable String conversationId,
            @RequestParam(defaultValue = "false") boolean auto,
            @RequestParam(defaultValue = "false") boolean async) {
        checkConversationId(conversationId);
        if (async) {
            if (auto) {
                service.onTurnCompleted(conversationId);
            }
            else {
                service.summarizeConversationAsync(conversationId);
            }
            return ResponseEntity.accepted()
                    .body(Map.of("conversationId", conversationId, "status", "ACCEPTED"));
        }
        Optional<ConversationTitle> title = auto ? service.titleAfterTurn(conversationId)
                : service.summarizeConversation(conversationId);
        return ResponseEntity.ok(title.orElseThrow(() -> notFound(conversationId)));
    }

    @GetMapping("/{conversationId}")
    public ConversationTitle get(@PathVariable String conversationId) {
        checkConversationId(conversationId);
        return service.find(conversationId).orElseThrow(() -> notFound(conversationId));
    }

    /**
     * Latest titles first. {@code q} filters by a case-insensitive substring of
     * the title, which is how the main agent can look up past conversations.
     */
    @GetMapping
    public List<ConversationTitle> search(@RequestParam(name = "q", required = false) String query,
            @RequestParam(defaultValue = "20") int limit) {
        return service.search(query, Math.min(Math.max(limit, 1), MAX_LIMIT));
    }

    @DeleteMapping("/{conversationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String conversationId) {
        checkConversationId(conversationId);
        service.delete(conversationId);
    }

    private static Message toMessage(TitleRequest.MessageDto message) {
        String content = message.content() == null ? "" : message.content();
        return switch (message.role()) {
            case USER -> new UserMessage(content);
            case ASSISTANT -> new AssistantMessage(content);
            case SYSTEM -> new SystemMessage(content);
            case TOOL -> ToolResponseMessage.builder()
                    .responses(List.of(new ToolResponseMessage.ToolResponse("tool", "tool", content))).build();
        };
    }

    private static void checkConversationId(String conversationId) {
        if (conversationId.isBlank() || conversationId.length() > MAX_CONVERSATION_ID_LENGTH) {
            throw badRequest("conversationId 不能为空，且不能超过 " + MAX_CONVERSATION_ID_LENGTH + " 个字符");
        }
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException notFound(String conversationId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,
                "会话 " + conversationId + " 不存在，或还没有任何消息");
    }

}
