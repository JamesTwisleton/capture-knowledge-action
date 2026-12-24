package com.cka.pipeline;

import static com.cka.pipeline.CalibrationSuggestion.Kind.CHANGE_MODEL;
import static com.cka.pipeline.CalibrationSuggestion.Kind.LOWER_THRESHOLD;
import static com.cka.pipeline.CalibrationSuggestion.Kind.RAISE_FLOOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.core.Provenance;
import com.cka.pipeline.CalibrationEvidence.Decision;
import com.cka.pipeline.CalibrationEvidence.Line;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Calibration: what people's decisions argue for")
class CalibrationTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final Instant YESTERDAY = NOW.minus(Duration.ofDays(1));
    private static final Provenance MODEL = new Provenance("llm", "model-a");

    private final Calibration calibration =
            new Calibration(Calibration.DEFAULT_MINIMUM_DECISIONS, Calibration.DEFAULT_WINDOW);

    // ---- Lowering the automatic line ----

    @Test
    @DisplayName("36 accepted and none rejected suggests the line they reach down to, with its evidence")
    void lowersTheLine() {
        assertThat(suggest(accepted(36, 0.70)))
                .containsExactly(CalibrationSuggestion.builder()
                        .kind(LOWER_THRESHOLD)
                        .from(0.90)
                        .to(0.70)
                        .supporting(36)
                        .decisions(36)
                        .window(Duration.ofDays(30))
                        .build());
    }

    @Test
    @DisplayName("35 accepted suggests nothing")
    void oneShortOfTheMinimum() {
        assertThat(suggest(accepted(35, 0.70))).isEmpty();
    }

    @Test
    @DisplayName("36 is the first perfect run less than 2.5% likely when CKA is right 90% of the time")
    void whyThirtySix() {
        assertThat(Math.pow(0.9, Calibration.DEFAULT_MINIMUM_DECISIONS)).isLessThan(0.025);
        assertThat(Math.pow(0.9, Calibration.DEFAULT_MINIMUM_DECISIONS - 1)).isGreaterThan(0.025);
    }

    @Test
    @DisplayName("A rejection exactly at the new line blocks it, and the next line up is suggested instead")
    void rejectionAtTheLine() {
        var decisions = both(accepted(36, 0.75), accepted(10, 0.70));

        assertThat(moves(suggest(decisions))).containsExactly("LOWER_THRESHOLD to 0.7");
        assertThat(moves(suggest(both(decisions, rejected(1, 0.70))))).containsExactly("LOWER_THRESHOLD to 0.75");
    }

    @Test
    @DisplayName("A rejection just below the new line does not block it")
    void rejectionBelowTheLine() {
        assertThat(moves(suggest(both(accepted(36, 0.70), rejected(1, Math.nextDown(0.70))))))
                .containsExactly("LOWER_THRESHOLD to 0.7");
    }

    @Test
    @DisplayName("Ten decisions must fall in the 5 points above the new line, and nine are not enough")
    void bottomOfTheRange() {
        assertThat(moves(suggest(both(accepted(26, 0.85), accepted(10, 0.70)))))
                .containsExactly("LOWER_THRESHOLD to 0.7");
        assertThat(suggest(both(accepted(27, 0.85), accepted(9, 0.70)))).isEmpty();
    }

    @Test
    @DisplayName("The 5 points above the new line include the line and stop before the next one")
    void edgesOfTheBottomOfTheRange() {
        assertThat(moves(suggest(both(accepted(26, 0.85), accepted(10, Math.nextDown(0.75))))))
                .containsExactly("LOWER_THRESHOLD to 0.7");
        assertThat(moves(suggest(both(accepted(26, 0.85), accepted(10, 0.75)))))
                .containsExactly("LOWER_THRESHOLD to 0.75");
    }

    @Test
    @DisplayName("35 accepted at 88% and one at 70% do not argue for 70%")
    void oneLowScoreCarriesNothing() {
        assertThat(suggest(both(accepted(35, 0.88), accepted(1, 0.70)))).isEmpty();
    }

    @Test
    @DisplayName("At or above the line, an accepted proposal does not count and a rejected one blocks")
    void alreadyAboveTheLine() {
        var short1 = accepted(35, 0.85);

        assertThat(suggest(both(short1, accepted(1, 0.90)))).isEmpty();
        assertThat(moves(suggest(both(short1, accepted(1, Math.nextDown(0.90))))))
                .containsExactly("LOWER_THRESHOLD to 0.85");
        assertThat(suggest(both(accepted(36, 0.85), rejected(1, 0.95)))).isEmpty();
    }

    @Test
    @DisplayName("The automatic line is never suggested down to the floor, which would leave nothing to review")
    void neverDownToTheFloor() {
        assertThat(moves(suggest(accepted(36, 0.55)))).containsExactly("LOWER_THRESHOLD to 0.55");
        assertThat(suggest(accepted(36, 0.50))).isEmpty();
    }

    // ---- Raising the floor ----

    @Test
    @DisplayName("36 rejected and none accepted suggests raising the floor past them, not moving the 90% line")
    void raisesTheFloor() {
        assertThat(suggest(rejected(36, 0.55)))
                .containsExactly(CalibrationSuggestion.builder()
                        .kind(RAISE_FLOOR)
                        .from(0.50)
                        .to(0.60)
                        .supporting(36)
                        .decisions(36)
                        .window(Duration.ofDays(30))
                        .build());
        assertThat(suggest(rejected(35, 0.55))).isEmpty();
    }

    @Test
    @DisplayName("An acceptance just below the new floor blocks it, and one exactly at it does not")
    void acceptanceBesideTheFloor() {
        var decisions = rejected(36, 0.55);

        assertThat(moves(suggest(both(decisions, accepted(1, 0.60))))).containsExactly("RAISE_FLOOR to 0.6");
        assertThat(suggest(both(decisions, accepted(1, Math.nextDown(0.60))))).isEmpty();
    }

    @Test
    @DisplayName("Ten rejections must fall in the 5 points below the new floor, and nine are not enough")
    void topOfTheRange() {
        assertThat(moves(suggest(both(rejected(26, 0.50), rejected(10, 0.60))))).containsExactly("RAISE_FLOOR to 0.65");
        assertThat(suggest(both(rejected(27, 0.50), rejected(9, 0.60)))).isEmpty();
        assertThat(suggest(both(rejected(26, 0.50), rejected(10, Math.nextDown(0.60)))))
                .extracting(CalibrationSuggestion::to)
                .containsExactly(0.60);
    }

    @Test
    @DisplayName("The highest floor that qualifies is the one suggested")
    void highestFloor() {
        assertThat(moves(suggest(both(rejected(36, 0.55), rejected(10, 0.60))))).containsExactly("RAISE_FLOOR to 0.65");
    }

    @Test
    @DisplayName("Below the floor, a rejected proposal does not count and an accepted one blocks")
    void alreadyBelowTheFloor() {
        var below = Math.nextDown(0.50);

        assertThat(suggest(both(rejected(35, 0.50), rejected(1, below)))).isEmpty();
        assertThat(moves(suggest(rejected(36, 0.50)))).containsExactly("RAISE_FLOOR to 0.55");
        assertThat(suggest(both(rejected(36, 0.50), accepted(1, below)))).isEmpty();
    }

    @Test
    @DisplayName("The floor is never suggested up to the automatic line")
    void neverUpToTheLine() {
        assertThat(moves(suggest(rejected(36, 0.80)))).containsExactly("RAISE_FLOOR to 0.85");
        assertThat(suggest(rejected(36, 0.85))).isEmpty();
    }

    // ---- Both lines ----

    @Test
    @DisplayName("Low scores rejected and high ones accepted suggests moving both lines")
    void bothAtOnce() {
        assertThat(moves(suggest(both(rejected(36, 0.55), accepted(36, 0.80)))))
                .containsExactly("LOWER_THRESHOLD to 0.8", "RAISE_FLOOR to 0.6");
    }

    @Test
    @DisplayName("If both lines would move to the same place, neither is suggested")
    void linesThatWouldMeet() {
        assertThat(suggest(both(rejected(36, 0.55), accepted(36, 0.60)))).isEmpty();
        assertThat(moves(suggest(both(rejected(36, 0.55), accepted(36, 0.65)))))
                .containsExactly("LOWER_THRESHOLD to 0.65", "RAISE_FLOOR to 0.6");
    }

    @Test
    @DisplayName("From a line that is not a multiple of 5, the suggestion is still a multiple of 5")
    void linesSetByHand() {
        var evidence = evidence(both(rejected(36, 0.53), accepted(36, 0.86)), List.of())
                .automatic(new Line(0.87, Instant.EPOCH))
                .floor(new Line(0.52, Instant.EPOCH))
                .build();

        assertThat(moves(calibration.suggest(evidence, NOW)))
                .containsExactly("LOWER_THRESHOLD to 0.85", "RAISE_FLOOR to 0.55");
    }

    @Test
    @DisplayName("The minimum and the window are settings")
    void settings() {
        var strict = new Calibration(50, Duration.ofDays(7));
        var old = NOW.minus(Duration.ofDays(8));

        assertThat(strict.suggest(evidence(accepted(49, 0.70), List.of()).build(), NOW))
                .isEmpty();
        assertThat(strict.suggest(evidence(accepted(50, 0.70), List.of()).build(), NOW))
                .extracting(CalibrationSuggestion::window)
                .containsExactly(Duration.ofDays(7));
        assertThat(strict.suggest(
                        evidence(madeAt(old, accepted(50, 0.70)), List.of()).build(), NOW))
                .isEmpty();
    }

    // ---- Which decisions count ----

    @Test
    @DisplayName("A decision counts for exactly 30 days, for all three suggestions")
    void window() {
        var oldest = NOW.minus(Duration.ofDays(30));

        assertThat(allThree(oldest, MODEL)).containsExactly(LOWER_THRESHOLD, RAISE_FLOOR, CHANGE_MODEL);
        assertThat(allThree(oldest.minusMillis(1), MODEL)).isEmpty();
    }

    @ParameterizedTest(name = "{0}, {1}")
    @CsvSource({"other,model-a", "llm,model-b"})
    @DisplayName("Scores from another provider or model do not count, for any suggestion")
    void anotherModel(String provider, String model) {
        assertThat(allThree(YESTERDAY, new Provenance(provider, model))).isEmpty();
    }

    @Test
    @DisplayName("Decisions made before a line moved do not count towards moving it again")
    void sinceTheLineMoved() {
        var evidence = evidence(both(rejected(36, 0.55), accepted(36, 0.80)), linked(10, 0));
        var before = new Line(0.90, YESTERDAY);
        var floorBefore = new Line(0.50, YESTERDAY);
        var after = new Line(0.90, YESTERDAY.plusMillis(1));
        var floorAfter = new Line(0.50, YESTERDAY.plusMillis(1));

        assertThat(kinds(evidence.automatic(before).floor(floorBefore)))
                .containsExactly(LOWER_THRESHOLD, RAISE_FLOOR, CHANGE_MODEL);
        assertThat(kinds(evidence.automatic(after).floor(floorBefore))).containsExactly(RAISE_FLOOR, CHANGE_MODEL);
        assertThat(kinds(evidence.automatic(before).floor(floorAfter))).containsExactly(LOWER_THRESHOLD);
    }

    @Test
    @DisplayName("A comment held back by the limit on each meeting neither counts nor blocks")
    void heldBack() {
        assertThat(suggest(both(accepted(35, 0.70), heldBack(accepted(36, 0.95)))))
                .isEmpty();
        assertThat(moves(suggest(both(accepted(36, 0.70), heldBack(rejected(1, 0.95))))))
                .containsExactly("LOWER_THRESHOLD to 0.7");
    }

    @Test
    @DisplayName("One held back before the line was raised still does not count, though its score is now below it")
    void heldBackThenTheLineRose() {
        var decisions = both(accepted(35, 0.85), heldBack(accepted(1, 0.91)));
        var evidence = evidence(decisions, List.of())
                .automatic(new Line(0.95, Instant.EPOCH))
                .build();

        assertThat(calibration.suggest(evidence, NOW)).isEmpty();
    }

    @Test
    @DisplayName("Decisions made several at a time count towards neither move, and still block both")
    void inBulk() {
        assertThat(suggest(both(accepted(35, 0.70), inBulk(accepted(36, 0.70)))))
                .isEmpty();
        assertThat(suggest(both(rejected(35, 0.55), inBulk(rejected(36, 0.55)))))
                .isEmpty();
        assertThat(suggest(both(accepted(36, 0.70), inBulk(rejected(2, 0.70))))).isEmpty();
        assertThat(suggest(both(rejected(36, 0.55), inBulk(accepted(2, 0.55))))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(doubles = {-0.01, 1.01, Double.NaN})
    @DisplayName("A score that is not from 0 to 1 is refused, because it could not block a move")
    void impossibleScore(double score) {
        assertThatThrownBy(() -> decision(score, false)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0, 1})
    @DisplayName("A score of exactly 0 or 1 is allowed")
    void extremeScore(double score) {
        assertThat(decision(score, false).score()).isEqualTo(score);
    }

    // ---- Unmatched mentions ----

    @ParameterizedTest(name = "{0} of {1}: {2}")
    @CsvSource({
        "9, 9, false", // too few, though all were real
        "9, 10, true",
        "8, 10, false",
        "9, 11, false", // the PRD's example, 48% at the low end
        "10, 11, true", // 59%
        "14, 20, false", // 46%
        "15, 20, true", // 51%
        "13, 17, true", // a coin does as well 2.45% of the time
        "22, 32, false", // 2.51%
        "0, 40, false",
        "549, 1000, true" // far past what a long can count
    })
    @DisplayName("Another model is suggested when surely more than half the unmatched mentions were real")
    void changeModel(int real, int resolved, boolean suggested) {
        var suggestions = calibration.suggest(
                evidence(List.of(), linked(real, resolved - real)).build(), NOW);

        if (suggested) {
            assertThat(suggestions)
                    .containsExactly(CalibrationSuggestion.builder()
                            .kind(CHANGE_MODEL)
                            .supporting(real)
                            .decisions(resolved)
                            .window(Duration.ofDays(30))
                            .build());
        } else {
            assertThat(suggestions).isEmpty();
        }
    }

    // ---- How often the rule is wrong ----

    @Test
    @DisplayName(
            "Asked once, after 36 decisions, a CKA that is right 90% of the time gets a wrong suggestion under 2.5%"
                    + " of the time")
    void wrongWhenAskedOnce() {
        var random = new Random(23);

        assertThat(shareWrong(
                        20_000,
                        () -> !suggest(randomDecisions(random, 36, 85, 0.90)).isEmpty()))
                .isBetween(0.020, 0.025);
        assertThat(shareWrong(
                        20_000,
                        () -> !suggest(randomDecisions(random, 36, 85, 0.85)).isEmpty()))
                .isLessThan(0.005);
    }

    @ParameterizedTest(name = "{0} decisions in 30 days, scoring {1}% to 89%, right {2} of the time")
    @CsvSource({
        "36, 85, 0.90, 0.48, 0.70", // worked out exactly: 59%
        "36, 85, 0.85, 0.05, 0.23", // worked out exactly: 14%
        "72, 50, 0.90, 0.33, 0.55", // a separate simulation: 44%
    })
    @DisplayName("Asked after every decision for a year, it gets one far more often than that")
    void wrongWhenAskedAllYear(int perMonth, int lowest, double trulyRight, double atLeast, double atMost) {
        var random = new Random(23);

        assertThat(shareWrong(200, () -> wrongWithinAYear(random, perMonth, lowest, trulyRight)))
                .isBetween(atLeast, atMost);
    }

    private boolean wrongWithinAYear(Random random, int perMonth, int lowest, double trulyRight) {
        var year = randomDecisions(random, perMonth * 12, lowest, trulyRight);
        for (var i = 0; i < year.size(); i++) {
            var at = NOW.plus(Duration.ofDays(30).dividedBy(perMonth).multipliedBy(i));
            year.set(i, year.get(i).toBuilder().decidedAt(at).build());
            // Older ones are outside the window, and passing them all makes this take half a minute.
            var recent = year.subList(Math.max(0, i - perMonth - 5), i + 1);
            if (!calibration.suggest(evidence(recent, List.of()).build(), at).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static double shareWrong(int trials, BooleanSupplier trial) {
        return IntStream.range(0, trials).filter(i -> trial.getAsBoolean()).count() / (double) trials;
    }

    /** Whole-percent scores from the lowest up to 89%, each as likely as the next. */
    private static List<Decision> randomDecisions(Random random, int count, int lowest, double trulyRight) {
        return IntStream.range(0, count)
                .mapToObj(i -> decision(random.nextInt(lowest, 90) / 100.0, random.nextDouble() < trulyRight))
                .collect(Collectors.toCollection(ArrayList::new));
    }

    // ---- Fixtures ----

    private List<CalibrationSuggestion> suggest(List<Decision> comments) {
        return calibration.suggest(evidence(comments, List.of()).build(), NOW);
    }

    private List<CalibrationSuggestion.Kind> kinds(CalibrationEvidence.CalibrationEvidenceBuilder evidence) {
        return calibration.suggest(evidence.build(), NOW).stream()
                .map(CalibrationSuggestion::kind)
                .toList();
    }

    /** Evidence for every kind of suggestion, all made at one time by one model. */
    private List<CalibrationSuggestion.Kind> allThree(Instant at, Provenance scoredBy) {
        UnaryOperator<List<Decision>> made = decisions -> decisions.stream()
                .map(d -> d.toBuilder().decidedAt(at).scoredBy(scoredBy).build())
                .toList();
        return kinds(evidence(made.apply(both(rejected(36, 0.55), accepted(36, 0.80))), made.apply(linked(10, 0))));
    }

    private static List<String> moves(List<CalibrationSuggestion> suggestions) {
        return suggestions.stream().map(s -> s.kind() + " to " + s.to()).toList();
    }

    private static CalibrationEvidence.CalibrationEvidenceBuilder evidence(
            List<Decision> comments, List<Decision> unmatched) {
        return CalibrationEvidence.builder()
                .automatic(new Line(0.90, Instant.EPOCH))
                .floor(new Line(0.50, Instant.EPOCH))
                .current(MODEL)
                .comments(comments)
                .unmatched(unmatched);
    }

    private static List<Decision> accepted(int count, double score) {
        return Collections.nCopies(count, decision(score, true));
    }

    private static List<Decision> rejected(int count, double score) {
        return Collections.nCopies(count, decision(score, false));
    }

    private static List<Decision> linked(int linked, int dismissed) {
        return both(accepted(linked, 0.70), rejected(dismissed, 0.70));
    }

    private static List<Decision> heldBack(List<Decision> decisions) {
        return decisions.stream().map(d -> d.toBuilder().heldBack(true).build()).toList();
    }

    private static List<Decision> inBulk(List<Decision> decisions) {
        return decisions.stream().map(d -> d.toBuilder().inBulk(true).build()).toList();
    }

    private static List<Decision> madeAt(Instant at, List<Decision> decisions) {
        return decisions.stream().map(d -> d.toBuilder().decidedAt(at).build()).toList();
    }

    private static List<Decision> both(List<Decision> some, List<Decision> others) {
        return Stream.concat(some.stream(), others.stream()).toList();
    }

    private static Decision decision(double score, boolean real) {
        return Decision.builder()
                .score(score)
                .real(real)
                .decidedAt(YESTERDAY)
                .scoredBy(MODEL)
                .build();
    }
}
