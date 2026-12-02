package com.example.conversationtitle.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Replaces the real model and the system clock inside a Spring Boot test context. */
@TestConfiguration
public class StubModelConfiguration {

    @Bean
    @Primary
    public StubChatModel stubChatModel() {
        return new StubChatModel();
    }

    /** Takes precedence over the application's Clock bean wherever a Clock is injected. */
    @Bean
    @Primary
    public MutableClock mutableClock() {
        return new MutableClock();
    }

}
