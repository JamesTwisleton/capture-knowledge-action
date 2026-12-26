package com.cka.pipeline;

import com.cka.core.Thresholds;
import com.cka.pipeline.CalibrationEvidence.Decision;
import com.cka.pipeline.CalibrationSuggestion.Kind;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.decision.SqlThresholds.Line;
import com.cka.provider.triage.Verdicts;
import com.cka.provider.triage.Verdicts.Verdict;
import java.time.Clock;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Suggests where one pipeline's mention lines should sit, and moves one when a person says so
 * (PRD 9.2). Nothing else moves a line: a suggestion is worked out each time somebody asks, and is
 * never stored or acted on.
 */
@RequiredArgsConstructor
public class CalibrationService {

    private final String pipelineId;
    private final Calibration calibration;
    private final SqlThresholds thresholds;
    private final Verdicts verdicts;

    /** {@code null} while CKA_PROVIDER_AUDIT is none, and then no line moves. */
    private final AuditTrail audit;

    private final Clock clock;
    private final TransactionOperations transaction;

    public Thresholds lines() {
        return thresholds.current(pipelineId);
    }

    public List<CalibrationSuggestion> suggestions() {
        // One transaction, so that the lines and the decisions are from the same moment.
        return transaction.execute(_ -> suggest());
    }

    /** What {@link #move} would have changed in the last weeks. It moves nothing. */
    public MovePreview preview(Line line, double to) {
        requirePossible(to);
        var since = clock.instant().minus(calibration.window());
        return transaction.execute(_ -> {
            var from = at(line, lines());
            var low = Math.min(from, to);
            var high = Math.max(from, to);
            return new MovePreview(
                    from,
                    to,
                    calibration.window().toDays(),
                    verdicts.commentsBetween(pipelineId, since, low, high),
                    verdicts.mentionsBetween(pipelineId, since, low, high));
        });
    }

    /**
     * Moves one line for a person. Meetings judged from now on use it. One being judged finishes with the
     * lines it started with, and nothing already proposed or posted changes.
     *
     * @param from where the person saw it, so that nobody moves a line they have not looked at
     * @return all the lines, as they now stand
     */
    public Thresholds move(Line line, double from, double to, String person) {
        if (audit == null) {
            throw new Refused(Refused.Why.NOT_CONFIGURED, "No line can be moved while CKA_PROVIDER_AUDIT is none");
        }
        requirePossible(to);
        if (from == to) {
            throw new Refused(Refused.Why.INVALID, "That would leave the line where it is: " + to);
        }
        transaction.executeWithoutResult(_ -> {
            var suggested = suggest().stream()
                    .filter(suggestion -> suggestion.kind() == kind(line) && suggestion.to() == to)
                    .findFirst();
            if (!thresholds.move(pipelineId, line, from, to, clock.instant())) {
                throw refusal(line, from);
            }
            audit.thresholdChanged(pipelineId, line, from, to, suggested, person);
        });
        return lines();
    }

    private static void requirePossible(double to) {
        // Written this way round so that NaN is refused too.
        if (!(to >= 0 && to <= 1)) {
            throw new Refused(Refused.Why.INVALID, "A line must be from 0 to 1");
        }
    }

    private static double at(Line line, Thresholds lines) {
        return switch (line) {
            case MENTION -> lines.mention();
            case MENTION_FLOOR -> lines.mentionFloor();
        };
    }

    private Refused refusal(Line line, double from) {
        var lines = lines();
        var now = at(line, lines);
        return new Refused(
                Refused.Why.CONFLICT,
                now != from
                        ? "The line is at " + now + " now, not " + from + ". Look again before you move it"
                        : "The floor must stay below the line for automatic comments. They are at "
                                + lines.mentionFloor() + " and " + lines.mention());
    }

    private static Kind kind(Line line) {
        return switch (line) {
            case MENTION -> Kind.LOWER_THRESHOLD;
            case MENTION_FLOOR -> Kind.RAISE_FLOOR;
        };
    }

    private List<CalibrationSuggestion> suggest() {
        var now = clock.instant();
        var since = now.minus(calibration.window());
        var lines = lines();
        var moved = thresholds.lastMoved(pipelineId);
        return verdicts.latestScorer(pipelineId)
                .map(current -> calibration.suggest(
                        CalibrationEvidence.builder()
                                .automatic(new CalibrationEvidence.Line(lines.mention(), moved.mention()))
                                .floor(new CalibrationEvidence.Line(lines.mentionFloor(), moved.mentionFloor()))
                                .current(current)
                                .comments(verdicts.onComments(pipelineId, since).stream()
                                        // Also true of a comment made by linking a mention: it stores the floor.
                                        .map(said -> decision(said, said.confidence() >= said.threshold()))
                                        .toList())
                                .unmatched(verdicts.onUnmatched(pipelineId, since).stream()
                                        .map(said -> decision(said, false))
                                        .toList())
                                .build(),
                        now))
                .orElse(List.of());
    }

    private static Decision decision(Verdict said, boolean heldBack) {
        return Decision.builder()
                .score(said.confidence())
                .real(said.real())
                .heldBack(heldBack)
                .inBulk(said.inBulk())
                .decidedAt(said.decidedAt())
                .scoredBy(said.scoredBy())
                .build();
    }
}
