package com.cka.pipeline;

import com.cka.pipeline.CalibrationEvidence.Decision;
import com.cka.pipeline.CalibrationEvidence.Line;
import com.cka.pipeline.CalibrationSuggestion.Kind;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Turns people's decisions into suggestions for moving the mention lines (PRD 9.2). The rules, and
 * who chose them, are in {@code docs/delivery/briefs/T23.md}.
 *
 * @param minimumDecisions how many decisions must agree before a line is suggested
 * @param window           how far back decisions count
 */
public record Calibration(int minimumDecisions, Duration window) {

    /** The shortest perfect run with less than a 2.5% chance when only 90% are right: 0.9^36 = 2.25%. */
    static final int DEFAULT_MINIMUM_DECISIONS = 36;

    public static final Duration DEFAULT_WINDOW = Duration.ofDays(30);

    /** Lines are whole multiples of this, in percent. Whole numbers, because 0.9 - 0.05 is not 0.85. */
    private static final int STEP = 5;

    /** Of the decisions behind a line, how many must score within one step of it. */
    private static final int NEXT_TO_THE_LINE = 10;

    private static final int MINIMUM_UNMATCHED = 10;

    List<CalibrationSuggestion> suggest(CalibrationEvidence evidence, Instant now) {
        var lower = lowerThreshold(evidence, now);
        var raise = raiseFloor(evidence, now);
        if (lower.isPresent()
                && raise.isPresent()
                && lower.get().to().equals(raise.get().to())) {
            // Taking both would leave nothing to review. Which one to offer is for a person to decide.
            lower = Optional.empty();
            raise = Optional.empty();
        }
        return Stream.of(lower, raise, changeModel(evidence, now))
                .flatMap(Optional::stream)
                .toList();
    }

    /** The lowest line above the floor that every decision agrees with. */
    private Optional<CalibrationSuggestion> lowerThreshold(CalibrationEvidence evidence, Instant now) {
        var line = evidence.automatic();
        var decisions = comparable(evidence.comments(), line, evidence, now);
        return IntStream.iterate(STEP, percent -> percent < 100, percent -> percent + STEP)
                .filter(percent -> score(percent) > evidence.floor().value())
                .filter(percent -> decisions.stream().noneMatch(d -> !d.real() && d.score() >= score(percent)))
                .mapToObj(percent -> move(
                        Kind.LOWER_THRESHOLD,
                        line,
                        percent,
                        // Proposed before the line came down to here. Too high to argue for going lower.
                        decisions.stream().filter(d -> d.score() >= score(percent) && d.score() < line.value()),
                        d -> d.score() < score(percent + STEP)))
                .flatMap(Optional::stream)
                .findFirst();
    }

    /**
     * The highest floor below the automatic line that every decision agrees with. A linked mention
     * objects too, because the floor would hide the next one like it.
     */
    private Optional<CalibrationSuggestion> raiseFloor(CalibrationEvidence evidence, Instant now) {
        var line = evidence.floor();
        var decisions = comparable(evidence.comments(), line, evidence, now);
        var unmatched = comparable(evidence.unmatched(), line, evidence, now);
        return IntStream.iterate(100 - STEP, percent -> percent > 0, percent -> percent - STEP)
                .filter(percent -> score(percent) < evidence.automatic().value())
                .filter(percent -> Stream.of(decisions, unmatched)
                        .flatMap(List::stream)
                        .noneMatch(d -> d.real() && d.score() < score(percent)))
                .mapToObj(percent -> move(
                        Kind.RAISE_FLOOR,
                        line,
                        percent,
                        decisions.stream().filter(d -> d.score() >= line.value() && d.score() < score(percent)),
                        d -> d.score() >= score(percent - STEP)))
                .flatMap(Optional::stream)
                .findFirst();
    }

    private Optional<CalibrationSuggestion> move(
            Kind kind, Line line, int percent, Stream<Decision> inRange, Predicate<Decision> nextToTheLine) {
        // One click on a list is one judgement, so it cannot support a move. It can still object to one.
        var supporting = inRange.filter(d -> !d.inBulk()).toList();
        if (supporting.size() < minimumDecisions
                || supporting.stream().filter(nextToTheLine).count() < NEXT_TO_THE_LINE) {
            return Optional.empty();
        }
        return Optional.of(CalibrationSuggestion.builder()
                .kind(kind)
                .from(line.value())
                .to(score(percent))
                .supporting(supporting.size())
                .decisions(supporting.size())
                .window(window)
                .build());
    }

    private Optional<CalibrationSuggestion> changeModel(CalibrationEvidence evidence, Instant now) {
        // The floor is the line that decides which unmatched mentions are recorded at all.
        var resolved = comparable(evidence.unmatched(), evidence.floor(), evidence, now);
        var linked = (int) resolved.stream().filter(Decision::real).count();
        if (resolved.size() < MINIMUM_UNMATCHED || !surelyMoreThanHalf(linked, resolved.size())) {
            return Optional.empty();
        }
        return Optional.of(CalibrationSuggestion.builder()
                .kind(Kind.CHANGE_MODEL)
                .supporting(linked)
                .decisions(resolved.size())
                .window(window)
                .build());
    }

    /**
     * Same provider and model, inside the window, and made since the line last moved. Comments held
     * back by the limit on each meeting are left out by choice: question 2 in the T23 walkthrough.
     */
    private List<Decision> comparable(List<Decision> decisions, Line line, CalibrationEvidence evidence, Instant now) {
        return decisions.stream()
                .filter(d -> !d.heldBack())
                .filter(d -> d.scoredBy().equals(evidence.current()))
                .filter(d -> !d.decidedAt().isBefore(now.minus(window)))
                .filter(d -> !d.decidedAt().isBefore(line.movedAt()))
                .toList();
    }

    /**
     * Whether the exact two-sided 95% interval for {@code yes} of {@code total} lies wholly above a
     * half. That is the same as asking whether fair coins would do this well less than 2.5% of the
     * time, which whole numbers can answer.
     */
    private static boolean surelyMoreThanHalf(int yes, int total) {
        var waysToBeatIt = BigInteger.ZERO;
        var ways = BigInteger.ONE;
        for (var heads = total; heads >= yes; heads--) {
            waysToBeatIt = waysToBeatIt.add(ways);
            ways = ways.multiply(BigInteger.valueOf(heads)).divide(BigInteger.valueOf(total - heads + 1L));
        }
        return waysToBeatIt.multiply(BigInteger.valueOf(40)).compareTo(BigInteger.TWO.pow(total)) < 0;
    }

    private static double score(int percent) {
        return percent / 100.0;
    }
}
