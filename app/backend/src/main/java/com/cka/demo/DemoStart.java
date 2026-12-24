package com.cka.demo;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Stops CKA starting in demo mode with paths that are not the demo's, or out of demo mode with the demo's data.
 * In the second case real work would collect where the next reset deletes it.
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
        if (mode.equalsIgnoreCase("true")) {
            try {
                DemoData.inOneDemoFolder(database, vault);
            } catch (IllegalStateException e) {
                throw new IllegalStateException(
                        "CKA_DEMO_MODE is true, but DB_PATH and VAULT_PATH are not the demo's. In Docker they are"
                                + " /data/demo/cka.db and /data/demo/vault. Nothing was opened.",
                        e);
            }
        } else {
            refuseTheDemos("DB_PATH", Path.of(database).toAbsolutePath());
            try {
                refuseTheDemos("VAULT_PATH", Path.of(vault).toAbsolutePath().normalize());
            } catch (NoSuchFileException e) {
                // A link to a disk that is not plugged in, for example. The vault says so on the status page.
            }
        }
        return _ -> {};
    }

    /** The marks show the demo's data even where Docker has mounted it somewhere else. */
    private static void refuseTheDemos(String setting, Path path) throws IOException {
        for (var at = DemoData.real(path); at != null; at = at.getParent()) {
            if (at.endsWith(DemoData.DEMO) || DemoData.isMarked(at) || DemoData.isMarkedDatabase(at)) {
                throw new IllegalStateException(
                        "CKA_DEMO_MODE is not true, but " + setting + " leads to the demo's data"
                                + " at " + at
                                + ", where a reset would delete your work. Nothing was opened. In Docker the paths"
                                + " for real work are /data/db/cka.db and /data/vault. If that is a vault of your own, delete the"
                                + " file \"" + DemoData.VAULT_MARK + "\" from it.");
            }
        }
    }
}
