package com.cka.evals;

import java.util.Collection;

/**
 * A 95% interval: the range of true values that could easily have produced what was observed.
 *
 * <p>The passages of one meeting are alike, so ten from one meeting say less than ten from ten
 * meetings. {@link #ofShare} and {@link #ofRate} first work out how many <em>independent</em>
 * observations the data is worth, then use a textbook formula with that smaller number.
 */
record Interval(double low, double high) {

    /** Normally distributed values fall within this many standard deviations 95% of the time. */
    static final double Z = 1.96;

    /**
     * How alike two passages of one meeting are assumed to be, at the least. The data has its own
     * say, but twenty meetings can look unrelated by luck, and a perfect score looks unrelated always.
     */
    private static final double LEAST_LIKENESS = 0.1;

    /** How often something was so in one meeting: {@code hits} times out of {@code total}. */
    record Tally(int hits, int total) {}

    /** For a share, such as precision, with one tally per meeting. */
    static Interval ofShare(Collection<Tally> meetings) {
        var counted = meetings.stream().filter(m -> m.total() > 0).toList();
        double total = counted.stream().mapToInt(Tally::total).sum();
        double share = counted.stream().mapToInt(Tally::hits).sum() / total;
        double groups = counted.size();

        // How much more the share varies between meetings than independent answers would: the
        // "design effect" of survey statistics.
        var squares = counted.stream()
                .mapToDouble(m -> Math.pow(m.hits() - share * m.total(), 2))
                .sum();
        var observed = share == 0 || share == 1 || groups < 2
                ? 1
                : groups / (groups - 1) * squares / (total * share * (1 - share));
        var typicalSize =
                counted.stream().mapToDouble(m -> m.total() * m.total()).sum() / total;
        var assumed = 1 + (typicalSize - 1) * LEAST_LIKENESS;

        // Few meetings make the estimate above shaky, so widen: Student's t instead of Z.
        var freedom = Math.max(1, groups - 1);
        var t = Z + 2.37 / freedom + 2.82 / (freedom * freedom);
        return wilson(share, total / Math.max(observed, assumed), t);
    }

    /** Wilson's interval for a share. Unlike the usual plus-or-minus, it works near 0% and 100%. */
    static Interval wilson(double share, double observations, double z) {
        var z2 = z * z / observations;
        var centre = (share + z2 / 2) / (1 + z2);
        var reach = z / (1 + z2) * Math.sqrt(share * (1 - share) / observations + z2 / (4 * observations));
        return new Interval(Math.max(0, centre - reach), Math.min(1, centre + reach));
    }

    /**
     * For a rate, such as wrong comments per meeting. Byar's approximation to the exact Poisson
     * interval, so zero seen does not become "zero, for certain".
     */
    static Interval ofRate(Collection<Integer> perMeeting) {
        double meetings = perMeeting.size();
        double seen = perMeeting.stream().mapToInt(n -> n).sum();
        var mean = seen / meetings;
        var variance =
                perMeeting.stream().mapToDouble(n -> Math.pow(n - mean, 2)).sum() / (meetings - 1);
        // Bad meetings come with several mistakes at once; count each such bunch as fewer events.
        var bunching = seen == 0 ? 1 : Math.max(1, variance / mean);
        var events = seen / bunching;
        var low = events == 0 ? 0 : events * Math.pow(1 - 1 / (9 * events) - Z / (3 * Math.sqrt(events)), 3);
        var above = events + 1;
        var high = above * Math.pow(1 - 1 / (9 * above) + Z / (3 * Math.sqrt(above)), 3);
        return new Interval(Math.max(0, low) * bunching / meetings, high * bunching / meetings);
    }
}
