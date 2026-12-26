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
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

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
    @DisplayName("What a person approved is still in use after every restart with the same settings file")
    void approvedAndRestarted() {
        start("acme/shop", TOKEN, app -> {
            var pipeline = app.getBean(LivePipeline.class);
            var values = new HashMap<>(pipeline.current("default").settings().values());
            values.put("cka.workitem.github.repository", "acme/approved");
            pipeline.use(pipeline.build(values), "sam@example.com", Runnable::run);
        });
        // The second start shows that the first did not take what is in use for what the file says.
        for (var restart = 0; restart < 2; restart++) {
            start("acme/shop", TOKEN, app -> {
                assertThat(app.getBean(LivePipeline.class)
                                .current("default")
                                .workItems()
                                .tracker())
                        .endsWith(" acme/approved");
                assertThat(versions(app)).hasSize(2);
            });
        }
    }

    @Test
    @DisplayName("While a change is being made, an old proposal is judged by the tracker the request would use")
    void acceptedDuringAChange() {
        start("acme/shop", TOKEN, app -> {
            var pipeline = app.getBean(LivePipeline.class);
            var triage = app.getBean(TriageService.class);
            var values = new HashMap<>(pipeline.current("default").settings().values());
            values.put("cka.workitem.github.repository", "acme/other");
            var changing = new AtomicBoolean();
            pipeline.onEachChange(
                    () -> {
                        if (changing.get()) { // The new tracker is in use, and its version is not saved yet.
                            assertThatThrownBy(() -> triage.accept(List.of(1L), "Sam"))
                                    .hasMessageContaining("used before");
                        }
                    },
                    () -> {});
            changing.set(true);
            pipeline.use(pipeline.build(values), "sam@example.com", Runnable::run);
            assertThat(versions(app)).hasSize(2);
        });
        assertThat(github.comments).isEmpty();
    }

    /** On the same database, without the application. */
    private ConfigurationVersions versionsAt(long now) {
        Flyway.configure().dataSource(url, null, null).load().migrate();
        return new ConfigurationVersions(
                new JdbcTemplate(new DriverManagerDataSource(url)),
                new JsonMapper(),
                Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC));
    }

    @Test
    @DisplayName("Each pipeline has its own versions, counted from 1, and the database refuses to change or delete one")
    void ofEachPipelineAndNeverEdited() {
        var versions = versionsAt(1000);
        versions.add("team-a", Map.of("cka.llm.model", "one"), Map.of(), "settings");
        versions.add("team-b", Map.of("cka.llm.model", "other"), Map.of("cka.llm.model", "file"), "sam@example.com");

        assertThat(versions.all("team-b"))
                .containsExactly(new ConfigurationVersions.Version(
                        1,
                        Instant.ofEpochMilli(1000),
                        "sam@example.com",
                        Map.of("cka.llm.model", "other"),
                        Map.of("cka.llm.model", "file")));
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(url));
        assertThatThrownBy(() -> jdbc.update("UPDATE pipeline_configuration SET settings = '{}'"))
                .hasStackTraceContaining("never edited");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM pipeline_configuration"))
                .hasStackTraceContaining("never deleted");
    }

    @Test
    @DisplayName("A start keeps what a person approved, and takes from the settings file only what changed there")
    void theFileAndWhatWasApproved() {
        var versions = versionsAt(1000);
        var file = Map.of("model", "file", "folder", "file", "gone", "file");
        assertThat(versions.toStartWith("default", file)).isEqualTo(file);
        versions.add("default", file, file, "settings");
        // As one from before CKA kept what the file said.
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(url));
        jdbc.execute("DROP TRIGGER pipeline_configuration_never_edited");
        jdbc.update("UPDATE pipeline_configuration SET settings_file = NULL");
        assertThat(versions.toStartWith("default", Map.of("model", "file"))).isEqualTo(Map.of("model", "file"));

        var approved = Map.of("model", "approved", "folder", "approved", "gone", "file");
        versions.add("default", approved, file, "sam@example.com");
        assertThat(versions.toStartWith("default", file)).isEqualTo(approved);

        // The owner changes one line, and an upgrade of CKA adds a setting and drops another.
        var edited = Map.of("model", "file", "folder", "edited", "new", "default");
        var merged = Map.of("model", "approved", "folder", "edited", "new", "default");
        assertThat(versions.toStartWith("default", edited)).isEqualTo(merged);
        versions.add("default", merged, edited, "settings");
        versions.add("default", merged, edited, "settings");
        assertThat(versions.all("default"))
                .extracting(ConfigurationVersions.Version::madeBy)
                .containsExactly("settings", "sam@example.com", "settings");

        // Writing in the file what was approved changes nothing, and is remembered as what the file says.
        var caughtUp = Map.of("model", "approved", "folder", "edited", "new", "default");
        versions.add("default", versions.toStartWith("default", caughtUp), caughtUp, "settings");
        assertThat(versions.toStartWith("default", edited)).containsEntry("model", "file");
        versions.add("default", Map.of("model", "later"), caughtUp, "sam@example.com");
        assertThat(versions.toStartWith("default", caughtUp)).isEqualTo(Map.of("model", "later"));
    }

    @Test
    @DisplayName("An action belongs to the tracker in use when it was recorded, whatever else changed since")
    void whichTracker() {
        // The first start after an upgrade happened to have no tracker.
        use(1000, "none", "github.com", "acme/shop", "one");
        assertThat(sameTracker(500)).isTrue();
        use(1500, "unknown", "github.com", "acme/shop", "one");
        use(2000, "github", "github.com", "acme/shop", "one");
        assertThat(sameTracker(500)).isTrue();
        use(3000, "unknown", "github.com", "acme/shop", "one");
        assertThat(sameTracker(500)).isFalse();
        assertThat(sameTracker(2000)).isFalse();
        use(4000, "github", "github.com", "Acme/Shop", "two");
        assertThat(sameTracker(500)).isTrue();
        assertThat(sameTracker(2999)).isTrue();
        use(5000, "github", "github.com", "acme/other", "two");
        assertThat(sameTracker(4999)).isFalse();
        assertThat(sameTracker(5000)).isTrue();
        use(6000, "github", "github.example", "acme/shop", "two");
        assertThat(sameTracker(4999)).isFalse();
        use(7000, "another", "github.com", "acme/shop", "two");
        assertThat(sameTracker(4999)).isFalse();

        // While a change is being made, a request can still go by the settings from before it.
        var versions = versionsAt(0);
        var before = versions.all("default").get(1).settings();
        assertThat(versions.sameTracker("default", before, Instant.ofEpochMilli(6000)))
                .isTrue();
        assertThat(versions.sameTracker("default", before, Instant.ofEpochMilli(7000)))
                .isFalse();
    }

    private void use(long at, String tracker, String address, String repository, String model) {
        var settings = Map.of(
                "cka.provider.workitem", tracker,
                "cka.workitem.github.api-url", address,
                "cka.workitem.github.repository", repository,
                "cka.workitem.jira.url", model, // Of a tracker that is not chosen.
                "cka.llm.model", model);
        versionsAt(at).add("default", settings, settings, "settings");
    }

    private boolean sameTracker(long recorded) {
        var versions = versionsAt(0);
        var using = versions.all("default").getFirst().settings();
        return versions.sameTracker("default", using, Instant.ofEpochMilli(recorded));
    }
}
