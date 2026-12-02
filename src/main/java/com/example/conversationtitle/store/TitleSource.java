package com.example.conversationtitle.store;

/** Where a stored title came from. */
public enum TitleSource {

    /** Produced by the title model. */

    MODEL,

    /**
     * The model call failed and the first user message was used instead.
     * The service retries the model on a later turn (see
     * {@code title-agent.fallback-retry-after}).
     */
    FALLBACK

}
