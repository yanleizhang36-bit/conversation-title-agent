package com.example.conversationtitle.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * A conversation handed to the agent as plain messages, for callers that do
 * not share the chat memory store.
 * @param conversationId optional; when present the title is stored under it.
 * Spring AI's JDBC chat memory keeps conversation ids in VARCHAR(36), so a
 * UUID fits and that limit is enforced here too.
 */
public record TitleRequest(@Size(max = 36, message = "不能超过 36 个字符") String conversationId,
        @NotEmpty(message = "不能为空") @Size(max = 500, message = "最多 500 条") List<@Valid MessageDto> messages) {

    /**
     * @param content may be empty for an assistant turn that only called tools;
     * messages without text are ignored when the title is derived
     */
    public record MessageDto(@NotNull(message = "不能为空") Role role,
            @NotNull(message = "不能为空") @Size(max = 20000, message = "最长 20000 个字符") String content) {

        public enum Role {
            USER, ASSISTANT, SYSTEM, TOOL
        }

    }

}
