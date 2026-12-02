package com.example.conversationtitle.agent;

import org.springframework.lang.Nullable;

/**
 * @param title cleaned, single-line title
 * @param model name of the model that produced it, when the response reports one
 */
public record TitleGeneration(String title, @Nullable String model) {
}
