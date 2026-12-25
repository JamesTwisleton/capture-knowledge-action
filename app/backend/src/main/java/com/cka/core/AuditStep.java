package com.cka.core;

import java.util.Set;

/**
 * The steps of the action decision chain (PRD 7.8) that an {@link AuditEntry} can record.
 * One per pipeline event, and one each for what has no event because no <em>stage</em> is waiting on
 * it: what judging a meeting found and did not act on, and what a human decided in triage, which is
 * final and not a request to anyone else (PRD 9.1).
 */
public enum AuditStep {
    CONTENT_CAPTURED,
    CONTENT_SUMMARISED,
    KNOWLEDGE_STORED,
    MENTION_UNMATCHED,
    /** A person said which ticket an unmatched mention meant. The comment that follows is a step of its own. */
    MENTION_LINKED,
    /** A person said an unmatched mention meant no ticket. */
    MENTION_DISMISSED,
    /** One per meeting: how many tickets scored below the mention floor, and the closest. */
    MENTIONS_IGNORED,
    /** The decision or work item provider failed, so nothing in the meeting was judged. */
    JUDGING_FAILED,
    /** A person had a step that failed for the whole meeting tried again, or sent to another provider. */
    STEP_RETRIED,
    /** A person gave such a step up. */
    STEP_DISMISSED,
    /** Somebody used the trigger phrase about a ticket, and nothing was proposed. */
    REQUEST_NOT_PROPOSED,
    /** Comments that passed the threshold and were not posted: over the limit, or turned down before. */
    COMMENTS_HELD_BACK,
    ACTION_PROPOSED,
    ACTION_ACCEPTED,
    ACTION_REJECTED,
    /** A person had a failed action tried again. How that went is the next step. */
    ACTION_RETRIED,
    /** A person gave a failed action up. */
    ACTION_DISMISSED,
    ACTION_APPLIED,
    ACTION_FAILED,
    /** A person agreed with an action in a trial, so it was not carried out and never will be (T28). */
    HELD_BACK_IN_TRIAL,
    /** An administrator switched trial mode on or off. It belongs to no meeting, as the next. */
    TRIAL_MODE_SWITCHED,
    /** A person moved a mention line (PRD 9.2). It belongs to no meeting, so it is a chain of its own. */
    THRESHOLD_CHANGED;

    /**
     * Static, not an instance member: initialised after the constants, which is what lets it
     * name them.
     */
    private static final Set<AuditStep> HUMAN_DECISIONS = Set.of(ACTION_ACCEPTED, ACTION_REJECTED);

    /**
     * The steps a human decides <em>about an action</em>, and so the ones the trust ramp counts
     * (PRD 9.2) and the front end shows as accept/reject history. An action CKA applied by itself
     * is {@link #ACTION_APPLIED} and is deliberately not one of these: it is not evidence of what
     * a person thinks of that action type. Nor is a retry or a dismissal, which answers a failure.
     *
     * <p><strong>Do not widen this set with mention decisions.</strong> PRD 9.2 now describes two
     * kinds of learning from two different sets of decisions: the trust score, which decides
     * <em>who approves</em> an action type and reads exactly these steps, and calibration, which
     * decides <em>where a threshold sits</em> and reads a human's verdict on mention detection.
     * They are both "human decisions", which is the trap — adding a linked unmatched mention here
     * would move a trust score on evidence about something else entirely, and nothing would fail.
     * Those verdicts are kept in the triage tables, for calibration to read.
     */
    public static Set<AuditStep> humanDecisions() {
        return HUMAN_DECISIONS;
    }
}
