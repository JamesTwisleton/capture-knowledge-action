package com.cka.core;

import lombok.Builder;
import lombok.NonNull;

/**
 * Something the Action stage proposes, applies or fails to apply to a work item.
 *
 * <p>A {@link ActionType#COMMENT} proposed in triage is a <em>proposed comment</em>; any
 * other type proposed there is a <em>proposed action</em>. They share this shape, and triage
 * tells them apart by type (PRD 9.1).
 *
 * @param type       what the action does
 * @param workItemId the item it acts on
 * @param excerpt    the passage it came from, shown in triage; posted on the item only when
 *                   {@code CKA_COMMENT_INCLUDE_EXCERPT} is on
 * @param confidence the decision provider's confidence, from 0 to 1
 * @param threshold  the action threshold that confidence was compared with, kept because a person
 *                   can change it later (PRD 9.2). Boxed so that forgetting it fails
 * @param decidedBy  the decision provider and model that produced it
 * @param tracker    which tracker the item is in, because the settings can change before a person decides.
 *                   {@code null} if it was published before CKA recorded that
 */
@Builder
public record Action(
        @NonNull ActionType type,
        @NonNull String workItemId,
        @NonNull String excerpt,
        double confidence,
        @NonNull Double threshold,
        @NonNull Provenance decidedBy,
        String tracker) {}
