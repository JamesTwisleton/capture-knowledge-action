package com.cka.evals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.cka.evals.Interval.Tally;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("95% intervals")
class IntervalTest {

    @Test
    @DisplayName("Wilson's interval matches the published example of 81 in 263")
    void wilsonMatchesAPublishedValue() {
        // Newcombe (1998), Statistics in Medicine 17:857, method 3.
        var interval = Interval.wilson(81.0 / 263, 263, 1.96);

        assertThat(interval.low()).isCloseTo(0.2553, within(0.0005));
        assertThat(interval.high()).isCloseTo(0.3662, within(0.0005));
    }

    @Test
    @DisplayName("The same 40 of 50 is worth less when the ten mistakes share two meetings")
    void mistakesThatBunchWidenTheInterval() {
        var spread = Interval.ofShare(Collections.nCopies(10, new Tally(4, 5)));
        var bunched = new ArrayList<>(Collections.nCopies(8, new Tally(5, 5)));
        bunched.addAll(List.of(new Tally(0, 5), new Tally(0, 5)));

        assertThat(width(Interval.ofShare(bunched))).isGreaterThan(1.5 * width(spread));
    }

    @Test
    @DisplayName("A perfect score is not reported as certain")
    void aPerfectScoreStillHasALowerEnd() {
        // 60 answers in threes that are at least 10% alike are worth 60 / 1.2 = 50, and Student's t for
        // 20 meetings is 2.093. With no misses the lower end is n / (n + t²) = 50 / 54.38.
        assertThat(Interval.ofShare(Collections.nCopies(20, new Tally(3, 3))).low())
                .isCloseTo(0.9195, within(0.0005));
    }

    @Test
    @DisplayName("Contains the truth about 95 times in 100 when passages of one meeting are alike")
    void coversTheTruth() {
        for (var truth : List.of(0.7, 0.9)) {
            var random = new Random(1);
            var covered = 0;
            for (var trial = 0; trial < 2000; trial++) {
                var meetings = new ArrayList<Tally>();
                for (var meeting = 0; meeting < 20; meeting++) {
                    var size = 1 + random.nextInt(6);
                    var shared = random.nextDouble() < truth; // what this meeting's passages copy
                    var hits = 0;
                    for (var passage = 0; passage < size; passage++) {
                        var copies = random.nextDouble() < Math.sqrt(0.2); // a correlation of 0.2
                        hits += (copies ? shared : random.nextDouble() < truth) ? 1 : 0;
                    }
                    meetings.add(new Tally(hits, size));
                }
                var interval = Interval.ofShare(meetings);
                covered += interval.low() <= truth && truth <= interval.high() ? 1 : 0;
            }
            assertThat(covered / 2000.0).as("when the truth is %s", truth).isBetween(0.94, 0.99);
        }
    }

    @Test
    @DisplayName("No wrong comment in 20 meetings still allows for about 18 in 100")
    void noneSeenIsNotNoneEver() {
        var interval = Interval.ofRate(Collections.nCopies(20, 0));

        assertThat(interval.low()).isZero();
        assertThat(interval.high()).isCloseTo(3.69 / 20, within(0.002)); // the exact Poisson limit
    }

    @Test
    @DisplayName("Ten wrong comments in one meeting say less about the rate than one in each of ten")
    void bunchedMistakesWidenTheRate() {
        var spread = new ArrayList<>(Collections.nCopies(10, 0));
        spread.addAll(Collections.nCopies(10, 1));
        var bunched = new ArrayList<>(Collections.nCopies(19, 0));
        bunched.add(10);

        // Garwood's exact interval for 10 events is 4.80 to 18.39.
        assertThat(Interval.ofRate(spread).low()).isCloseTo(4.80 / 20, within(0.002));
        assertThat(Interval.ofRate(spread).high()).isCloseTo(18.39 / 20, within(0.002));
        assertThat(width(Interval.ofRate(bunched))).isGreaterThan(2 * width(Interval.ofRate(spread)));
    }

    private static double width(Interval interval) {
        return interval.high() - interval.low();
    }
}
