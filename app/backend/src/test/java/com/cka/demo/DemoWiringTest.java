package com.cka.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cka.CaptureKnowledgeActionApplication;
import com.cka.core.MentionScores;
import com.cka.core.Provenance;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderFactory;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.decision.DecisionFailedException;
import com.cka.provider.decision.DecisionProvider;
import com.cka.testsupport.Browser;
import java.io.IOException;
import java.io.UncheckedIOException;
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

        static DecisionProvider inUse;

        @Bean
        ProviderFactory<DecisionProvider> model() {
            var model = mock(DecisionProvider.class);
            when(model.checkIsPaid()).thenReturn(true);
            when(model.scoreMentions(any(), any()))
                    .thenReturn(new MentionScores(Map.of("1", 0.5), 0.5, new Provenance("test", "in-use")));
            inUse = model;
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
                // The shell and the container each set some of these, and these tests are about the shipped ones.
                .initializers(app -> app.getEnvironment().getPropertySources().remove("systemEnvironment"))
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
        var others = mode.equals("not set") ? new String[0] : new String[] {"--CKA_DEMO_MODE=" + mode};
        var browser = start(folders.data().resolve("db/new.db"), folders.data().resolve("vault"), others);

        var answer = browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY));

        assertThat(answer.statusCode()).isEqualTo(404);
        assertThat(answer.body()).contains("CKA is not in demo mode");
        assertThat(read(browser, "/api/status").path("demo").asBoolean()).isFalse();
        assertThat(github.writes).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"db/new.db", "link to the real database"})
    @DisplayName("Demo mode, however it is spelled, with the real database or vault does not start, and opens neither")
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
                        folders.data().resolve("demo/new.db"), folders.data().resolve("vault"), "--CKA_DEMO_MODE=TRUE"))
                .hasStackTraceContaining("DB_PATH and VAULT_PATH are not the demo's");

        assertThat(folders.realData()).isEqualTo(before);
        assertThat(folders.data().resolve("demo/new.db")).doesNotExist();
    }

    @Test
    @DisplayName(
            "Out of demo mode it does not start with the demo's database or vault, where a reset would delete real work")
    void doesNotStartRealWorkInTheDemo() throws Exception {
        var realDatabase = folders.data().resolve("db/new.db");
        var realVault = folders.data().resolve("vault");
        var link = Files.createSymbolicLink(
                directory.resolve("link"), folders.data().resolve("demo"));
        var leadsOut = Files.createSymbolicLink(
                folders.data().resolve("demo/out"), Files.createDirectories(directory.resolve("deep/er")));
        var mountedElsewhere = Files.createDirectory(directory.resolve("mounted"));
        Files.createFile(mountedElsewhere.resolve(DemoData.VAULT_MARK));

        Files.createDirectory(folders.vault());
        var databaseElsewhere = directory.resolve("mounted.db");
        var jdbc = DemoFolders.open(databaseElsewhere);
        jdbc.execute("PRAGMA application_id = " + DemoData.DATABASE_MARK);
        DemoFolders.close(jdbc);
        // SQLite follows the link before it applies "..", so this is in data/demo.
        var throughALink = Files.createSymbolicLink(directory.resolve("through"), folders.vault())
                .resolve("../cka.db");
        for (var database : List.of(folders.database(), throughALink, databaseElsewhere)) {
            assertThatThrownBy(() -> start(database, realVault))
                    .as(database.toString())
                    .hasStackTraceContaining("CKA_DEMO_MODE is not true, but DB_PATH leads to");
        }
        var leadsNowhereYet = Files.createSymbolicLink(directory.resolve("new.db"), folders.database());
        assertThatThrownBy(() -> start(leadsNowhereYet, realVault)).hasStackTraceContaining("NoSuchFileException");
        for (var vault : List.of(
                folders.vault(),
                folders.vault().resolve("Work"),
                // CKA's vault removes ".." before it follows the link, so this is in data/demo.
                leadsOut.resolve("../vault"),
                link.resolve("vault"),
                mountedElsewhere,
                mountedElsewhere.resolve("Work"))) {
            assertThatThrownBy(() -> start(realDatabase, vault))
                    .as(vault.toString())
                    .hasStackTraceContaining("CKA_DEMO_MODE is not true, but VAULT_PATH leads to");
        }

        assertThat(folders.database()).doesNotExist();
        assertThat(realDatabase).doesNotExist();
    }

    @Test
    @DisplayName("A vault on a disk that is not plugged in does not stop real work from starting")
    void startsWithAVaultThatIsNotThere() throws Exception {
        var vault = Files.createSymbolicLink(directory.resolve("vault"), directory.resolve("not plugged in"));

        assertThat(start(folders.data().resolve("db/new.db"), vault)
                        .get("/api/status")
                        .statusCode())
                .isEqualTo(200);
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
        var vault =
                application.getBean(PipelineProviders.class).current("default").knowledge();
        assertThat(application.getBean(CapturedItems.class).storedIn(vault.storeId()))
                .extracting(CapturedItems.StoredCapture::title)
                .as("CKA knows the notes as its own")
                .containsExactlyInAnyOrderElementsOf(meetings.valueStream()
                        .map(meeting -> meeting.path("title").asString())
                        .toList());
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
    @DisplayName("After a line was moved, a second reset gives the starting state again")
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
    @DisplayName(
            "A refusal answers 409 with the reason, GitHub or the model failing answers 502, and anything else says so too")
    void saysWhatWentWrong() {
        var browser = startDemo();

        var refused = browser.post("/api/demo/reset", naming("acme/shop"));
        var empty = browser.post("/api/demo/reset", "{}");
        github.failingWrite = 1;
        var failed = browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY));
        when(AModel.inUse.scoreMentions(any(), any()))
                .thenThrow(new DecisionFailedException("no answer", null))
                .thenThrow(new UncheckedIOException(new IOException("disk full")));
        var noModel = browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY));
        var broken = browser.post("/api/demo/reset", naming(FakeDemoGitHub.REPOSITORY));

        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(refused.body()).contains("the request does not name");
        assertThat(empty.statusCode()).isEqualTo(409);
        assertThat(failed.statusCode()).isEqualTo(502);
        assertThat(failed.body()).contains("no notes or history were deleted");
        assertThat(noModel.statusCode()).isEqualTo(502);
        assertThat(noModel.body()).contains("no notes or history were deleted", "no answer");
        assertThat(broken.statusCode()).isEqualTo(500);
        assertThat(broken.body()).contains("Try again", "disk full");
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
