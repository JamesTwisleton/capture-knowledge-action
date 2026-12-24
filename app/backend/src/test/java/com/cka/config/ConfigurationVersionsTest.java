package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.CaptureKnowledgeActionApplication;
import com.cka.pipeline.TriageService;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.triage.ActionState;
import com.cka.provider.workitem.FakeGitHub;
import com.cka.testsupport.Browser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcOperations;

/** The whole application, started again and again on one database that was in use before there were versions. */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Every version of the settings is kept, with who made it and when (T25)")
class ConfigurationVersionsTest {

    private static final String TOKEN = "synthetic-token";
    private static final String CHAIN = "0193f0c2-0000-7000-8000-000000000001";
    private static final List<String> TABLES = List.of("meeting", "action", "audit_entry", "action_threshold");

    @TempDir
    private Path directory;

    private FakeGitHub github;
    private String url;
    private Map<String, List<Map<String, Object>>> before;

    @BeforeEach
    void aDatabaseInUse() throws Exception {
        github = new FakeGitHub();
        github.addIssue(1, "Flaky test");
        url = "jdbc:sqlite:" + directory.resolve("cka.db");
        Flyway.configure()
                .dataSource(url, null, null)
                .locations("classpath:db/migration")
                .target("11")
                .load()
                .migrate();
        try (var connection = DriverManager.getConnection(url);
                var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO meeting VALUES ('" + CHAIN + "', 'default', 'Sprint 14 Refinement',"
                    + " 'Sprint Refinement', 'https://drive.example/14', 'refinement.md', 'file:///refinement.md')");
            for (var action : List.of("'COMMENT', '1', 'PENDING', NULL", "'CLOSE', '1', 'FAILED', 'Timed out'")) {
                statement.executeUpdate("INSERT INTO action (pipeline_id, chain_id, type, work_item_id, state, error,"
                        + " excerpt, confidence, threshold, provider, model, created_at) VALUES ('default', '" + CHAIN
                        + "', " + action + ", 'the flaky one', 0.7, 0.9, 'jev', 'jev-1.16.0', 1766400000000)");
            }
            statement.executeUpdate("INSERT INTO audit_entry (chain_id, step, recorded_at, detail, decider_kind)"
                    + " VALUES ('" + CHAIN + "', 'ACTION_PROPOSED', 1766400000000, 'Proposed COMMENT', 'SYSTEM')");
            statement.executeUpdate("UPDATE action_threshold SET mention = 0.8, mention_moved_at = 1766400000000");
        }
    }

    @AfterEach
    void stop() {
        github.close();
    }

    private void start(String repository, String token, Consumer<ApplicationContext> then) {
        try (var app = new SpringApplicationBuilder(CaptureKnowledgeActionApplication.class)
                .run(
                        "--server.port=0",
                        "--cka.provider.eventbus=none",
                        "--cka.provider.workitem=github",
                        "--cka.workitem.github.api-url=" + github.url(),
                        "--cka.workitem.github.repository=" + repository,
                        "--cka.workitem.github.token=" + token,
                        "--cka.vault.path=" + directory.resolve("vault"),
                        "--cka.api.allowed-origin=" + Browser.FRONT_END,
                        "--cka.access.local-password=",
                        "--cka.mcp.assistant-key=",
                        "--spring.datasource.url=" + url)) {
            then.accept(app);
        }
    }

    private static List<ConfigurationVersions.Version> versions(ApplicationContext app) {
        return app.getBean(ConfigurationVersions.class).all("default");
    }

    private static Map<String, List<Map<String, Object>>> rows(ApplicationContext app) {
        var jdbc = app.getBean(JdbcOperations.class);
        return TABLES.stream()
                .collect(Collectors.toMap(table -> table, table -> jdbc.queryForList("SELECT * FROM " + table)));
    }

    @Test
    @DisplayName("An upgrade records version 1 and changes nothing; a change adds one; going back adds another")
    void fromUpgradeToGoingBack(CapturedOutput log) throws Exception {
        var started = System.currentTimeMillis();
        start("acme/shop", TOKEN, app -> {
            assertThat(versions(app)).singleElement().satisfies(first -> {
                assertThat(first.number()).isEqualTo(1);
                assertThat(first.madeBy()).isEqualTo("settings");
                assertThat(first.madeAt().toEpochMilli()).isBetween(started, System.currentTimeMillis());
                assertThat(first.settings())
                        .containsEntry("cka.provider.workitem", "github")
                        .containsEntry("cka.provider.knowledge", "markdown-vault")
                        .containsEntry("cka.workitem.github.repository", "acme/shop")
                        .containsEntry("cka.workitem.github.token", "cka.workitem.github.token");
            });
            before = rows(app);
            assertThat(before.get("action"))
                    .hasSize(2)
                    .allSatisfy(row -> assertThat(row)
                            .containsEntry("created_at", 1766400000000L)
                            .containsEntry("excerpt", "the flaky one"));
            assertThat(before.get("action_threshold"))
                    .singleElement()
                    .satisfies(row -> assertThat(row).containsEntry("mention", 0.8));
        });
        // A new token is not a new version.
        start("acme/shop", "rotated-token", app -> {
            assertThat(versions(app)).hasSize(1);
            assertThat(rows(app)).isEqualTo(before);
        });

        start("acme/other", TOKEN, app -> {
            assertThat(versions(app))
                    .extracting(ConfigurationVersions.Version::number)
                    .containsExactly(2, 1);
            // The old proposal and failure are about issue 1 of the other repository.
            var triage = app.getBean(TriageService.class);
            assertThatThrownBy(() -> triage.accept(List.of(1L), "Sam")).isInstanceOf(Refused.class);
            assertThatThrownBy(() -> triage.retry(2, "Sam")).isInstanceOf(Refused.class);
            assertThat(rows(app)).isEqualTo(before);
        });
        assertThat(log).contains("Settings version 2 is in use. Changed: cka.workitem.github.repository\n");

        start("acme/shop", TOKEN, app -> {
            var all = versions(app);
            assertThat(all).extracting(ConfigurationVersions.Version::number).containsExactly(3, 2, 1);
            assertThat(all.getFirst().settings()).isEqualTo(all.getLast().settings());
            assertThat(all.get(1).settings()).containsEntry("cka.workitem.github.repository", "acme/other");
            assertThat(app.getBean(TriageService.class).accept(List.of(1L), "Sam"))
                    .singleElement()
                    .satisfies(action -> assertThat(action.state()).isEqualTo(ActionState.APPLIED));
        });
        assertThat(github.comments.get("1")).hasSize(1);

        assertThat(log).doesNotContain(TOKEN).doesNotContain("rotated-token");
        try (var files = Files.list(directory)) {
            for (var file : files.filter(Files::isRegularFile).toList()) {
                assertThat(Files.readString(file, StandardCharsets.ISO_8859_1))
                        .doesNotContain(TOKEN)
                        .doesNotContain("rotated-token");
            }
        }
    }

    @Test
    @DisplayName("The database refuses to change or delete a version")
    void neverEdited() {
        start("acme/shop", TOKEN, app -> {
            var jdbc = app.getBean(JdbcOperations.class);
            assertThatThrownBy(() -> jdbc.update("UPDATE pipeline_configuration SET settings = '{}'"))
                    .hasStackTraceContaining("never edited");
            assertThatThrownBy(() -> jdbc.update("DELETE FROM pipeline_configuration"))
                    .hasStackTraceContaining("never deleted");
        });
    }

    @Test
    @DisplayName("Another pipeline has its own versions, counted from 1")
    void anotherPipeline() {
        start("acme/shop", TOKEN, app -> {
            var versions = app.getBean(ConfigurationVersions.class);
            versions.use("team-b", Map.of("cka.llm.model", "other"), "sam@example.com");

            assertThat(versions.all("team-b")).singleElement().satisfies(first -> {
                assertThat(first.number()).isEqualTo(1);
                assertThat(first.madeBy()).isEqualTo("sam@example.com");
            });
            assertThat(versions(app)).hasSize(1);
        });
    }

    @Test
    @DisplayName("An action belongs to the tracker of the version in use when it was made, whatever else changed since")
    void whichTracker() {
        start("acme/shop", TOKEN, app -> {
            var jdbc = app.getBean(JdbcOperations.class);
            var at = new long[] {1000, 2000, 3000};
            var repositories = List.of("acme/shop", "acme/other", "Acme/Shop");
            for (var n = 0; n < 3; n++) {
                jdbc.update(
                        "INSERT INTO pipeline_configuration VALUES ('team-b', ?, ?, 'settings', ?)",
                        n + 1,
                        at[n],
                        "{\"cka.workitem.github.repository\": \"" + repositories.get(n) + "\", \"cka.llm.model\": \""
                                + n + "\"}");
            }
            var versions = app.getBean(ConfigurationVersions.class);

            assertThat(List.of(1L, 1000L, 1999L, 2000L, 2999L, 3000L))
                    .extracting(made -> versions.sameTracker("team-b", Instant.ofEpochMilli(made)))
                    .containsExactly(true, true, true, false, false, true);
        });
    }
}
