package com.example.conversationtitle.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.UUID;

/**
 * Gives every test class its own H2 database. H2 in-memory databases are
 * shared JVM-wide by name, so two test classes with different Spring contexts
 * would otherwise write into the same database and see each other's rows.
 */
public abstract class IsolatedDatabaseTest {

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    }

}
