package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.cka.core.AuditEntry;
import com.cka.core.ChainId;
import com.cka.core.Decider;
import com.cka.core.Thresholds;
import com.cka.pipeline.CalibrationSuggestion.Kind;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.decision.SqlThresholds.Line;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.Verdicts;
import com.cka.provider.triage.Verdicts.Comments;
import com.cka.provider.triage.Verdicts.Mentions;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionOperations;

/** The arithmetic is {@link CalibrationTest}'s. This is what it is fed, and what a person can then do. */
@SpringBootTest(properties = {"cka.provider.eventbus=none", "CKA_CALIBRATION_MINIMUM_DECISIONS=20"})
@DisplayName("CKA suggests where a line should sit, and only a person moves it (T23)")
class CalibrationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private static final Instant YESTERDAY = NOW.minus(Duration.ofDays(1));
    private static final Thresholds SHIPPED =
            Thresholds.builder().mention(0.9).mentionFloor(0.5).close(0.9).build();

    @Autowired
    private JdbcOperations jdbc;

    @Autowired
    private AuditStore entries;

    @Autowired
    private SqlThresholds thresholds;

    @Autowired
    private Verdicts verdicts;

    @Autowired
    private TriageStore triage;

    @Autowired
    private TransactionOperations transaction;

    /** The application's own, with the real clock and the setting above. The tests below use another. */
    @Autowired
    private CalibrationService configured;

    private CalibrationService calibration;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-calibration-service-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void theShippedLinesAndNoDecisions() {
        List.of("action", "unmatched_mention", "audit_entry").forEach(table -> jdbc.update("DELETE FROM " + table));
        jdbc.update("DELETE FROM action_threshold WHERE pipeline_id <> 'default'");
        jdbc.update("UPDATE action_threshold SET mention = 0.9, mention_floor = 0.5, close = 0.9,"
                + " mention_moved_at = NULL, mention_floor_moved_at = NULL");
        calibration = service(entries, NOW);
    }

    @Test
    @DisplayName("Accepting everything from 70% up suggests 70%, with the count, the window and how weak that is")
    void acceptsSuggestALowerLine() {
        accepted(36, 0.72);

        assertThat(calibration.suggestions()).singleElement().satisfies(suggestion -> {
            assertThat(suggestion)
                    .extracting(
                            CalibrationSuggestion::kind,
                            CalibrationSuggestion::from,
                            CalibrationSuggestion::to,
                            CalibrationSuggestion::supporting,
                            CalibrationSuggestion::decisions,
                            CalibrationSuggestion::windowDays)
                    .containsExactly(Kind.LOWER_THRESHOLD, 0.9, 0.7, 36, 36, 30L);
            assertThat(suggestion.caution()).contains("luck", "each new decision", "Nobody reviews automatic comments");
        });
    }

    @Test
    @DisplayName("An accepted comment that failed still says the ticket was meant, once retried or dismissed (T17)")
    void aFailedCommentIsStillAnAcceptedOne() {
        comments(36, 0.72, 0.9, "FAILED", false, YESTERDAY, "claude-sonnet-5");
        jdbc.queryForList("SELECT id FROM action", Long.class)
                .forEach(id -> assertThat(id % 2 == 0 ? triage.retry("default", id) : triage.dismiss("default", id))
                        .isTrue());

        assertThat(calibration.suggestions())
                .extracting(CalibrationSuggestion::kind, CalibrationSuggestion::supporting)
                .containsExactly(tuple(Kind.LOWER_THRESHOLD, 36));
    }

    @Test
    @DisplayName(
            "What an assistant decided neither supports a suggestion nor stops one that people's decisions support")
    void assistantsAreLeftOut() {
        accepted(35, 0.72);
        assistantDecides(0.72, true);
        assertThat(kinds()).isEmpty();

        accepted(1, 0.72);
        assistantDecides(0.8, false);
        assertThat(kinds()).containsExactly(Kind.LOWER_THRESHOLD);

        mentions(10, "LINKED");
        jdbc.update("UPDATE unmatched_mention SET state = 'OPEN'");
        jdbc.queryForList("SELECT id FROM unmatched_mention", Long.class)
                .forEach(id -> triage.resolve("default", id, "142", Decider.assistantFor("Sam")));
        assertThat(kinds()).containsExactly(Kind.LOWER_THRESHOLD);
    }

    private void assistantDecides(double score, boolean accept) {
        comments(1, score, 0.9, "PENDING", false, null, "claude-sonnet-5");
        var newest = jdbc.queryForObject("SELECT max(id) FROM action", Long.class);
        assertThat(triage.decide("default", newest, accept, Decider.assistantFor("Sam"), false))
                .isTrue();
    }

    @Test
    @DisplayName("One decision short of the minimum suggests nothing")
    void tooFewDecisions() {
        accepted(35, 0.72);

        assertThat(calibration.suggestions()).isEmpty();
    }

    @Test
    @DisplayName("CKA_CALIBRATION_MINIMUM_DECISIONS is how many decisions must agree")
    void theMinimumIsASetting() {
        comments(19, 0.72, 0.9, "APPLIED", false, Instant.now(), "claude-sonnet-5");
        assertThat(configured.suggestions()).isEmpty();

        comments(1, 0.72, 0.9, "APPLIED", false, Instant.now(), "claude-sonnet-5");
        assertThat(configured.suggestions())
                .extracting(CalibrationSuggestion::supporting)
                .containsExactly(20);
    }

    @Test
    @DisplayName("Rejecting everything up to 60% suggests a higher floor, and says nobody will see what is below it")
    void rejectsSuggestAHigherFloor() {
        comments(36, 0.57, 0.9, "REJECTED", false, YESTERDAY, "claude-sonnet-5");

        assertThat(calibration.suggestions()).singleElement().satisfies(suggestion -> {
            assertThat(suggestion)
                    .extracting(CalibrationSuggestion::kind, CalibrationSuggestion::from, CalibrationSuggestion::to)
                    .containsExactly(Kind.RAISE_FLOOR, 0.5, 0.6);
            assertThat(suggestion.caution())
                    .contains("luck", "Nobody will see mentions below the new floor", "request to close");
        });
    }

    @Test
    @DisplayName("The floor is not raised over mentions that people linked to real tickets")
    void aLinkedMentionKeepsTheFloorDown() {
        comments(36, 0.64, 0.9, "REJECTED", false, YESTERDAY, "claude-sonnet-5");
        mentions(5, "DISMISSED");
        assertThat(kinds()).containsExactly(Kind.RAISE_FLOOR);

        mentions(1, "LINKED");

        assertThat(calibration.suggestions()).isEmpty();
    }

    @Test
    @DisplayName("Mentions that people linked to real tickets suggest another model")
    void linksSuggestAnotherModel() {
        mentions(10, "LINKED");
        mentions(1, "DISMISSED");
        mentions(5, "OPEN");

        assertThat(calibration.suggestions()).singleElement().satisfies(suggestion -> {
            assertThat(suggestion)
                    .extracting(
                            CalibrationSuggestion::kind,
                            CalibrationSuggestion::from,
                            CalibrationSuggestion::to,
                            CalibrationSuggestion::supporting,
                            CalibrationSuggestion::decisions)
                    .containsExactly(Kind.CHANGE_MODEL, null, null, 10, 11);
            assertThat(suggestion.caution()).contains("luck", "not that another model would find them");
        });
    }

    @Test
    @DisplayName("Whether an accepted comment could then be posted does not change what the person said")
    void aFailedCommentWasStillAccepted() {
        comments(12, 0.72, 0.9, "APPLIED", false, YESTERDAY, "claude-sonnet-5");
        comments(12, 0.72, 0.9, "FAILED", false, YESTERDAY, "claude-sonnet-5");
        comments(12, 0.72, 0.9, "ACCEPTED", false, YESTERDAY, "claude-sonnet-5");

        assertThat(kinds()).containsExactly(Kind.LOWER_THRESHOLD);
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("What is not a comparable decision does not make up the number")
    @ValueSource(
            strings = {
                "held back by the limit on a meeting",
                "made by linking a mention",
                "one click on several",
                "a close",
                "not decided yet",
                "older than the window",
                "another model's",
                "another pipeline's"
            })
    void whatDoesNotCount(String kind) {
        accepted(35, 0.72);
        switch (kind) {
            case "held back by the limit on a meeting" ->
                comments(1, 0.89, 0.85, "APPLIED", false, YESTERDAY, "claude-sonnet-5");
            // It stores its mention's score and the floor.
            case "made by linking a mention" -> comments(1, 0.72, 0.5, "APPLIED", false, YESTERDAY, "claude-sonnet-5");
            case "one click on several" -> comments(1, 0.72, 0.9, "APPLIED", true, YESTERDAY, "claude-sonnet-5");
            case "older than the window" ->
                comments(1, 0.72, 0.9, "APPLIED", false, NOW.minus(Duration.ofDays(31)), "claude-sonnet-5");
            default -> {
                accepted(1, 0.72);
                var newest = "id = (SELECT max(id) FROM action)";
                switch (kind) {
                    case "a close" -> jdbc.update("UPDATE action SET type = 'CLOSE' WHERE " + newest);
                    case "not decided yet" ->
                        jdbc.update("UPDATE action SET state = 'PENDING', decided_by = NULL, decided_at = NULL WHERE "
                                + newest);
                    // The others are the model in use, so this one must not be the latest meeting.
                    case "another model's" ->
                        jdbc.update("UPDATE action SET model = 'jev-1', chain_id = '0' WHERE " + newest);
                    case "another pipeline's" ->
                        jdbc.update("UPDATE action SET pipeline_id = 'team-b' WHERE " + newest);
                    default -> throw new IllegalArgumentException(kind);
                }
            }
        }

        assertThat(calibration.suggestions()).isEmpty();
        accepted(1, 0.72);
        assertThat(kinds()).as("with one more that counts").containsExactly(Kind.LOWER_THRESHOLD);
    }

    @Test
    @DisplayName("A held-back or linked comment that was rejected does not block a suggestion either")
    void whatIsNotEvidenceDoesNotObject() {
        accepted(36, 0.72);
        comments(1, 0.95, 0.9, "REJECTED", false, YESTERDAY, "claude-sonnet-5");
        comments(1, 0.80, 0.5, "REJECTED", false, YESTERDAY, "claude-sonnet-5");

        assertThat(kinds()).containsExactly(Kind.LOWER_THRESHOLD);
    }

    @Test
    @DisplayName("A new model starts the count again, from the first meeting it finds something in")
    void aNewModelStartsAgain() {
        accepted(36, 0.72);
        accepted(1, 0.72);
        jdbc.update("UPDATE action SET model = 'jev-1' WHERE id = (SELECT max(id) FROM action)");

        assertThat(calibration.suggestions()).isEmpty();
    }

    @Test
    @DisplayName("Linking an old mention does not make its old model the one in use")
    void linkingDoesNotChangeTheModelInUse() {
        var old = ChainId.next();
        accepted(36, 0.72);
        comments(1, 0.72, 0.5, "APPLIED", false, YESTERDAY, "an-older-model");
        jdbc.update(
                "UPDATE action SET chain_id = ?, created_at = ? WHERE id = (SELECT max(id) FROM action)",
                old.toString(),
                NOW.toEpochMilli());

        assertThat(kinds()).containsExactly(Kind.LOWER_THRESHOLD);
    }

    @Test
    @DisplayName("However strong the evidence, nothing moves until a person asks: not the 36th accept, not a look")
    void nothingMovesByItself() {
        accepted(35, 0.72);
        comments(1, 0.72, 0.9, "PENDING", false, null, "claude-sonnet-5");
        var before = jdbc.queryForMap("SELECT * FROM action_threshold");
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        new TriageService(
                        "default",
                        new TriageStore(jdbc, clock),
                        new AuditTrail(entries, null, clock),
                        _ -> new ProviderSet(null, null, null, mock(WorkItemProvider.class)),
                        _ -> true,
                        new CommentPolicy(true),
                        transaction)
                .accept(List.of(jdbc.queryForObject("SELECT max(id) FROM action", Long.class)), "Sam");

        for (var look = 0; look < 3; look++) {
            assertThat(kinds()).containsExactly(Kind.LOWER_THRESHOLD);
        }

        assertThat(jdbc.queryForMap("SELECT * FROM action_threshold")).isEqualTo(before);
        assertThat(changes()).isEmpty();
    }

    @Test
    @DisplayName("A preview counts what scored from the lower value up to the higher, by what became of it")
    void previewsAMove() {
        comments(1, 0.7, 0.9, "APPLIED", false, YESTERDAY, "claude-sonnet-5");
        comments(2, 0.8, 0.9, "FAILED", false, YESTERDAY, "claude-sonnet-5");
        comments(4, 0.8, 0.9, "REJECTED", false, YESTERDAY, "claude-sonnet-5");
        comments(8, 0.8, 0.9, "PENDING", false, null, "claude-sonnet-5");
        comments(15, 0.8, 0.7, "APPLIED", false, null, "claude-sonnet-5");
        comments(1, 0.8, 0.7, "FAILED", false, null, "claude-sonnet-5");
        mentions(1, "LINKED");
        mentions(2, "DISMISSED");
        mentions(4, "OPEN");
        jdbc.update("UPDATE unmatched_mention SET confidence = 0.8");
        jdbc.update("UPDATE action SET decided_by_assistant = 1 WHERE state = 'REJECTED'");
        jdbc.update("UPDATE unmatched_mention SET decided_by_assistant = 1 WHERE state = 'DISMISSED'");
        // None of these is between the two, or in the last 30 days, or a comment, or this pipeline's.
        comments(1, 0.69, 0.9, "APPLIED", false, YESTERDAY, "claude-sonnet-5");
        comments(1, 0.9, 0.9, "APPLIED", false, null, "claude-sonnet-5");
        scoredYesterday();
        comments(1, 0.8, 0.9, "APPLIED", false, YESTERDAY, "claude-sonnet-5"); // Scored in 1970.
        mentions(1, "OPEN");
        jdbc.update("UPDATE unmatched_mention SET confidence = 0.8");
        for (var not : List.of("type = 'CLOSE'", "pipeline_id = 'team-b'")) {
            comments(1, 0.8, 0.9, "APPLIED", false, YESTERDAY, "claude-sonnet-5");
            jdbc.update("UPDATE action SET created_at = " + YESTERDAY.toEpochMilli() + ", " + not
                    + " WHERE id = (SELECT max(id) FROM action)");
        }
        var before = jdbc.queryForMap("SELECT * FROM action_threshold");

        var down = calibration.preview(Line.MENTION, 0.7);

        assertThat(down).isEqualTo(new MovePreview(0.9, 0.7, 30, new Comments(3, 4, 8, 16), new Mentions(1, 2, 4)));
        assertThat(jdbc.queryForMap("SELECT * FROM action_threshold")).isEqualTo(before);
        assertThat(changes()).isEmpty();
        jdbc.update("UPDATE action_threshold SET mention = 0.7");
        assertThat(calibration.preview(Line.MENTION, 0.9))
                .isEqualTo(new MovePreview(0.7, 0.9, 30, down.comments(), down.mentions()));
        jdbc.update("UPDATE action_threshold SET mention = 0.95");
        assertThat(calibration.preview(Line.MENTION_FLOOR, 0.7).comments())
                .as("from the floor at 0.5, only the one at 0.69")
                .isEqualTo(new Comments(1, 0, 0, 0));
    }

    @Test
    @DisplayName("A comment made by linking is counted as its mention, and any other as itself")
    void aLinkIsCountedOnce() {
        mentions(1, "LINKED");
        comments(1, 0.64, 0.5, "APPLIED", false, YESTERDAY, "claude-sonnet-5");
        comments(1, 0.64, 0.9, "REJECTED", false, YESTERDAY, "claude-sonnet-5");
        jdbc.update("UPDATE unmatched_mention SET chain_id = 'one', work_item_id = '149'");
        jdbc.update("UPDATE action SET chain_id = 'one' WHERE threshold = 0.5");
        jdbc.update("UPDATE action SET chain_id = 'one', work_item_id = '150' WHERE threshold = 0.9");
        // Linked to a ticket that already had a comment from that meeting, so no second one was made.
        mentions(1, "LINKED");
        comments(1, 0.64, 0.9, "APPLIED", false, YESTERDAY, "claude-sonnet-5");
        jdbc.update("UPDATE unmatched_mention SET chain_id = 'two', work_item_id = '149' WHERE chain_id <> 'one'");
        jdbc.update("UPDATE action SET chain_id = 'two' WHERE chain_id <> 'one'");
        scoredYesterday();

        var preview = calibration.preview(Line.MENTION_FLOOR, 0.7);

        assertThat(preview.comments()).isEqualTo(new Comments(1, 1, 0, 0));
        assertThat(preview.mentions()).isEqualTo(new Mentions(2, 0, 0));
    }

    private void scoredYesterday() {
        jdbc.update("UPDATE action SET created_at = ?", YESTERDAY.toEpochMilli());
        jdbc.update("UPDATE unmatched_mention SET found_at = ?", YESTERDAY.toEpochMilli());
    }

    @Test
    @DisplayName("Moving a line changes that line alone, and is recorded with who, from what and to what")
    void aPersonMovesALine() {
        accepted(36, 0.72);

        assertThat(calibration.move(Line.MENTION, 0.9, 0.7, "Sam"))
                .isEqualTo(Thresholds.builder()
                        .mention(0.7)
                        .mentionFloor(0.5)
                        .close(0.9)
                        .build());
        calibration.move(Line.MENTION_FLOOR, 0.5, 0.45, "Priya");

        assertThat(thresholds.current("default"))
                .isEqualTo(Thresholds.builder()
                        .mention(0.7)
                        .mentionFloor(0.45)
                        .close(0.9)
                        .build());
        assertThat(changes())
                .extracting(change -> change.get("decider_name"), change -> change.get("detail"))
                .containsExactly(
                        tuple(
                                "Sam",
                                "Moved the line for automatic comments from 0.9 to 0.7. CKA suggested it, from 36"
                                        + " decisions in 30 days"),
                        tuple("Priya", "Moved the mention floor from 0.5 to 0.45. CKA had not suggested it"));
        // It belongs to no meeting, and says nothing about whether closes can be trusted.
        assertThat(changes()).extracting(change -> change.get("action_type")).containsOnlyNulls();
        assertThat(changes()).extracting(change -> change.get("chain_id")).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("A move to another value than the one suggested is not recorded as suggested")
    void onlyTheSuggestedValueIsCalledSuggested() {
        accepted(36, 0.72);

        calibration.move(Line.MENTION, 0.9, 0.75, "Sam");

        assertThat(changes())
                .singleElement()
                .satisfies(change -> assertThat((String) change.get("detail")).endsWith("CKA had not suggested it"));
    }

    @Test
    @DisplayName("Decisions made before a line moved do not argue for moving it again")
    void theEvidenceStartsAgain() {
        accepted(36, 0.62);
        assertThat(calibration.suggestions())
                .extracting(CalibrationSuggestion::to)
                .containsExactly(0.6);

        calibration.move(Line.MENTION, 0.9, 0.85, "Sam");

        assertThat(calibration.suggestions()).isEmpty();
        // Those made since do.
        comments(36, 0.62, 0.85, "APPLIED", false, NOW.plusSeconds(1), "claude-sonnet-5");
        assertThat(service(entries, NOW.plusSeconds(2)).suggestions())
                .extracting(CalibrationSuggestion::from, CalibrationSuggestion::to)
                .containsExactly(tuple(0.85, 0.6));
    }

    @Test
    @DisplayName("Moving the floor leaves the evidence about the other line alone, and starts its own again")
    void eachLineHasItsOwnDate() {
        accepted(36, 0.72);
        mentions(10, "LINKED");

        calibration.move(Line.MENTION_FLOOR, 0.5, 0.55, "Sam");

        assertThat(kinds()).containsExactly(Kind.LOWER_THRESHOLD);
    }

    @ParameterizedTest
    @DisplayName("A value out of range, crossed over, onto the other line, or no change at all moves nothing")
    @CsvSource({
        "MENTION, 0.9, 1.01, INVALID",
        "MENTION, 0.9, -0.1, INVALID",
        "MENTION, 0.9, NaN, INVALID",
        "MENTION, 0.9, 0.9, INVALID",
        "MENTION, 0.9, 0.5, CONFLICT",
        "MENTION, 0.9, 0.4, CONFLICT",
        "MENTION_FLOOR, 0.5, 0.9, CONFLICT",
        "MENTION_FLOOR, 0.5, 0.95, CONFLICT",
        "MENTION_FLOOR, 0.5, -0.1, INVALID",
        "MENTION, 0.8, 0.7, CONFLICT",
        "MENTION_FLOOR, 0.4, 0.6, CONFLICT"
    })
    void aBadMoveIsRefused(Line line, double from, double to, Refused.Why why) {
        var refused = catchThrowableOfType(Refused.class, () -> calibration.move(line, from, to, "Sam"));

        assertThat(refused.why()).isEqualTo(why);
        assertNothingMoved();
    }

    @Test
    @DisplayName("A refusal says where the lines are")
    void aRefusalSaysWhereTheLinesAre() {
        assertThatThrownBy(() -> calibration.move(Line.MENTION, 0.8, 0.7, "Sam"))
                .hasMessage("The line is at 0.9 now, not 0.8. Look again before you move it");
        assertThatThrownBy(() -> calibration.move(Line.MENTION_FLOOR, 0.4, 0.6, "Sam"))
                .hasMessage("The line is at 0.5 now, not 0.4. Look again before you move it");
        assertThatThrownBy(() -> calibration.move(Line.MENTION, 0.9, 0.5, "Sam"))
                .hasMessage("The floor must stay below the line for automatic comments. They are at 0.5 and 0.9");
    }

    @Test
    @DisplayName("Clicks at once move the line once, and the rest are told it has moved")
    void clicksAtOnceMoveOnce() throws Exception {
        var answers = new ArrayList<Future<Thresholds>>();
        try (var clicks = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var click = 0; click < 10; click++) {
                answers.add(clicks.submit(() -> calibration.move(Line.MENTION, 0.9, 0.7, "Sam")));
            }
        }

        assertThat(answers)
                .filteredOn(answer -> answer.state() == Future.State.SUCCESS)
                .hasSize(1);
        assertThat(answers)
                .filteredOn(answer -> answer.state() == Future.State.FAILED)
                .allSatisfy(answer ->
                        assertThat(answer.exceptionNow()).hasMessageStartingWith("The line is at 0.7 now, not 0.9"));
        assertThat(changes()).hasSize(1);
    }

    @ParameterizedTest
    @DisplayName("A move nobody can be named for, or that cannot be recorded, is not made")
    @EnumSource(Line.class)
    void anUnrecordedMoveIsNotMade(Line line) {
        var failing = mock(AuditStore.class);
        doThrow(new IllegalStateException("disk full")).when(failing).record(any(AuditEntry.class));
        var from = line == Line.MENTION ? 0.9 : 0.5;

        assertThatThrownBy(() -> service(failing, NOW).move(line, from, 0.7, "Sam"))
                .hasMessage("disk full");
        assertThatThrownBy(() -> calibration.move(line, from, 0.7, null)).hasMessageContaining("needs a name");
        assertThatThrownBy(() -> service(null, NOW).move(line, from, 0.7, "Sam"))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("CKA_PROVIDER_AUDIT");

        assertNothingMoved();
    }

    @Test
    @DisplayName("Another pipeline's lines stay where they are")
    void anotherPipelineIsLeftAlone() {
        jdbc.update("INSERT INTO action_threshold (pipeline_id, mention, mention_floor, close)"
                + " VALUES ('team-b', 0.9, 0.5, 0.9)");

        calibration.move(Line.MENTION, 0.9, 0.7, "Sam");
        calibration.move(Line.MENTION_FLOOR, 0.5, 0.6, "Sam");

        assertThat(thresholds.current("team-b")).isEqualTo(SHIPPED);
        assertThat(thresholds.lastMoved("team-b").mention()).isEqualTo(Instant.EPOCH);
    }

    @Test
    @DisplayName("What was already proposed keeps the line it was compared with, and still waits")
    void nothingAlreadyProposedChanges() {
        comments(1, 0.85, 0.9, "PENDING", false, null, "claude-sonnet-5");
        var before = jdbc.queryForMap("SELECT * FROM action");

        calibration.move(Line.MENTION, 0.9, 0.7, "Sam");

        assertThat(jdbc.queryForMap("SELECT * FROM action")).isEqualTo(before);
    }

    private void assertNothingMoved() {
        assertThat(thresholds.current("default")).isEqualTo(SHIPPED);
        assertThat(thresholds.lastMoved("default"))
                .isEqualTo(new SqlThresholds.LastMoved(Instant.EPOCH, Instant.EPOCH));
        assertThat(changes()).isEmpty();
    }

    private List<Map<String, Object>> changes() {
        return jdbc.queryForList("SELECT * FROM audit_entry WHERE step = 'THRESHOLD_CHANGED' ORDER BY id");
    }

    private List<Kind> kinds() {
        return calibration.suggestions().stream()
                .map(CalibrationSuggestion::kind)
                .toList();
    }

    private CalibrationService service(AuditStore audit, Instant now) {
        var clock = Clock.fixed(now, ZoneOffset.UTC);
        return new CalibrationService(
                "default",
                new Calibration(Calibration.DEFAULT_MINIMUM_DECISIONS, Calibration.DEFAULT_WINDOW),
                thresholds,
                verdicts,
                audit == null ? null : new AuditTrail(audit, null, clock),
                clock,
                transaction);
    }

    private void accepted(int count, double score) {
        comments(count, score, 0.9, "APPLIED", false, YESTERDAY, "claude-sonnet-5");
    }

    private void comments(
            int count, double score, double threshold, String state, boolean inBulk, Instant decidedAt, String model) {
        for (var i = 0; i < count; i++) {
            jdbc.update(
                    """
                    INSERT INTO action (pipeline_id, chain_id, type, work_item_id, excerpt, confidence, threshold,
                        provider, model, created_at, state, decided_by, decided_at, decided_in_bulk)
                    VALUES ('default', ?, 'COMMENT', '149', 'x', ?, ?, 'anthropic', ?, 1, ?, ?, ?, ?)""",
                    chain(),
                    score,
                    threshold,
                    model,
                    state,
                    decidedAt == null ? null : "Sam",
                    decidedAt == null ? null : decidedAt.toEpochMilli(),
                    inBulk);
        }
    }

    private void mentions(int count, String state) {
        for (var i = 0; i < count; i++) {
            jdbc.update(
                    """
                    INSERT INTO unmatched_mention (pipeline_id, chain_id, excerpt, confidence, threshold, provider,
                        model, found_at, state, decided_by, decided_at)
                    VALUES ('default', ?, 'x', 0.64, 0.5, 'anthropic', 'claude-sonnet-5', 1, ?, ?, ?)""",
                    chain(),
                    state,
                    state.equals("OPEN") ? null : "Sam",
                    state.equals("OPEN") ? null : YESTERDAY.toEpochMilli());
        }
    }

    private static String chain() {
        UUID chain = ChainId.next();
        return chain.toString();
    }
}
