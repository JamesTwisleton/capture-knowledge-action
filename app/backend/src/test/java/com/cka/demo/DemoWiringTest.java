package com.cka.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cka.CaptureKnowledgeActionApplication;
import com.cka.core.MentionScores;
import com.cka.core.Provenance;
import com.cka.provider.ProviderFactory;
import com.cka.provider.decision.DecisionProvider;
import com.cka.testsupport.Browser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The whole application with its real settings, asked over HTTP. Only GitHub and the model are fakes. */
@DisplayName("Demo mode in the running application (T19)")
class DemoWiringTest {

    private static final JsonMapper JSON = new JsonMapper();

    @TempDir
    private Path directory;

    private DemoFolders folders;
    private FakeDemoGitHub github;
    private ConfigurableApplicationContext application;

    @BeforeEach
    void installation() throws Exception {
        folders = DemoFolders.in(directory);
        github = new FakeDemoGitHub();
    }

    @AfterEach
    void stop() {
        github.close();
        if (application != null) {
            application.close();
        }
    }

    @Configuration
    static class AModel {

        @Bean
        ProviderFactory<DecisionProvider> model() {
            var model = mock(DecisionProvider.class);
            when(model.checkIsPaid()).thenReturn(true);
            when(model.scoreMentions(any(), any()))
                    .thenReturn(new MentionScores(Map.of("1", 0.5), 0.5, new Provenance("test", "in-use")));
            return new ProviderFactory<>("test", _ -> model);
        }
    }

    private Browser start(Path database, Path vault, String... others) {
        var all = new ArrayList<>(List.of(
                "--server.port=0",
                "--cka.provider.eventbus=none",
                "--cka.api.allowed-origin=" + Browser.FRONT_END,
                "--cka.access.local-password=made-up-for-this-test",
                "--cka.provider.decision=test",
                "--cka.provider.workitem=github",
                "--cka.workitem.github.api-url=" + github.url(),
                "--GITHUB_ISSUES_TOKEN=x",
                "--DB_PATH=" + database,
                // Not VAULT_PATH, because the build sets this one for every test.
                "--cka.vault.path=" + vault));
        all.addAll(List.of(others));
        if (all.stream().noneMatch(argument -> argument.startsWith("--GITHUB_ISSUES_REPOSITORY="))) {
            all.add("--GITHUB_ISSUES_REPOSITORY=" + FakeDemoGitHub.REPOSITORY);
        }
        application = new SpringApplicationBuilder(CaptureKnowledgeActionApplication.class, AModel.class)
                .run(all.toArray(String[]::new));
        application.getBeansOfType(DemoReset.class).values().forEach(reset -> reset.pauseAfterWriteMillis = 0);
        var port = application.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        return new Browser(port).signInAsLocal("made-up-for-this-test");
    }

    private Browser startDemo() {
        return start(folders.database(), folders.vault(), "--CKA_DEMO_MODE=true");
    }

    private static String naming(String repository) {
        return "{\"repository\":\"" + repository + "\"}";
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"not set", "", "false", "yes", "1"})
    @DisplayName("Anything but CKA_DEMO_MODE=true answers 404, and nothing is asked of GitHub")
    void offUnlessTrue(String mode) {
        // With the demo's own data, so that demo mode is the only thing missing.
        var browser = mode.equals("not set")
                ? start(folders.database(), folders.vault())
                : start(folders.database(), folders.vault(), "--CKA_DEMO_MODE=" + mode);

        var answer = browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY));

        assertThat(answer.statusCode()).isEqualTo(404);
        assertThat(answer.body()).contains("CKA is not in demo mode");
        assertThat(read(browser, "/api/status").path("demo").asBoolean()).isFalse();
        assertThat(github.writes).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"db/new.db", "link to the real database"})
    @DisplayName("Demo mode with the real database or vault does not start, and opens neither")
    void doesNotStartWithRealData(String database) throws Exception {
        var before = folders.realData();
        if (database.startsWith("link")) {
            Files.createSymbolicLink(folders.database(), folders.data().resolve("db/cka.db"));
        }
        var path = database.startsWith("link")
                ? folders.database()
                : folders.data().resolve(database);

        assertThatThrownBy(() -> start(path, folders.vault(), "--CKA_DEMO_MODE=true"))
                .hasStackTraceContaining("DB_PATH and VAULT_PATH are not the demo's");
        assertThatThrownBy(() -> start(
                        folders.data().resolve("demo/new.db"), folders.data().resolve("vault"), "--CKA_DEMO_MODE=true"))
                .hasStackTraceContaining("DB_PATH and VAULT_PATH are not the demo's");

        assertThat(folders.realData()).isEqualTo(before);
        assertThat(folders.data().resolve("demo/new.db")).doesNotExist();
    }

    @Test
    @DisplayName("A reset leaves suggestions to show, a history that says it is demo data, and real data untouched")
    void resets() throws Exception {
        var before = folders.realData();
        var browser = startDemo();

        assertThat(browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY))
                        .statusCode())
                .isEqualTo(204);

        assertThat(github.issues).hasSize(40);
        assertThat(folders.realData()).isEqualTo(before);
        assertThat(read(browser, "/api/status").path("demo").asBoolean()).isTrue();
        assertThat(read(browser, "/api/suggestions").valueStream())
                .extracting(it -> "%s to %s: %s of %s"
                        .formatted(
                                it.path("kind").asString(), it.path("to"), it.path("supporting"), it.path("decisions")))
                .containsExactly("LOWER_THRESHOLD to 0.7: 66 of 66", "CHANGE_MODEL to null: 11 of 12");
        var meetings = read(browser, "/api/meetings");
        assertThat(meetings.valueStream()).hasSize(12).allSatisfy(meeting -> {
            assertThat(meeting.path("title").asString()).startsWith("Demo data: ");
            assertThat(meeting.path("state").asString()).isEqualTo("STORED");
            var path = "/api/meetings/" + meeting.path("chainId").asString();
            assertThat(read(browser, path + "/note").path("markdown").asString())
                    .contains("There was no such meeting");
            assertThat(read(browser, path + "/chain").path(0).path("detail").asString())
                    .contains("There was no such meeting");
        });
        assertThat(meetings.path(0).path("capturedAt").asString())
                .as("the newest is a day old")
                .startsWith(LocalDate.now(ZoneOffset.UTC).minusDays(1).toString());
        assertThat(read(browser, "/api/actions").valueStream())
                .hasSizeGreaterThan(40)
                .allSatisfy(action ->
                        assertThat(action.path("decidedBy").asString()).isEqualTo("Demo data"));
        assertThat(read(browser, "/api/unmatched-mentions").valueStream())
                .hasSize(12)
                .allSatisfy(mention ->
                        assertThat(mention.path("decidedBy").asString()).isEqualTo("Demo data"));
    }

    @Test
    @DisplayName("Rejecting one proposal during the demo raises the suggested line, and does not lose the suggestion")
    void survivesOneRejection() {
        var browser = startDemo();
        browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY));
        application
                .getBean(JdbcOperations.class)
                .update("INSERT INTO action (pipeline_id, chain_id, work_item_id, type, excerpt, confidence, threshold,"
                        + " provider, model, created_at, state, decided_by, decided_at, decided_in_bulk)"
                        + " SELECT pipeline_id, chain_id, 'x', type, 'x', 0.84, threshold, provider, model, created_at,"
                        + " 'REJECTED', 'pat', decided_at, 0 FROM action ORDER BY id DESC LIMIT 1");

        assertThat(read(browser, "/api/suggestions").path(0).path("to").asDouble())
                .isEqualTo(0.85);
    }

    @Test
    @DisplayName("After a line was moved and a prompt edited, a second reset gives the starting state again")
    void resetsAgain() {
        var browser = startDemo();
        browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY));
        browser.change("PUT", "/api/thresholds", "{\"mention\":0.7,\"from\":0.9}");
        assertThat(read(browser, "/api/suggestions").valueStream()).hasSize(1);

        assertThat(browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY))
                        .statusCode())
                .isEqualTo(204);

        assertThat(read(browser, "/api/suggestions").valueStream()).hasSize(2);
        assertThat(read(browser, "/api/meetings").valueStream()).hasSize(12);
    }

    @Test
    @DisplayName("A refusal answers 409 with the reason, and GitHub failing answers 502")
    void saysWhatWentWrong() {
        var browser = startDemo();

        var refused = browser.post("/api/demo/reset", naming("acme/shop"));
        var empty = browser.post("/api/demo/reset", "{}");
        github.failingWrite = 1;
        var failed = browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY));

        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(refused.body()).contains("the request does not name");
        assertThat(empty.statusCode()).isEqualTo(409);
        assertThat(failed.statusCode()).isEqualTo(502);
        assertThat(failed.body()).contains("no notes or history were deleted");
    }

    @Test
    @DisplayName("The repository checked is the one the provider was built for: a real one is refused by its name")
    void checksTheRepositoryTheProviderWasBuiltFor() {
        var browser = start(
                folders.database(), folders.vault(), "--CKA_DEMO_MODE=true", "--GITHUB_ISSUES_REPOSITORY=acme/shop");

        assertThat(browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY))
                        .body())
                .contains("does not name acme/shop");
        assertThat(browser.post("/api/demo/reset", naming("acme/shop")).body()).contains("is not named cka-demo");
        assertThat(github.writes).isEmpty();
    }

    private static JsonNode read(Browser browser, String path) {
        return JSON.readTree(browser.get(path).body());
    }
}
