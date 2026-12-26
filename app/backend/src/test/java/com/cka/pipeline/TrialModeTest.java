package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.cka.config.PipelineConfiguration;
import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import com.cka.core.MentionScores;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.RequestedChange;
import com.cka.core.Summary;
import com.cka.core.WorkItem;
import com.cka.core.event.ActionApplied;
import com.cka.core.event.KnowledgeStored;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderChecks;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.decision.questions.OtherQuestionProvider.Other;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import com.cka.provider.triage.TrialStore;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.FakeGitHub;
import com.cka.provider.workitem.GitHubWorkItemProvider;
import com.cka.provider.workitem.TrialGate;
import com.cka.testsupport.Browser;
import com.cka.testsupport.InMemoryEventBus;
import com.cka.testsupport.TestProviders;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The whole back end, with a GitHub that counts every request that would change something. Only the judging is a mock. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.decision=test",
            "cka.provider.workitem=github",
            "cka.workitem.github.repository=acme/shop",
            "cka.workitem.github.token=github_pat_synthetic",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END,
            "cka.mcp.assistant-key=" + TrialModeTest.KEY
        })
@Import(TestProviders.class)
@DisplayName("In a trial CKA judges and records, and changes no ticket by any route (T28)")
class TrialModeTest {

    static final String KEY = "made-up-for-this-test-0123456789";

    private static final String PIPELINE = PipelineConfiguration.PIPELINE_ID;
    private static final JsonMapper JSON = new JsonMapper();
    private static final Provenance MODEL = new Provenance("test", "test-model");

    private static FakeGitHub github;

    @TempDir
    private static Path directory;

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcOperations jdbc;

    @Autowired
    private TriageStore store;

    @Autowired
    private TrialStore trialStore;

    @Autowired
    private TrialGate gate;

    @Autowired
    private Trial trial;

    @Autowired
    private TransactionOperations transaction;

    @Autowired
    private TriageService triage;

    @Autowired
    private FailedSteps failed;

    @Autowired
    private PipelineProviders providers;

    @Autowired
    private SqlThresholds thresholds;

    @Autowired
    private AuditStore audit;

    @MockitoBean
    private DecisionProvider decision;

    @MockitoBean
    private ProviderChecks checks;

    private final UUID meeting = ChainId.next();
    private ActionStage stage;
    private EventBus bus;
    private McpSyncClient assistant;

    @BeforeAll
    static void startGitHub() throws IOException {
        github = new FakeGitHub();
        List.of(1, 2, 3).forEach(number -> github.addIssue(number, "Issue " + number));
    }

    @AfterAll
    static void stopGitHub() {
        github.close();
    }

    @DynamicPropertySource
    static void scratchData(DynamicPropertyRegistry registry) {
        registry.add("cka.workitem.github.api-url", () -> github.url());
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
        registry.add("cka.vault.path", () -> directory.resolve("vault").toString());
    }

    @BeforeEach
    void assembleThePipeline() {
        List.of("meeting", "action", "unmatched_mention", "audit_entry", "failed_event", "trial_answer")
                .forEach(table -> jdbc.update("DELETE FROM " + table));
        jdbc.update("DELETE FROM sqlite_sequence");
        jdbc.update("INSERT OR REPLACE INTO trial_mode (id, is_on) VALUES (1, 0)");
        github.comments.clear();
        github.forgetRequests();
        judgesEveryTicketSure(decision);

        bus = failed.remembering(new InMemoryEventBus());
        var trail = new AuditTrail(audit, bus, Clock.systemUTC());
        trail.start();
        var recorder = new TriageRecorder(store, mock(CapturedItems.class), trialStore, bus);
        recorder.start();
        stage = new ActionStage(
                providers,
                new CommentPolicy(true),
                thresholds::current,
                10,
                Duration.ofMinutes(1),
                new TriggerPhrase("for the rubber duck"),
                bus,
                trail,
                recorder);
        stage.start();
        failed.judgeInstead(new Other("jev", decision, null), stage::handleWith);
        assistant = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                        .requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + KEY))
                        .build())
                .enableCallToolSchemaCaching(true)
                .build();
        assistant.initialize();
    }

    @AfterEach
    void disconnect() {
        assistant.close();
    }

    /** Every ticket is a comment CKA makes by itself, 3 also a close, and one passage matches no ticket. */
    private static void judgesEveryTicketSure(DecisionProvider decision) {
        reset(decision);
        doAnswer(call -> {
                    List<WorkItem> tickets = call.getArgument(1);
                    return new MentionScores(
                            tickets.stream().collect(Collectors.toMap(WorkItem::id, _ -> 0.95)), 0.7, MODEL);
                })
                .when(decision)
                .scoreMentions(any(), any());
        doReturn(Optional.of(new RequestedChange(ActionType.CLOSE, 0.97, MODEL)))
                .when(decision)
                .requestedChange(any(), any());
    }

    private static KnowledgeStored stored(UUID chain, String title) {
        return stored(chain, title, title);
    }

    private static KnowledgeStored stored(UUID chain, String sourceId, String title) {
        return new KnowledgeStored(
                PIPELINE,
                chain,
                new Knowledge(
                        new PageReference("vault", "a.md", "notes/a"),
                        CapturedContent.builder()
                                .sourceId(sourceId)
                                .title(title)
                                .contentType("Unknown")
                                .sourceUri("x")
                                .transcript("For the rubber duck, close 3.")
                                .build(),
                        new Summary("x", MODEL, 1)));
    }

    private void hold(UUID chain, String title) {
        bus.publish(stored(chain, title));
    }

    private void switchTo(boolean on) {
        trial.switchTo(on, "Priya");
    }

    private TriagedAction action(ActionType type, String ticket) {
        return triage.actions(null, 100).stream()
                .filter(action -> action.type() == type && action.workItemId().equals(ticket))
                .findFirst()
                .orElseThrow();
    }

    private long proposal(ActionType type, String ticket) {
        return action(type, ticket).id();
    }

    private long mention() {
        return store.unmatched(PIPELINE, 1).getFirst().id();
    }

    private McpSchema.CallToolResult call(String tool, Map<String, Object> arguments) {
        return assistant.callTool(
                McpSchema.CallToolRequest.builder(tool).arguments(arguments).build());
    }

    private Browser local() {
        return new Browser(port).signInAsLocal("made-up-for-this-test");
    }

    @Test
    @DisplayName("Without a trial the same meeting is posted about, so the stand-in does notice")
    void theStandInNoticesAWrite() {
        hold(meeting, "Stand-up");
        triage.accept(List.of(proposal(ActionType.CLOSE, "3")), "Sam");

        assertThat(github.writes()).hasSize(4).anyMatch(write -> write.startsWith("PATCH "));
        assertThat(github.comments).containsOnlyKeys("1", "2", "3");
    }

    @Test
    @DisplayName("Judging proposes what it would have posted, and says so")
    void judging() {
        switchTo(true);

        hold(meeting, "Stand-up");

        assertThat(github.writes()).isEmpty();
        assertThat(triage.actions(null, 100))
                .extracting(TriagedAction::state)
                .containsExactly(ActionState.PENDING, ActionState.PENDING, ActionState.PENDING, ActionState.PENDING);
        assertThat(details()).contains("Proposed COMMENT on 1, and did not do it by itself. Trial mode is on");
        // A close always waits for a person, so the trial changed nothing about it.
        assertThat(details()).contains("Proposed CLOSE on 3");
    }

    private List<String> details() {
        return details(meeting);
    }

    private List<String> details(UUID meeting) {
        return audit.chain(meeting).stream().map(entry -> entry.detail()).toList();
    }

    @ParameterizedTest
    @CsvSource({"renamed, Drive:1, Refinement", "moved, Drive:2, Stand-up"})
    @DisplayName("A meeting from the trial is recognised by its ID or by its title when it is captured again")
    void recognisedAgain(String how, String sourceId, String title) {
        switchTo(true);
        bus.publish(stored(meeting, "Drive:1", "Stand-up"));
        switchTo(false);

        var again = ChainId.next();
        bus.publish(stored(again, sourceId, title));
        triage.accept(List.of(proposal(ActionType.COMMENT, "1")), "Sam");
        assertThat(github.writes()).isEmpty();

        bus.publish(stored(ChainId.next(), "Drive:3", "Another meeting"));
        assertThat(github.comments).containsOnlyKeys("1", "2", "3");
    }

    @Test
    @DisplayName("A proposal from before the trial stays an ordinary one, though a meeting in the trial has its title")
    void aSharedTitle() {
        store.addNote(PIPELINE, meeting, stored(meeting, "Drive:1", "Stand-up").knowledge());
        store.addAction(PIPELINE, meeting, comment("1"), ActionState.PENDING, null);
        switchTo(true);
        bus.publish(stored(ChainId.next(), "Drive:2", "Stand-up"));

        assertThat(action(ActionType.COMMENT, "1").inTrial()).isTrue(); // The newer one.
        assertThat(store.action(PIPELINE, 1).orElseThrow().inTrial()).isFalse();
        assertThatThrownBy(() -> triage.accept(List.of(1L), "Sam")).isInstanceOf(Refused.class);
        switchTo(false);
        triage.accept(List.of(1L), "Sam");

        assertThat(github.comments).containsOnlyKeys("1");
    }

    @Test
    @DisplayName("Switched on and off again while a comment is on its way, it still holds that meeting back")
    void switchedOnAndOffWhilePosting() {
        // The first comment meets a gate that says on, and whoever asks after that is told off.
        var flickering = mock(TrialStore.class, delegatesTo(trialStore));
        doReturn(new TrialStore.Mode(true, true, null, null))
                .doReturn(new TrialStore.Mode(false, true, null, null))
                .when(flickering)
                .mode();
        var tracker = new GitHubWorkItemProvider(github.url(), "acme/shop", "made-up", new TrialGate(flickering));

        judge(tracker);

        assertThat(github.writes()).isEmpty();
        assertThat(triage.actions(ActionState.PENDING, 9)).hasSize(4).allMatch(TriagedAction::inTrial);
    }

    @Test
    @DisplayName("Switched on between two comments, it holds back the second, and the meeting joins the trial")
    void switchedOnWhilePosting() {
        bus.subscribe("test", ActionApplied.class, _ -> switchTo(true));

        hold(meeting, "Stand-up");
        switchTo(false);

        assertThat(github.writes()).hasSize(1);
        assertThat(triage.actions(ActionState.FAILED, 9)).isEmpty();
        triage.accept(
                triage.actions(ActionState.PENDING, 9).stream()
                        .filter(action -> action.type() == ActionType.COMMENT)
                        .map(TriagedAction::id)
                        .toList(),
                "Sam");
        assertThat(github.writes()).hasSize(1);
        assertThat(trial.list(meeting, List.of(), "Sam").wouldHaveDone())
                .extracting(TrialStore.Finding::type, TrialStore.Finding::withoutAsking)
                .containsExactlyInAnyOrder(
                        tuple(ActionType.COMMENT, true),
                        tuple(ActionType.COMMENT, true),
                        tuple(ActionType.COMMENT, true),
                        tuple(ActionType.CLOSE, false));
    }

    /** Judges a meeting with this tracker in place of the one CKA was started with. */
    private void judge(GitHubWorkItemProvider tracker) {
        new ActionStage(
                        _ -> new ProviderSet(null, null, decision, tracker),
                        new CommentPolicy(true),
                        thresholds::current,
                        10,
                        Duration.ofMinutes(1),
                        new TriggerPhrase("for the rubber duck"),
                        bus,
                        new AuditTrail(audit, bus, Clock.systemUTC()),
                        new TriageRecorder(store, mock(CapturedItems.class), trialStore, bus))
                .handleWith(stored(meeting, "Stand-up"), decision);
    }

    /** Each way a person or an assistant can have something done to a ticket. */
    private enum Route {
        ACCEPT_COMMENTS(test -> test.triage.accept(
                List.of(test.proposal(ActionType.COMMENT, "1"), test.proposal(ActionType.COMMENT, "2")), "Sam")),
        ACCEPT_CLOSE(test -> test.triage.accept(List.of(test.proposal(ActionType.CLOSE, "3")), "Sam")),
        ACCEPT_ON_THE_PAGE(test ->
                test.local().post("/api/actions/accept", "{\"ids\":[" + test.proposal(ActionType.COMMENT, "1") + "]}")),
        LINK(test -> {
            // Its own comment on 1 is out of the way first, or the link would add none.
            test.jdbc.update("DELETE FROM action WHERE work_item_id = '1'");
            return test.triage.link(test.mention(), "1", "Sam");
        }),
        ASSISTANT_APPROVES(test ->
                test.call("approve_comment", Map.of("itemId", test.proposal(ActionType.COMMENT, "1")))),
        ASSISTANT_LINKS(test -> {
            test.jdbc.update("DELETE FROM action WHERE work_item_id = '1'");
            return test.call("resolve_unmatched_mention", Map.of("mentionId", test.mention(), "ticket", "1"));
        }),
        SAME_EVENT_AGAIN(test -> {
            test.hold(test.meeting, "Stand-up");
            return null;
        }),
        CAPTURED_AGAIN(test -> {
            test.hold(ChainId.next(), "Stand-up");
            return null;
        }),
        SWITCHED_PROVIDER(test -> {
            test.stage.handleWith(stored(test.meeting, "Stand-up"), test.decision);
            return null;
        });

        private final Function<TrialModeTest, Object> take;

        Route(Function<TrialModeTest, Object> take) {
            this.take = take;
        }
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("No route writes during the trial")
    void noRouteWritesDuringTheTrial(Route route) {
        switchTo(true);
        hold(meeting, "Stand-up");

        route.take.apply(this);

        assertThat(github.writes()).isEmpty();
        assertThat(triage.actions(ActionState.FAILED, 100)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("Nor afterwards, about a meeting that was in it")
    void noRouteWritesAfterwards(Route route) {
        switchTo(true);
        hold(meeting, "Stand-up");
        switchTo(false);
        assertThat(github.writes()).isEmpty();

        route.take.apply(this);

        assertThat(github.writes()).isEmpty();
        assertThat(triage.actions(ActionState.FAILED, 100)).isEmpty();
    }

    @Test
    @DisplayName("An answer in the trial is kept under the person's name, and the chain says nothing was done")
    void anAnswerIsKept() {
        switchTo(true);
        hold(meeting, "Stand-up");

        assertThat(triage.accept(List.of(proposal(ActionType.CLOSE, "3")), "Sam"))
                .extracting(TriagedAction::state, TriagedAction::decidedBy)
                .containsExactly(tuple(ActionState.ACCEPTED_IN_TRIAL, "Sam"));
        triage.reject(List.of(proposal(ActionType.COMMENT, "1")), "Sam");
        triage.failInterrupted(); // as the next start does

        assertThat(action(ActionType.CLOSE, "3").state()).isEqualTo(ActionState.ACCEPTED_IN_TRIAL);
        assertThat(details())
                .contains(
                        "Accepted CLOSE on 3",
                        "Did not carry out CLOSE on 3, because the meeting is part of a trial",
                        "Rejected COMMENT on 1");
    }

    @ParameterizedTest
    @EnumSource(Retry.class)
    @DisplayName("A meeting whose judging failed in the trial stays in it when it is judged later")
    void judgedLater(Retry retry) {
        doThrow(new IllegalStateException("down")).when(decision).scoreMentions(any(), any());
        switchTo(true);
        assertThatThrownBy(() -> hold(meeting, "Stand-up")).hasMessageContaining("down");
        failedStep();
        switchTo(false);
        judgesEveryTicketSure(decision);

        retry.press.apply(this);
        await().untilAsserted(() -> {
            assertThat(triage.actions(null, 100)).hasSize(4).allMatch(TriagedAction::inTrial);
            assertThat(trialStore.meetings(PIPELINE)).hasSize(1);
        });

        assertThat(github.writes()).isEmpty();
    }

    private enum Retry {
        RETRY(test -> test.failed.retry(1, "Sam")),
        SWITCH_PROVIDER(test -> test.failed.switchProvider(1, "Sam")),
        ASSISTANT(test -> test.call("retry_failure", Map.of("stepId", 1)));

        private final Function<TrialModeTest, Object> press;

        Retry(Function<TrialModeTest, Object> press) {
            this.press = press;
        }
    }

    private void failedStep() {
        jdbc.update(
                """
                INSERT INTO failed_event (pipeline_id, chain_id, title, subscriber, message_id, type, body, error,
                    decision_failed, failed_at, state)
                VALUES (?, ?, 'Stand-up', 'action', ?, 'KnowledgeStored', ?, 'down', 1, 0, 'FAILED')""",
                PIPELINE,
                meeting.toString(),
                UUID.randomUUID().toString(),
                JSON.writeValueAsBytes(stored(meeting, "Stand-up")));
    }

    @Test
    @DisplayName("What waited or failed before the trial is refused during it, and can be done after it")
    void fromBeforeTheTrial() {
        store.addNote(PIPELINE, meeting, stored(meeting, "Stand-up").knowledge());
        store.addAction(PIPELINE, meeting, comment("1"), ActionState.PENDING, null);
        store.addAction(PIPELINE, meeting, comment("2"), ActionState.FAILED, "GitHub answered 502");
        switchTo(true);

        assertThatThrownBy(() -> triage.accept(List.of(1L), "Sam"))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("Trial mode is on");
        assertThatThrownBy(() -> triage.retry(2, "Sam")).isInstanceOf(Refused.class);
        store.addUnmatched(PIPELINE, meeting, new com.cka.core.Mention("the old ticket", null, 0.6, MODEL), 0.5);
        assertThatThrownBy(() -> triage.link(mention(), "3", "Sam")).isInstanceOf(Refused.class);
        assertThat(github.writes()).isEmpty();
        assertThat(store.unmatched(PIPELINE, 1).getFirst().state()).isEqualTo("OPEN");

        switchTo(false);
        triage.accept(List.of(1L), "Sam");
        triage.retry(2, "Sam");
        triage.link(mention(), "3", "Sam");

        assertThat(github.comments).containsOnlyKeys("1", "2", "3");
    }

    @Test
    @DisplayName("A comment that failed before its meeting was in a trial is not retried afterwards")
    void aFailureOfAMeetingInTheTrial() {
        store.addNote(PIPELINE, meeting, stored(meeting, "Stand-up").knowledge());
        store.addAction(PIPELINE, meeting, comment("1"), ActionState.FAILED, "GitHub answered 502");
        switchTo(true);
        hold(meeting, "Stand-up");
        switchTo(false);

        assertThatThrownBy(() -> triage.retry(1, "Sam")).hasMessageContaining("part of a trial");
        assertThat(github.writes()).isEmpty();
        assertThat(triage.dismissFailed(1, "Sam").state()).isEqualTo(ActionState.DISMISSED);
    }

    private static Action comment(String ticket) {
        return Action.builder()
                .type(ActionType.COMMENT)
                .workItemId(ticket)
                .excerpt("x")
                .confidence(0.7)
                .threshold(0.9)
                .decidedBy(MODEL)
                .build();
    }

    @Test
    @DisplayName("Switched on while a meeting is being judged, it holds that meeting back too")
    void switchedOnWhileJudging() {
        doAnswer(_ -> {
                    switchTo(true);
                    return Optional.empty();
                })
                .when(decision)
                .requestedChange(any(), any());

        hold(meeting, "Stand-up");

        assertThat(github.writes()).isEmpty();
        assertThat(triage.actions(ActionState.PENDING, 100)).hasSize(3);
    }

    @Test
    @DisplayName("Whoever already holds the tracker is stopped at it, whatever they call, the demo's calls too")
    void nothingGetsRoundTheGate() {
        var tracker = (GitHubWorkItemProvider) providers.current(PIPELINE).workItems();
        var words = new CommentPolicy(true)
                .comment(meeting, stored(meeting, "Stand-up").knowledge(), "x");
        switchTo(true);

        List.<Runnable>of(
                        () -> tracker.comment("1", words),
                        () -> tracker.close("1", false),
                        () -> tracker.createIssue(Map.of(), Map.class),
                        () -> tracker.updateIssue(1, Map.of(), Map.class),
                        () -> tracker.deleteComment(1))
                .forEach(write -> assertThatThrownBy(write::run)
                        .isInstanceOf(TrialGate.HeldBack.class)
                        .hasMessage("Trial mode is on, so nothing was sent to the ticket"));

        assertThat(github.writes()).isEmpty();
        assertThat(tracker.candidatePool()).hasSize(3);
    }

    @Test
    @DisplayName(
            "If the database no longer says whether it is on, CKA posts nothing, says why, and can be switched again")
    void theSwitchIsLost() throws Exception {
        store.addNote(PIPELINE, meeting, stored(meeting, "Stand-up").knowledge());
        store.addAction(PIPELINE, meeting, comment("1"), ActionState.PENDING, null);
        jdbc.update("DELETE FROM trial_mode");

        var another = ChainId.next();
        hold(another, "Refinement");
        assertThat(details(another))
                .contains(
                        "Proposed COMMENT on 2, and did not do it by itself. CKA cannot tell whether trial mode is on");
        assertThatThrownBy(() -> triage.accept(List.of(1L), "Sam")).isInstanceOf(Refused.class);
        var tracker = (GitHubWorkItemProvider) providers.current(PIPELINE).workItems();
        assertThatThrownBy(() -> tracker.close("1", false))
                .hasMessage("CKA cannot tell whether trial mode is on, so nothing was sent to the ticket");
        assertThat(github.writes()).isEmpty();
        assertThat(JSON.readTree(local().get("/api/trial").body())
                        .at("/mode/known")
                        .asBoolean(true))
                .isFalse();

        // Also "on", which it already counted as.
        switchTo(true);
        assertThat(trialStore.mode().known()).isTrue();
        switchTo(false);
        triage.accept(List.of(1L), "Sam");
        assertThat(github.comments).containsOnlyKeys("1");
    }

    @Test
    @DisplayName("If it cannot be read, nothing is sent, the failure says why, and the meeting is not in a trial")
    void theSwitchCannotBeRead() {
        var unreadable = mock(TrialStore.class);
        when(unreadable.mode()).thenThrow(new DataAccessResourceFailureException("disk I/O error"));
        var tracker = new GitHubWorkItemProvider(github.url(), "acme/shop", "made-up", new TrialGate(unreadable));

        assertThatThrownBy(() -> tracker.close("1", false))
                .hasMessage("CKA cannot tell whether trial mode is on, so nothing was sent to the ticket")
                .hasRootCauseMessage("disk I/O error");
        judge(tracker);
        assertThat(triage.actions(ActionState.FAILED, 9)).hasSize(3).allSatisfy(failed -> {
            assertThat(failed.inTrial()).isFalse();
            assertThat(failed.error()).startsWith("CKA cannot tell whether trial mode is on");
        });
        assertThat(github.writes()).isEmpty();
    }

    @Test
    @DisplayName("A person switches it on the page, and the audit trail says who did, once for each change")
    void switching() throws Exception {
        var browser = local();

        var on = browser.change("PUT", "/api/trial", "{\"on\":true}");
        browser.change("PUT", "/api/trial", "{\"on\":true}");

        assertThat(on.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(on.body()).at("/mode/changedBy").asString()).isEqualTo("local");
        assertThat(JSON.readTree(browser.get("/api/me").body())
                        .path("trialMode")
                        .asString())
                .isEqualTo("Trial mode is on");
        browser.change("PUT", "/api/trial", "{\"on\":false}");
        assertThat(JSON.readTree(browser.get("/api/me").body())
                        .path("trialMode")
                        .isNull())
                .isTrue();
        assertThat(browser.change("PUT", "/api/trial", "{}").statusCode()).isEqualTo(400);
        assertThat(jdbc.queryForList(
                        "SELECT detail || ' by ' || decider_name FROM audit_entry ORDER BY id", String.class))
                .containsExactly("Switched trial mode on by local", "Switched trial mode off by local");
    }

    @Test
    @DisplayName("Without an audit trail it cannot be switched, because nobody could say who did")
    void needsTheAuditTrail() {
        var unaudited = new Trial(PIPELINE, trialStore, gate, null, null);

        assertThatThrownBy(() -> unaudited.switchTo(true, "Sam")).hasMessageContaining("CKA_PROVIDER_AUDIT");
        assertThat(trialStore.isOn()).isFalse();

        var full = mock(AuditStore.class);
        doThrow(new IllegalStateException("disk full")).when(full).record(any());
        var unsaved = new Trial(PIPELINE, trialStore, gate, new AuditTrail(full, bus, Clock.systemUTC()), transaction);
        assertThatThrownBy(() -> unsaved.switchTo(true, "Sam")).hasMessage("disk full");
        assertThat(trialStore.isOn()).isFalse();
    }

    @Test
    @DisplayName("Every tool says that it is on, also when it refuses, and none does otherwise")
    void everyToolSaysSo() {
        hold(meeting, "Stand-up");
        var tools = assistant.listTools().tools();
        assertThat(tools).hasSize(14);

        for (var on : List.of(false, true)) {
            switchTo(on);
            for (var tool : tools) {
                var answer = call(tool.name(), argumentsFor(tool));
                assertThat(answer.content().toString().contains("Trial mode is on: "))
                        .as(tool.name())
                        .isEqualTo(on);
                if (answer.structuredContent() != null) {
                    JsonNode fields = JSON.valueToTree(answer.structuredContent());
                    assertThat(fields.has("trialMode")).as(tool.name()).isEqualTo(on);
                }
            }
        }
    }

    /** Enough to be answered, or refused in words: none names something that exists, except a meeting. */
    private Map<String, Object> argumentsFor(McpSchema.Tool tool) {
        @SuppressWarnings("unchecked")
        var fields = ((Map<String, Object>) tool.inputSchema().get("properties")).keySet();
        var all = Map.<String, Object>of(
                "itemId", 999, "mentionId", 999, "meetingId", meeting.toString(), "ticket", "none", "title", "");
        return all.entrySet().stream()
                .filter(argument -> fields.contains(argument.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    @Test
    @DisplayName(
            "What CKA would have done is shown only once somebody has said what was discussed, and they say it once")
    void theComparison() throws Exception {
        switchTo(true);
        hold(meeting, "Stand-up");
        var browser = local();
        var before = JSON.readTree(browser.get("/api/trial").body()).at("/meetings/0");
        var path = "/api/trial/meetings/" + meeting + "/tickets";

        for (var mistake : List.of("and", "", "#")) {
            assertThat(browser.post(path, "{\"tickets\":[\"142\",\"" + mistake + "\"]}")
                            .statusCode())
                    .isEqualTo(400);
        }
        var after = JSON.readTree(
                browser.post(path, "{\"tickets\":[\" #2\",\"9\",\"9\"]}").body());

        assertThat(before.path("title").asString()).isEqualTo("Stand-up");
        assertThat(before.path("wouldHaveDone").isNull()).isTrue();
        assertThat(after.at("/listed/tickets").toString()).isEqualTo("[\"2\",\"9\"]");
        assertThat(after.at("/listed/by").asString()).isEqualTo("local");
        assertThat(after.path("wouldHaveDone").toString())
                .contains(
                        "{\"workItemId\":\"1\",\"type\":\"COMMENT\",\"withoutAsking\":true,\"confidence\":0.95}",
                        "{\"workItemId\":\"3\",\"type\":\"CLOSE\",\"withoutAsking\":false,\"confidence\":0.97}");
        // The front end's tests are built against the example.
        var example = JSON.readTree(Path.of("src/test/resources/api/trial.json"));
        assertThat(JSON.readTree(browser.get("/api/trial").body()).propertyNames())
                .containsExactlyElementsOf(example.propertyNames());
        for (var place : List.of("", "/listed", "/wouldHaveDone/0")) {
            assertThat(after.at(place).propertyNames())
                    .containsExactlyElementsOf(example.at("/meetings/1" + place).propertyNames());
        }
        assertThat(browser.post(path, "{\"tickets\":[]}").statusCode()).isEqualTo(409);
        assertThat(JSON.readTree(browser.get("/api/trial").body()).at("/meetings/0"))
                .isEqualTo(after);
        assertThat(browser.post("/api/trial/meetings/" + ChainId.next() + "/tickets", "{\"tickets\":[]}")
                        .statusCode())
                .isEqualTo(404);
        assertThat(browser.post(path, "{}").statusCode()).isEqualTo(400);
    }

    @Test
    @DisplayName("It leaves out a ticket that a person linked, and a meeting that CKA never finished judging")
    void theComparisonIsCkasOwn() {
        switchTo(true);
        doAnswer(_ -> new MentionScores(Map.of("1", 0.95, "2", 0.1, "3", 0.1), 0.7, MODEL))
                .when(decision)
                .scoreMentions(any(), any());
        hold(meeting, "Stand-up");
        assertThat(store.unmatched(PIPELINE, 1).getFirst().inTrial()).isTrue();
        triage.link(mention(), "2", "Sam");
        assertThat(details()).contains("Did not carry out COMMENT on 2, because the meeting is part of a trial");
        doThrow(new IllegalStateException("down")).when(decision).scoreMentions(any(), any());
        assertThatThrownBy(() -> hold(ChainId.next(), "Refinement")).hasMessageContaining("down");

        assertThatThrownBy(() -> hold(meeting, "Stand-up")).hasMessageContaining("down");
        // Captured again, it would have a second blank list.
        judgesEveryTicketSure(decision);
        hold(ChainId.next(), "Stand-up");

        trial.list(meeting, List.of(), "Sam");

        assertThat(trialStore.meetings(PIPELINE)).hasSize(1);
        assertThat(trialStore.meetings(PIPELINE).getFirst().wouldHaveDone())
                .extracting(TrialStore.Finding::workItemId)
                .containsExactly("1");
    }
}
