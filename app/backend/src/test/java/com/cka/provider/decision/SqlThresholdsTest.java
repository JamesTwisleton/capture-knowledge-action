package com.cka.provider.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.core.Thresholds;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

/** Each test rolls back, because there is one row and they all change it. */
@SpringBootTest(properties = "cka.provider.eventbus=none")
@Transactional
@DisplayName("The action thresholds live in SQLite (T08)")
class SqlThresholdsTest {

    @Autowired
    private SqlThresholds thresholds;

    @Autowired
    private JdbcOperations jdbc;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-threshold-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @Test
    @DisplayName("They ship at 90% for a mention, 50% for its floor and 90% for closing")
    void theyShipSeeded() {
        assertThat(thresholds.current())
                .isEqualTo(Thresholds.builder()
                        .mention(0.9)
                        .mentionFloor(0.5)
                        .close(0.9)
                        .build());
    }

    @Test
    @DisplayName("A change is seen by the next read, with no restart")
    void aChangeIsSeenByTheNextRead() {
        thresholds.current();
        jdbc.update("UPDATE action_threshold SET mention = 0.7");

        assertThat(thresholds.current().mention()).isEqualTo(0.7);
    }

    @Test
    @DisplayName("The database refuses a floor above the threshold, and a threshold above 1")
    void theDatabaseRefusesNonsense() {
        assertThatThrownBy(() -> jdbc.update("UPDATE action_threshold SET mention = 1.5"))
                .hasMessageContaining("CHECK");
        assertThatThrownBy(() -> jdbc.update("UPDATE action_threshold SET mention = 0.4"))
                .hasMessageContaining("CHECK");
    }
}
