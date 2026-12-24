package com.cka.demo;

import java.io.IOException;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Stops CKA starting in demo mode with real data, or out of demo mode with the demo's. In the second case
 * real work would collect where the next reset deletes it.
 */
@Configuration
class DemoStart {

    /** Changes nothing about Flyway: it is made before Flyway is, and Flyway is the first to open the database. */
    @Bean
    FlywayConfigurationCustomizer demoModeMatchesTheData(
            @Value("${cka.demo.mode}") String mode,
            @Value("${spring.datasource.url}") String url,
            @Value("${cka.vault.path}") String vault)
            throws IOException {
        var database = url.replaceFirst("^jdbc:sqlite:", "");
        if (mode.equals("true")) {
            try {
                DemoData.inOneDemoFolder(database, vault);
            } catch (IllegalStateException e) {
                throw new IllegalStateException(
                        "CKA_DEMO_MODE is true, but DB_PATH and VAULT_PATH are not the demo's. In Docker they are"
                                + " /data/demo/cka.db and /data/demo/vault. Nothing was opened.",
                        e);
            }
        } else if (isDemos(database) || isDemos(vault)) {
            throw new IllegalStateException("CKA_DEMO_MODE is not true, but DB_PATH or VAULT_PATH is the demo's, and a"
                    + " reset would delete your work. For real work set them to /data/db/cka.db and /data/vault."
                    + " Nothing was opened.");
        }
        return _ -> {};
    }

    private static boolean isDemos(String path) {
        try {
            return DemoData.isDemos(
                    DemoData.real(Path.of(path).toAbsolutePath().normalize()).getParent());
        } catch (IOException e) {
            return false; // A link that leads nowhere, such as to a disk that is not plugged in.
        }
    }
}
