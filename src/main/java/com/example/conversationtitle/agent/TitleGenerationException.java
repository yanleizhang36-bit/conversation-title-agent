package com.example.conversationtitle.agent;

/** The title model answered with something that is not a usable title. */
public class TitleGenerationException extends RuntimeException {

    public TitleGenerationException(String message) {
        super(message);
    }

    public TitleGenerationException(String message, Throwable cause) {
        super(message, cause);
    }

}
