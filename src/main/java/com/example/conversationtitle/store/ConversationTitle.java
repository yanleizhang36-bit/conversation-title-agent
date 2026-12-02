package com.example.conversationtitle.store;

import org.springframework.lang.Nullable;

import java.time.Instant;

/**
 * The title stored for one conversation.
 * @param messageCount number of messages the title was based on
 * @param model model that produced the title; {@code null} for a fallback title
 * @param createdAt when the conversation first got a title
 * @param updatedAt when the title was last written
 */
public record ConversationTitle(String conversationId, String title, TitleSource source, int messageCount,
        @Nullable String model, Instant createdAt, Instant updatedAt) {
}
