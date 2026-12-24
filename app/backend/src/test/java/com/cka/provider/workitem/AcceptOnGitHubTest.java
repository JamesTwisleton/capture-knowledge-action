package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import com.cka.core.Mention;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.pipeline.TriageService;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The whole application with its real GitHub client, and a stand-in for GitHub. It starts on a
 * database left by a CKA that was stopped while it was posting an accepted comment.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.workitem=github",
            "cka.workitem.github.repository=acme/shop",
            "cka.workitem.github.token=synthetic"
        })
@DisplayName("What a person accepts or links reaches GitHub once, whatever goes wrong (T15, T23)")
class AcceptOnGitHubTest {

    private static final UUID INTERRUPTED = ChainId.next();
    private static final Provenance SCORER =
            Provenance.builder().provider("anthropic").model("claude-sonnet-5").build();
    private static FakeGitHub github;

    /** What the list said, and what GitHub had been asked, when the web server came up. */
    private static List<ActionState> whenRequestsBegan;

    private static List<String> askedBefore;

    @Autowired
    private TriageService triage;

    @Autowired
    private TriageStore store;

    @Autowired
    private AuditStore audit;

    @DynamicPropertySource
    static void aDatabaseLeftByAStop(DynamicPropertyRegistry registry) throws Exception {
        github = new FakeGitHub();
        var url = "jdbc:sqlite:"
                + Files.createTempDirectory("cka-accept-on-github-test").resolve("cka.db");
        Flyway.configure()
                .dataSource(url, null, null)
                .locations("classpath:db/migration")
                .load()
                .migrate();
        try (var connection = DriverManager.getConnection(url);
                var statement = connection.createStatement()) {
            statement.executeUpdate(
                    "INSERT INTO meeting (pipeline_id, chain_id, title, content_type, source_uri, page_id,"
                            + " page_location) VALUES ('default', '" + INTERRUPTED
                            + "', 'Stand-up', 'Unknown', 'x', 'a.md', 'a')");
            statement.executeUpdate("INSERT INTO action (pipeline_id, chain_id, type, work_item_id, excerpt,"
                    + " confidence, threshold, provider, model, created_at, state, decided_by, decided_at)"
                    + " VALUES ('default', '" + INTERRUPTED + "', 'COMMENT', '1', 'about 1', 0.7, 0.9, 'anthropic',"
                    + " 'claude-sonnet-5', 1000, 'ACCEPTED', 'Sam', 2000)");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("cka.workitem.github.api-url", github::url);
    }

    @AfterAll
    static void stop() {
        github.close();
    }

    @BeforeEach
    void anEmptyRepository() {
        github.issues.clear();
        github.comments.clear();
        github.events.clear();
        github.answerAgain();
        github.requests.clear();
    }

    @Test
    @DisplayName("What a stop interrupted is a failure before the first request arrives, and is not tried again")
    void anInterruptedActionIsFailedAtStartup() {
        assertThat(whenRequestsBegan).containsExactly(ActionState.FAILED);
        assertThat(audit.chain(INTERRUPTED)).extracting(AuditEntry::step).containsExactly(AuditStep.ACTION_FAILED);
        assertThat(askedBefore).noneMatch(request -> request.contains("/issues/1"));
    }

    @Test
    @DisplayName("Ten clicks at once post one comment")
    void clicksAtOncePostOnce() {
        github.addIssue(1, "Flaky test");
        var id = propose(ActionType.COMMENT);

        try (var clicks = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var click = 0; click < 10; click++) {
                clicks.submit(() -> triage.accept(List.of(id), "Sam"));
            }
        }

        assertThat(github.comments.get("1")).hasSize(1);
        var action = store.action("default", id).orElseThrow();
        assertThat(action.state()).isEqualTo(ActionState.APPLIED);
        // GitHub's marker alone would keep it to one comment, so this is what shows that one click decided.
        assertThat(audit.chain(action.chainId()))
                .extracting(AuditEntry::step)
                .containsExactly(AuditStep.ACTION_ACCEPTED, AuditStep.ACTION_APPLIED);
    }

    @Test
    @DisplayName(
            "When GitHub's answer is lost nothing is claimed, and accepting the meeting's next proposal posts no second one")
    void aLostAnswerIsNotClaimed() {
        github.addIssue(1, "Flaky test");
        github.loseAnswers = true;

        assertThat(triage.accept(List.of(propose(ActionType.COMMENT)), "Sam"))
                .singleElement()
                .satisfies(action -> {
                    assertThat(action.state()).isEqualTo(ActionState.FAILED);
                    assertThat(action.error())
                            .contains("Could not comment on issue 1")
                            .contains("It may have been done");
                });
        // The same meeting captured again, which starts a new chain.
        github.loseAnswers = false;
        triage.accept(List.of(propose(ActionType.COMMENT)), "Sam");

        assertThat(github.comments.get("1")).hasSize(1);
    }

    @Test
    @DisplayName("A ticket closed since it was proposed: a comment fails and says so, a close has nothing to do")
    void aTicketAlreadyClosed() {
        github.issues.add(Map.of("number", 1, "title", "Finished", "state", "closed"));

        assertThat(triage.accept(List.of(propose(ActionType.COMMENT)), "Sam"))
                .extracting(TriagedAction::state, TriagedAction::error)
                .containsExactly(tuple(ActionState.FAILED, "Could not comment on issue 1: it has been closed"));
        var closed = triage.accept(List.of(propose(ActionType.CLOSE)), "Sam").getFirst();

        assertThat(closed.state()).isEqualTo(ActionState.APPLIED);
        assertThat(audit.chain(closed.chainId()).getLast().detail())
                .isEqualTo("Applied CLOSE on 1: it was already closed");
        assertThat(github.requests).allMatch(request -> request.startsWith("GET"));
    }

    @Test
    @DisplayName(
            "A comment whose answer was lost is found by the retry, not posted again, even if the ticket has closed since")
    void aRetryFindsTheCommentThatArrived() {
        github.addIssue(1, "Flaky test");
        github.loseAnswers = true;
        var id = propose(ActionType.COMMENT);
        triage.accept(List.of(id), "Sam");
        github.loseAnswers = false;
        github.issues.set(0, Map.of("number", 1, "title", "Flaky test", "state", "closed"));

        assertThat(triage.retry(id, "Sam").state()).isEqualTo(ActionState.APPLIED);

        assertThat(github.comments.get("1")).hasSize(1);
    }

    @Test
    @DisplayName("Ten clicks on retry at once post the comment that never arrived, once")
    void retriesAtOncePostOnce() {
        github.addIssue(1, "Flaky test");
        var id = propose(ActionType.COMMENT);
        github.failWritesWith(403, "No");
        assertThat(triage.accept(List.of(id), "Sam").getFirst().state()).isEqualTo(ActionState.FAILED);
        github.answerAgain();

        try (var clicks = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var click = 0; click < 10; click++) {
                clicks.submit(() -> triage.retry(id, "Sam"));
            }
        }

        var action = store.action("default", id).orElseThrow();
        assertThat(action.state()).isEqualTo(ActionState.APPLIED);
        assertThat(github.comments.get("1")).hasSize(1);
        assertThat(audit.chain(action.chainId()))
                .extracting(AuditEntry::step)
                .containsExactly(
                        AuditStep.ACTION_ACCEPTED,
                        AuditStep.ACTION_FAILED,
                        AuditStep.ACTION_RETRIED,
                        AuditStep.ACTION_APPLIED);
    }

    @Test
    @DisplayName("A close whose answer was lost: a retry finds it done, but never closes a ticket somebody reopened")
    void aRetriedCloseRespectsAReopening() {
        github.addIssue(1, "Flaky test");
        github.loseAnswers = true;
        var arrived = propose(ActionType.CLOSE);
        var reopened = propose(ActionType.CLOSE);
        triage.accept(List.of(arrived), "Sam");
        triage.accept(List.of(reopened), "Sam");
        github.loseAnswers = false;
        github.requests.clear();

        github.issues.set(0, Map.of("number", 1, "title", "Flaky test", "state", "closed"));
        assertThat(triage.retry(arrived, "Sam").state()).isEqualTo(ActionState.APPLIED);

        github.issues.set(0, Map.of("number", 1, "title", "Flaky test", "state", "open"));
        github.addEvent("reopened", Instant.now());
        var refused = triage.retry(reopened, "Sam");
        assertThat(refused.state()).isEqualTo(ActionState.FAILED);
        assertThat(refused.error()).contains("it was reopened after closing it was agreed");

        assertThat(github.requests).allMatch(request -> request.startsWith("GET"));
    }

    @Test
    @DisplayName("A ticket reopened before anybody proposed closing it can be closed")
    void anOldReopeningIsNoObjection() {
        github.addIssue(1, "Flaky test");
        github.addEvent("reopened", Instant.now().minusSeconds(60));

        assertThat(triage.accept(List.of(propose(ActionType.CLOSE)), "Sam"))
                .extracting(TriagedAction::state)
                .containsExactly(ActionState.APPLIED);
    }

    @Test
    @DisplayName("Ten clicks at once link one mention and post one comment, the one accepting would have posted")
    void linksAtOncePostOnce() {
        github.addIssue(1, "Flaky test");
        var id = findMention();

        try (var clicks = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var click = 0; click < 10; click++) {
                clicks.submit(() -> triage.link(id, "1", "Sam"));
            }
        }

        var linked = List.copyOf(github.comments.get("1"));
        assertThat(linked).hasSize(1);
        var mention = store.mention("default", id).orElseThrow();
        assertThat(audit.chain(mention.chainId()))
                .extracting(AuditEntry::step)
                .containsExactly(AuditStep.MENTION_LINKED, AuditStep.ACTION_APPLIED);

        github.comments.clear();
        triage.accept(List.of(propose(ActionType.COMMENT)), "Sam");
        assertThat(github.comments.get("1"))
                .hasSize(1)
                .allSatisfy(accepted -> assertThat(withoutChain(accepted)).isEqualTo(withoutChain(linked.getFirst())));
    }

    @ParameterizedTest
    @DisplayName(
            "Nothing outside the configured repository's open issues can be linked, and GitHub is asked for no change")
    @ValueSource(
            strings = {
                "other/shop#1",
                "https://github.com/other/shop/issues/1",
                "../../other/shop/issues/1",
                "2",
                "3",
                "4"
            })
    void onlyTheRepositorysOpenIssues(String ticket) {
        github.addIssue(1, "Flaky test");
        github.issues.add(Map.of("number", 2, "title", "A pull request", "pull_request", Map.of("url", "x")));
        github.issues.add(Map.of("number", 3, "title", "Finished", "state", "closed"));
        var id = findMention();

        assertThatThrownBy(() -> triage.link(id, ticket, "Sam")).isInstanceOf(Refused.class);

        assertThat(store.mention("default", id).orElseThrow().state()).isEqualTo("OPEN");
        assertThat(github.requests).isNotEmpty().allMatch(request -> request.startsWith("GET /repos/acme/shop/"));
    }

    private static String withoutChain(String comment) {
        return comment.replaceAll("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", "CHAIN");
    }

    private long findMention() {
        var chain = aMeeting();
        store.addUnmatched(
                "default",
                chain,
                Mention.builder()
                        .excerpt("about 1")
                        .confidence(0.64)
                        .scoredBy(SCORER)
                        .build(),
                0.5);
        return store.unmatched("default").getFirst().id();
    }

    /** One proposal about issue 1, in a chain of its own, always from the same meeting. */
    private long propose(ActionType type) {
        store.addAction(
                "default",
                aMeeting(),
                Action.builder()
                        .type(type)
                        .workItemId("1")
                        .excerpt("about 1")
                        .confidence(0.7)
                        .threshold(0.9)
                        .decidedBy(SCORER)
                        .build(),
                ActionState.PENDING,
                null);
        return store.actions("default", null, 1).getFirst().id();
    }

    private UUID aMeeting() {
        var chain = ChainId.next();
        store.addNote(
                "default",
                chain,
                Knowledge.builder()
                        .page(PageReference.builder()
                                .id("note.md")
                                .location("file:///data/vault/note.md")
                                .build())
                        .content(CapturedContent.builder()
                                .title("Sprint Refinement")
                                .contentType("Sprint Refinement")
                                .sourceUri("https://drive.example/refinement")
                                .transcript("Tom: hello.")
                                .build())
                        .summary(Summary.builder()
                                .text("Hello.")
                                .producedBy(SCORER)
                                .promptVersion(1)
                                .build())
                        .build());
        return chain;
    }

    @TestConfiguration
    static class WhenRequestsBegin {

        @Bean
        ApplicationListener<WebServerInitializedEvent> lookAtTheList(JdbcOperations jdbc) {
            return new ApplicationListener<>() {
                @Override
                public void onApplicationEvent(WebServerInitializedEvent started) {
                    askedBefore = List.copyOf(github.requests);
                    whenRequestsBegan = jdbc.query(
                            "SELECT state FROM action", (row, n) -> ActionState.valueOf(row.getString("state")));
                }
            };
        }
    }
}
