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

/** Each test rolls back, because they all change the seeded row. */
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
        assertThat(thresholds.current("default"))
                .isEqualTo(Thresholds.builder()
                        .mention(0.9)
                        .mentionFloor(0.5)
                        .close(0.9)
                        .build());
    }

    @Test
    @DisplayName("A change is seen by the next read, with no restart")
    void aChangeIsSeenByTheNextRead() {
        thresholds.current("default");
        jdbc.update("UPDATE action_threshold SET mention = 0.7");

        assertThat(thresholds.current("default").mention()).isEqualTo(0.7);
    }

    @Test
    @DisplayName("Two pipelines hold different thresholds, and changing one leaves the other alone")
    void eachPipelineHasItsOwn() {
        jdbc.update("INSERT INTO action_threshold (pipeline_id, mention, mention_floor, close)"
                + " VALUES ('other', 0.8, 0.3, 0.7)");
        var shipped = thresholds.current("default");
        var other = thresholds.current("other");
        assertThat(other)
                .isEqualTo(Thresholds.builder()
                        .mention(0.8)
                        .mentionFloor(0.3)
                        .close(0.7)
                        .build());

        jdbc.update("UPDATE action_threshold SET mention = 0.6 WHERE pipeline_id = 'other'");
        assertThat(thresholds.current("other").mention()).isEqualTo(0.6);
        assertThat(thresholds.current("default")).isEqualTo(shipped);

        jdbc.update("UPDATE action_threshold SET mention = 0.95 WHERE pipeline_id = 'default'");
        assertThat(thresholds.current("default").mention()).isEqualTo(0.95);
        assertThat(thresholds.current("other").mention()).isEqualTo(0.6);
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
