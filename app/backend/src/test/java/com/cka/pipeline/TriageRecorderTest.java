package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Decider;
import com.cka.core.Knowledge;
import com.cka.core.Mention;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.event.ActionApplied;
import com.cka.core.event.ActionFailed;
import com.cka.core.event.ActionProposed;
import com.cka.core.event.ContentCaptured;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.UnstoredCapture;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import com.cka.provider.triage.TriagedMeeting;
import com.cka.provider.triage.TrialStore;
import com.cka.provider.triage.UnmatchedMention;
import com.cka.testsupport.InMemoryEventBus;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** Events in, and what the screens will be sent out, on a real database. */
@SpringBootTest(properties = "cka.provider.eventbus=none")
@DisplayName("What the pipeline announces is kept for people to see and decide on (T15)")
class TriageRecorderTest {

    private static final UUID REFINEMENT = UUID.fromString("01a29d20-56c0-7000-8000-000000000001");
    private static final UUID STAND_UP = UUID.fromString("01a29d36-9610-7000-8000-000000000002");

    @Autowired
    private JdbcOperations jdbc;

    /** The application's own, so that times are written as the API will write them. */
    @Autowired
    private JsonMapper json;

    private final CapturedItems captured = mock(CapturedItems.class);
    private final InMemoryEventBus bus = new InMemoryEventBus();
    private TriageStore triage;
    private TriageStore later;
    private TriageRecorder recorder;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-triage-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void anEmptyTriage() {
        // The numbering too, because the contract names the actions by number.
        List.of("meeting", "action", "unmatched_mention", "sqlite_sequence")
                .forEach(table -> jdbc.update("DELETE FROM " + table));
        triage = new TriageStore(jdbc, at("2026-12-22T09:42:52Z"));
        later = new TriageStore(jdbc, at("2026-12-22T10:02:00Z"));
        recorder = new TriageRecorder(triage, captured, mock(TrialStore.class), bus);
        recorder.start();
    }

    @Test
    @DisplayName("Meetings, actions and unmatched mentions come out exactly as the example JSON says")
    void theContractHolds() throws IOException {
        tellTheStory();

        assertSentAs("meetings.json", triage.meetings("default", 50));
        assertSentAs("actions.json", triage.actions("default", null, 100));
        assertSentAs("unmatched-mentions.json", triage.unmatched("default", 50));
        assertSentAs(
                "unstored.json",
                List.of(new UnstoredCapture(
                        "google-drive:Stand-up", "Stand-up", Instant.parse("2026-12-22T10:05:30Z"))));
    }

    @Test
    @DisplayName("An event that cannot be stored is not counted as handled")
    void aFailedWriteFailsItsEvent() {
        var broken = mock(TriageStore.class);
        doThrow(new IllegalStateException("the database is locked"))
                .when(broken)
                .addMeeting(any(), any(), any());
        var brokenBus = new InMemoryEventBus();
        new TriageRecorder(broken, captured, mock(TrialStore.class), brokenBus).start();

        assertThatThrownBy(() -> brokenBus.publish(captured(REFINEMENT, "Refinement")))
                .hasMessage("the database is locked");
    }

    @Test
    @DisplayName("A meeting counts as stored the moment its note is announced, and by its own ID")
    void aStoredNoteIsConfirmed() {
        var event = stored(REFINEMENT, "Refinement", "first.md");

        bus.publish(event);

        verify(captured).confirmStored("Refinement", event.knowledge().page());
    }

    @Test
    @DisplayName("Everything arriving a second time changes nothing, people's decisions included")
    void aRepeatChangesNothing() throws IOException {
        tellTheStory();

        bus.published().forEach(bus::publish);
        recorder.mentionUnmatched(captured(REFINEMENT, "Sprint 14 refinement"), unmatched(), 0.5);

        assertSentAs("meetings.json", triage.meetings("default", 50));
        assertSentAs("actions.json", triage.actions("default", null, 100));
        assertSentAs("unmatched-mentions.json", triage.unmatched("default", 50));
    }

    @Test
    @DisplayName("A no is a rejection or giving up, for that ticket and that meeting, also when captured again")
    void whatCountsAsANo() {
        bus.publish(captured(REFINEMENT, "Refinement"));
        for (var ticket : List.of("1", "2", "3")) {
            bus.publish(proposed(action(ActionType.COMMENT, ticket, "x", 0.7)));
        }
        bus.publish(failed(action(ActionType.COMMENT, "4", "x", 0.95)));
        bus.publish(failed(action(ActionType.COMMENT, "5", "x", 0.95)));
        bus.publish(proposed(action(ActionType.CLOSE, "1", "x", 0.95)));
        triage.decide("default", 2, false, Decider.human("Sam"), false);
        triage.decide("default", 3, true, Decider.human("Sam"), false);
        triage.dismiss("default", 5);
        triage.decide("default", 6, false, Decider.human("Sam"), false);

        assertThat(List.of("1", "2", "3", "4", "5"))
                .filteredOn(ticket -> turnedDown("default", REFINEMENT, "Refinement", ticket))
                .containsExactly("2", "5");
        assertThat(turnedDown("default", ChainId.next(), "Refinement", "2"))
                .as("captured again")
                .isTrue();
        assertThat(turnedDown("default", ChainId.next(), "Planning", "2"))
                .as("another meeting")
                .isFalse();
        assertThat(turnedDown("team-b", REFINEMENT, "Refinement", "2"))
                .as("another pipeline")
                .isFalse();

        var again = ChainId.next();
        for (var ticket : List.of("2", "5")) {
            triage.addAction(
                    "default", again, action(ActionType.COMMENT, ticket, "x", 0.95), ActionState.PENDING, null);
        }
        triage.decide("default", 7, true, Decider.human("Sam"), false);
        assertThat(turnedDown("default", again, "Refinement", "2"))
                .as("approved this time")
                .isFalse();
        triage.finish("default", 7, "GitHub answered 502");
        assertThat(turnedDown("default", again, "Refinement", "2"))
                .as("approved, and it failed")
                .isFalse();
        triage.retry("default", 7);
        triage.finish("default", 7, null);
        assertThat(turnedDown("default", again, "Refinement", "2"))
                .as("approved and posted")
                .isFalse();
        assertThat(turnedDown("default", again, "Refinement", "5"))
                .as("asked again and not answered")
                .isTrue();
        var failed = ChainId.next();
        triage.addAction("default", failed, action(ActionType.COMMENT, "2", "x", 0.95), ActionState.FAILED, "x");
        assertThat(turnedDown("default", failed, "Refinement", "2"))
                .as("failed, and approved by nobody")
                .isTrue();

        // Its row can be missing, because the event that adds it can fail.
        jdbc.update("DELETE FROM meeting");
        assertThat(turnedDown("default", REFINEMENT, "Refinement", "2")).isTrue();
    }

    @Test
    @DisplayName("A no is for the meeting with that source ID, and for any with that title")
    void whichMeetingANoIsAbout() {
        var monday = content("Stand-up", "drive:monday");
        triage.addMeeting("default", REFINEMENT, monday);
        triage.addAction("default", REFINEMENT, action(ActionType.COMMENT, "1", "x", 0.95), ActionState.REJECTED, null);
        var comment = action(ActionType.COMMENT, "1", "x", 0.95);

        assertThat(triage.turnedDown("default", ChainId.next(), content("Renamed", "drive:monday"), comment))
                .as("the same meeting, renamed and captured again")
                .isTrue();
        assertThat(triage.turnedDown("default", ChainId.next(), content("Stand-up", "drive:moved"), comment))
                .as("its files moved, or another meeting with the same title")
                .isTrue();
        assertThat(triage.turnedDown("default", ChainId.next(), content("Planning", "drive:tuesday"), comment))
                .as("another meeting")
                .isFalse();
    }

    private boolean turnedDown(String pipeline, UUID chainId, String title, String ticket) {
        return triage.turnedDown(pipeline, chainId, content(title), action(ActionType.COMMENT, ticket, "x", 0.95));
    }

    @Test
    @DisplayName("Judged again after a restart, an applied comment replaces what nobody decided, and nothing else does")
    void aSecondJudgingKeepsDecisionsAndShowsWhatWasPosted() {
        bus.publish(captured(REFINEMENT, "Refinement"));
        for (var ticket : List.of("1", "2", "3")) {
            bus.publish(proposed(action(ActionType.COMMENT, ticket, "first", 0.78)));
        }
        bus.publish(failed(action(ActionType.COMMENT, "4", "first", 0.95)));
        bus.publish(applied(action(ActionType.COMMENT, "5", "first", 0.95)));
        bus.publish(failed(action(ActionType.COMMENT, "6", "first", 0.95)));
        triage.decide("default", 2, false, Decider.human("Sam"), false);
        triage.decide("default", 3, true, Decider.human("Sam"), false);
        triage.finish("default", 3, "GitHub answered 502");

        for (var ticket : List.of("1", "2", "3", "4", "5")) {
            bus.publish(applied(Action.builder()
                    .type(ActionType.COMMENT)
                    .workItemId(ticket)
                    .excerpt("second")
                    .confidence(0.86)
                    .threshold(0.8)
                    .decidedBy(
                            Provenance.builder().provider("jev").model("jev-1").build())
                    .build()));
        }
        bus.publish(proposed(action(ActionType.COMMENT, "5", "third", 0.7)));
        bus.publish(proposed(action(ActionType.COMMENT, "6", "second", 0.7)));

        var scoredFirst = "anthropic/claude-sonnet-5";
        assertThat(triage.actions("default", null, 10))
                .extracting(
                        TriagedAction::workItemId,
                        TriagedAction::excerpt,
                        TriagedAction::confidence,
                        TriagedAction::threshold,
                        action -> action.provider() + "/" + action.model(),
                        TriagedAction::state,
                        TriagedAction::error)
                .containsExactlyInAnyOrder(
                        tuple("1", "second", 0.86, 0.8, "jev/jev-1", ActionState.APPLIED, null),
                        tuple("2", "first", 0.78, 0.9, scoredFirst, ActionState.REJECTED, null),
                        tuple("3", "first", 0.78, 0.9, scoredFirst, ActionState.FAILED, "GitHub answered 502"),
                        tuple("4", "second", 0.86, 0.8, "jev/jev-1", ActionState.APPLIED, null),
                        tuple("5", "first", 0.95, 0.9, scoredFirst, ActionState.APPLIED, null),
                        tuple("6", "first", 0.95, 0.9, scoredFirst, ActionState.FAILED, "GitHub answered 502"));
        assertThat(triage.meetings("default", 1))
                .extracting(TriagedMeeting::actions)
                .containsExactly(new TriagedMeeting.Counts(0, 3, 2, 1));
    }

    @Test
    @DisplayName("A note announced before its meeting still gives one stored meeting, with the latest note")
    void eventsMayArriveOutOfOrder() {
        bus.publish(stored(REFINEMENT, "Refinement", "first.md"));
        bus.publish(captured(REFINEMENT, "Refinement"));
        bus.publish(stored(REFINEMENT, "Refinement", "second.md"));

        assertThat(triage.meetings("default", 50))
                .singleElement()
                .extracting(TriagedMeeting::state)
                .isEqualTo(TriagedMeeting.State.STORED);
        assertThat(jdbc.queryForMap("SELECT page_id, page_location FROM meeting"))
                .hasToString("{page_id=second.md, page_location=file:///second.md}");
    }

    @Test
    @DisplayName("Of two decisions on one proposal the first counts, and only an accepted one can finish")
    void aProposalIsDecidedOnce() {
        bus.publish(captured(REFINEMENT, "Refinement"));
        bus.publish(proposed(action(ActionType.CLOSE, "142", "close it", 0.93)));
        triage.finish("default", 1, null);
        assertThat(states()).containsExactly(ActionState.PENDING);

        assertThat(triage.decide("default", 1, true, Decider.human("Sam"), false))
                .isTrue();
        assertThat(triage.decide("default", 1, false, Decider.human("Priya"), false))
                .isFalse();
        assertThat(triage.decide("default", 99, true, Decider.human("Sam"), false))
                .isFalse();
        assertThat(states()).containsExactly(ActionState.ACCEPTED);
        assertThat(triage.meetings("default", 1))
                .extracting(TriagedMeeting::actions)
                .containsExactly(new TriagedMeeting.Counts(0, 0, 0, 0));

        triage.finish("team-b", 1, "somebody else's");
        triage.finish("default", 1, null);
        triage.finish("default", 1, "too late");
        assertThat(triage.actions("default", null, 10)).singleElement().satisfies(action -> {
            assertThat(action.state()).isEqualTo(ActionState.APPLIED);
            assertThat(action.error()).isNull();
            assertThat(action.decidedBy()).isEqualTo("Sam");
        });
    }

    @Test
    @DisplayName("A comment that failed by itself is not a proposal, so nobody can decide it")
    void aFailureIsNotDecided() {
        bus.publish(failed(action(ActionType.COMMENT, "138", "a passage", 0.95)));

        assertThat(triage.decide("default", 1, true, Decider.human("Sam"), false))
                .isFalse();
        assertThat(states()).containsExactly(ActionState.FAILED);
    }

    @Test
    @DisplayName("Whether one click decided several proposals is kept, for T23 to learn from")
    void aBulkDecisionIsMarked() {
        for (var id : List.of("1", "2", "3")) {
            bus.publish(proposed(action(ActionType.COMMENT, id, "a passage", 0.7)));
        }
        triage.decide("default", 1, true, Decider.human("Sam"), false);
        triage.decide("default", 2, true, Decider.human("Sam"), true);

        assertThat(jdbc.queryForList("SELECT decided_in_bulk FROM action ORDER BY id", Integer.class))
                .containsExactly(0, 1, null);
    }

    @Test
    @DisplayName("Each pipeline sees only its own, and a list can be narrowed and cut short")
    void eachPipelineSeesItsOwn() {
        bus.publish(captured(REFINEMENT, "Ours"));
        bus.publish(captured(STAND_UP, "Ours, later"));
        bus.publish(proposed(action(ActionType.COMMENT, "1", "ours", 0.7)));
        bus.publish(applied(action(ActionType.COMMENT, "2", "ours", 0.95)));
        var theirs = ContentCaptured.builder()
                .pipelineId("team-b")
                .chainId(ChainId.next())
                .content(content("Theirs"))
                .build();
        bus.publish(theirs);
        bus.publish(ActionProposed.builder()
                .pipelineId("team-b")
                .chainId(theirs.chainId())
                .action(action(ActionType.COMMENT, "1", "theirs", 0.7))
                .build());
        recorder.mentionUnmatched(theirs, unmatched(), 0.5);
        recorder.mentionUnmatched(theirs, unmatched("later"), 0.5);

        assertThat(triage.meetings("default", 1))
                .extracting(TriagedMeeting::title)
                .containsExactly("Ours, later");
        assertThat(triage.meetings("team-b", 50))
                .extracting(TriagedMeeting::title)
                .containsExactly("Theirs");
        assertThat(triage.actions("default", ActionState.PENDING, 10))
                .extracting(TriagedAction::workItemId)
                .containsExactly("1");
        assertThat(triage.actions("default", null, 1))
                .extracting(TriagedAction::workItemId)
                .containsExactly("2");
        assertThat(triage.actions("team-b", null, 10))
                .extracting(TriagedAction::excerpt)
                .containsExactly("theirs");
        assertThat(triage.unmatched("default", 50)).isEmpty();
        assertThat(triage.unmatched("team-b", 50))
                .extracting(UnmatchedMention::excerpt)
                .containsExactly("later", unmatched().excerpt());
        assertThat(triage.decide("team-b", 1, true, Decider.human("Sam"), false))
                .isFalse();

        triage.resolve("team-b", triage.unmatched("team-b", 50).getFirst().id(), null, Decider.human("Sam"));
        assertThat(triage.meetings("team-b", 50))
                .extracting(TriagedMeeting::unmatched)
                .containsExactly(1);
    }

    @Test
    @DisplayName("Who scored an unmatched mention is kept, for T23 to compare models")
    void whoScoredAnUnmatchedMentionIsKept() {
        recorder.mentionUnmatched(captured(REFINEMENT, "Refinement"), unmatched(), 0.5);

        assertThat(jdbc.queryForMap("SELECT provider, model FROM unmatched_mention"))
                .hasToString("{provider=anthropic, model=claude-sonnet-5}");
    }

    @Test
    @DisplayName("A list that cannot be written does not stop the meeting being acted on")
    void aMentionThatCannotBeListedIsNotAFailure() {
        var broken = mock(TriageStore.class);
        doThrow(new IllegalStateException("disk full")).when(broken).addUnmatched(any(), any(), any(), anyDouble());

        assertThatCode(() -> new TriageRecorder(broken, captured, mock(TrialStore.class), bus)
                        .mentionUnmatched(captured(REFINEMENT, "Refinement"), unmatched(), 0.5))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A proposal whose meeting could not be stored is still shown, without its title")
    void aProposalWithoutItsMeetingIsShown() {
        bus.publish(proposed(action(ActionType.COMMENT, "149", "a passage", 0.78)));
        recorder.mentionUnmatched(captured(REFINEMENT, "unused"), unmatched(), 0.5);

        assertThat(triage.actions("default", null, 10))
                .singleElement()
                .satisfies(action -> assertThat(action.meetingTitle()).isNull());
        assertThat(triage.unmatched("default", 50)).hasSize(1);
    }

    /** The two meetings of the example JSON, from capture to people's decisions. */
    private void tellTheStory() {
        bus.publish(captured(REFINEMENT, "Sprint 14 refinement"));
        bus.publish(stored(REFINEMENT, "Sprint 14 refinement", "Sprint 14 refinement.md"));
        recorder.mentionUnmatched(captured(REFINEMENT, "Sprint 14 refinement"), unmatched(), 0.5);
        bus.publish(proposed(
                action(ActionType.COMMENT, "149", "Priya: the polling one is still going red now and then.", 0.78)));
        bus.publish(proposed(action(ActionType.CLOSE, "142", "Tom: for the rubber duck, close 142.", 0.93)));
        bus.publish(proposed(action(ActionType.COMMENT, "151", "Tom: that export thing, maybe next sprint.", 0.61)));
        bus.publish(proposed(action(ActionType.COMMENT, "133", "Priya: the login timeout came up again.", 0.72)));
        bus.publish(proposed(action(ActionType.COMMENT, "128", "Tom: search is still slow on big folders.", 0.84)));
        bus.publish(applied(action(ActionType.COMMENT, "142", "Priya: 142 is merged and verified.", 0.97)));
        bus.publish(failed(action(ActionType.COMMENT, "138", "Tom: 138 needs a second look.", 0.94)));
        bus.publish(captured(STAND_UP, "Stand-up"));
        later.decide("default", 3, false, Decider.human("Sam"), false);
        later.decide("default", 4, true, Decider.human("Sam"), false);
        later.finish("default", 4, null);
        later.decide("default", 5, true, Decider.human("Sam"), false);
        later.finish("default", 5, "GitHub answered 502");
    }

    private void assertSentAs(String example, Object reply) throws IOException {
        try (var file = new ClassPathResource("api/" + example).getInputStream()) {
            assertThat(json.readTree(json.writeValueAsString(reply)))
                    .as(example)
                    .isEqualTo(json.readTree(file.readAllBytes()));
        }
    }

    private List<ActionState> states() {
        return triage.actions("default", null, 10).stream()
                .map(TriagedAction::state)
                .toList();
    }

    private static Clock at(String instant) {
        return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
    }

    private static CapturedContent content(String title) {
        return content(title, null);
    }

    private static CapturedContent content(String title, String sourceId) {
        return CapturedContent.builder()
                .sourceId(sourceId)
                .title(title)
                .contentType(title.equals("Stand-up") ? "Unknown" : "Sprint Refinement")
                .sourceUri("https://drive.example/" + (title.equals("Stand-up") ? "stand-up" : "refinement"))
                .transcript("Tom: hello.")
                .build();
    }

    private static ContentCaptured captured(UUID chain, String title) {
        return ContentCaptured.builder()
                .pipelineId("default")
                .chainId(chain)
                .content(content(title))
                .build();
    }

    private static KnowledgeStored stored(UUID chain, String title, String page) {
        return KnowledgeStored.builder()
                .pipelineId("default")
                .chainId(chain)
                .knowledge(Knowledge.builder()
                        .page(PageReference.builder()
                                .id(page)
                                .location("file:///" + page)
                                .build())
                        .content(content(title))
                        .summary(Summary.builder()
                                .text("Hello.")
                                .producedBy(scorer())
                                .promptVersion(1)
                                .build())
                        .build())
                .build();
    }

    private static PipelineEvent proposed(Action action) {
        return ActionProposed.builder()
                .pipelineId("default")
                .chainId(REFINEMENT)
                .action(action)
                .build();
    }

    private static PipelineEvent applied(Action action) {
        return ActionApplied.builder()
                .pipelineId("default")
                .chainId(REFINEMENT)
                .action(action)
                .build();
    }

    private static PipelineEvent failed(Action action) {
        return ActionFailed.builder()
                .pipelineId("default")
                .chainId(REFINEMENT)
                .action(action)
                .error("GitHub answered 502")
                .build();
    }

    private static Action action(ActionType type, String ticket, String excerpt, double confidence) {
        return Action.builder()
                .type(type)
                .workItemId(ticket)
                .excerpt(excerpt)
                .confidence(confidence)
                .threshold(0.9)
                .decidedBy(scorer())
                .build();
    }

    private static Mention unmatched() {
        return unmatched("Tom: and the token thing, whatever its number is.");
    }

    private static Mention unmatched(String excerpt) {
        return Mention.builder()
                .excerpt(excerpt)
                .confidence(0.64)
                .scoredBy(scorer())
                .build();
    }

    private static Provenance scorer() {
        return Provenance.builder()
                .provider("anthropic")
                .model("claude-sonnet-5")
                .build();
    }
}
