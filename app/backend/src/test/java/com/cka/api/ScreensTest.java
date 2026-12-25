package com.cka.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.ChainId;
import com.cka.core.Mention;
import com.cka.core.Prompt;
import com.cka.core.Provenance;
import com.cka.provider.prompt.PromptStore;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.FakeIdentityProvider;
import com.cka.testsupport.TestProviders;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Runs the browser tests in {@code app/frontend/tests-real} against this application. They need Node and
 * browsers, so CI runs this where the front end's own tests run, and {@code mvn test} skips it.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
        properties = {
            "server.port=8280",
            "cka.provider.eventbus=none",
            "cka.provider.workitem=test",
            "cka.api.allowed-origin=http://localhost:3200",
            "cka.access.local-password=",
            "cka.access.viewers=viewer@example.com",
            "cka.access.approvers=approver@example.com",
            "cka.access.administrators=administrator@example.com"
        })
@Import(TestProviders.class)
@EnabledIfEnvironmentVariable(named = "CKA_BROWSER_TESTS", matches = "true")
@DisplayName("The screens work against the real back end, for people who signed in")
class ScreensTest {

    @TempDir
    private static Path directory;

    @Autowired
    private TriageStore store;

    @Autowired
    private JdbcOperations jdbc;

    @Autowired
    private PromptStore prompts;

    @MockitoBean
    private WorkItemProvider tracker;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
        // Each signs in through a provider of their own, so the browser chooses who it is with a link.
        for (var name : List.of("viewer", "approver", "administrator")) {
            var provider = new FakeIdentityProvider();
            provider.nextPersonIs(Map.of("email", name + "@example.com", "email_verified", true), Map.of());
            var client = "spring.security.oauth2.client.";
            registry.add(client + "registration." + name + ".client-id", () -> FakeIdentityProvider.CLIENT_ID);
            registry.add(client + "registration." + name + ".client-secret", () -> "made-up-for-this-test");
            registry.add(client + "registration." + name + ".scope", () -> "openid,email");
            registry.add(client + "provider." + name + ".issuer-uri", provider::issuer);
            registry.add(client + "provider." + name + ".user-name-attribute", () -> "sub");
        }
    }

    @Test
    @DisplayName(
            "An approver's accepted and retried comments are posted once under their name, and a viewer's is refused")
    void triage() throws Exception {
        // One for each browser in tests-real/playwright.config.ts to accept, one that a viewer tries, and a failed one
        // each.
        List.of("149", "150", "151").forEach(ticket -> add(ticket, ActionState.PENDING, null));
        List.of("152", "153").forEach(ticket -> add(ticket, ActionState.FAILED, "GitHub answered 502"));
        List.of("desktop", "iphone").forEach(this::addMention);

        var tests = new ProcessBuilder("npx", "playwright", "test", "--config", "tests-real")
                .directory(new File("../frontend"))
                .redirectErrorStream(true)
                .start();
        // Copied, because Surefire talks to this process through the output that inheritIO() would share.
        tests.getInputStream().transferTo(System.out);

        assertThat(tests.waitFor())
                .as("the browser tests, whose output is above")
                .isZero();
        verify(tracker).comment(eq("149"), any());
        verify(tracker).comment(eq("150"), any());
        verify(tracker).comment(eq("152"), any());
        verify(tracker).comment(eq("153"), any());
        verify(tracker, never()).comment(eq("151"), any());
        assertThat(jdbc.queryForList("SELECT state || ' ' || coalesce(decided_by, '') FROM action", String.class))
                .containsExactly(
                        "APPLIED approver@example.com",
                        "APPLIED approver@example.com",
                        "PENDING ",
                        "APPLIED ",
                        "APPLIED ");
        assertThat(jdbc.queryForList(
                        "SELECT decider_name FROM audit_entry WHERE step = 'ACTION_RETRIED'", String.class))
                .containsExactly("approver@example.com", "approver@example.com");
        for (var project : List.of("desktop", "iphone")) {
            assertThat(prompts.versions("Planning on " + project))
                    .extracting(Prompt::instructions)
                    .containsExactly("What was planned?", "Who does what?", "What was planned?");
        }
    }

    /** Each project in tests-real/playwright.config.ts dismisses its own. */
    private void addMention(String project) {
        var scoredBy = Provenance.builder().provider("jlama").model("a-model").build();
        store.addUnmatched(
                "default", ChainId.next(), new Mention("whatever " + project + " meant", null, 0.64, scoredBy), 0.5);
    }

    private void add(String ticket, ActionState state, String error) {
        var meeting = ChainId.next();
        jdbc.update("""
                INSERT INTO meeting (pipeline_id, chain_id, source_id, title, content_type, source_uri, page_id, page_location)
                VALUES ('default', ?, 'stand-up', 'Stand-up', 'Unknown', 'x', 'a.md', 'a')""", meeting.toString());
        store.addAction(
                "default",
                meeting,
                Action.builder()
                        .type(ActionType.COMMENT)
                        .workItemId(ticket)
                        .excerpt("the polling one is still going red")
                        .confidence(0.78)
                        .threshold(0.9)
                        .decidedBy(Provenance.builder()
                                .provider("jlama")
                                .model("a-model")
                                .build())
                        .build(),
                state,
                error);
    }
}
