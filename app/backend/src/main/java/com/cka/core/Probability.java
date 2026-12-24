package com.cka.core;

/** Rejects a model's score that is not a probability, before anything is compared with it. */
final class Probability {

    private Probability() {}

    static void require(double score) {
        // Written this way round so that NaN, which fails every comparison, is rejected too.
        if (!(score >= 0 && score <= 1)) {
            throw new IllegalArgumentException("a score must be from 0 to 1, but was " + score);
        }
    }
}
