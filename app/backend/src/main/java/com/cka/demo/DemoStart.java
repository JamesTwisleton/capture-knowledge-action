package com.cka.demo;

import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Stops CKA starting in demo mode with real data, so that the demo is never mixed into it. */
@Configuration
@ConditionalOnProperty(name = "cka.demo.mode", havingValue = "true")
class DemoStart {

    /** Changes nothing about Flyway: it is made before Flyway is, and Flyway is the first to open the database. */
    @Bean
    FlywayConfigurationCustomizer onlyTheDemosOwnData(
            @Value("${spring.datasource.url}") String database, @Value("${cka.vault.path}") String vault)
            throws IOException {
        try {
            DemoData.inOneDemoFolder(database.replaceFirst("^jdbc:sqlite:", ""), vault);
        } catch (IllegalStateException e) {
            throw new IllegalStateException(
                    "CKA_DEMO_MODE is true, but DB_PATH and VAULT_PATH are not the demo's. In Docker they are"
                            + " /data/demo/cka.db and /data/demo/vault. Nothing was opened.",
                    e);
        }
        return _ -> {};
    }
}
