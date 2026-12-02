package com.example.conversationtitle.support;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stands in for the title model. Records every prompt it receives and answers
 * from a scripted list, or throws when told to fail.
 */
public class StubChatModel implements ChatModel {

    public static final String MODEL_NAME = "stub-model";

    private final Queue<String> replies = new ConcurrentLinkedQueue<>();

    private final List<Prompt> prompts = new CopyOnWriteArrayList<>();

    private final AtomicInteger calls = new AtomicInteger();

    private volatile String lastThreadName;

    private volatile RuntimeException failure;

    private volatile boolean failOnCall;

    /** Each following call consumes one reply; the last one is reused. */
    public StubChatModel replyWith(String... replies) {
        this.replies.clear();
        this.replies.addAll(List.of(replies));
        return this;
    }

    /** Every call fails until {@link #recover()} is called. */
    public StubChatModel failWith(RuntimeException failure) {
        this.failure = failure;
        this.failOnCall = true;
        return this;
    }

    public void recover() {
        this.failOnCall = false;
    }

    /** Back to a pristine stub: the Spring context is shared between tests, the stub inside it too. */
    public void reset() {
        replies.clear();
        prompts.clear();
        calls.set(0);
        failure = null;
        failOnCall = false;
        lastThreadName = null;
    }

    public int callCount() {
        return calls.get();
    }

    public Prompt lastPrompt() {
        return prompts.get(prompts.size() - 1);
    }

    /** Thread the latest call ran on, to tell background calls from caller-thread calls. */
    public String lastThreadName() {
        return lastThreadName;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        prompts.add(prompt);
        calls.incrementAndGet();
        lastThreadName = Thread.currentThread().getName();
        if (failOnCall) {
            throw failure;
        }
        String reply = replies.poll();
        if (reply == null) {
            throw new IllegalStateException("StubChatModel has no reply left; use replyWith(...)");
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))),
                ChatResponseMetadata.builder().model(MODEL_NAME).build());
    }

    @Override
    public ChatOptions getDefaultOptions() {
        return ChatOptions.builder().model(MODEL_NAME).build();
    }

}
