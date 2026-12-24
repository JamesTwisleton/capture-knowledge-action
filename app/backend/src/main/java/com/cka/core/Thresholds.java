package com.cka.core;

import lombok.Builder;

/**
 * The action thresholds as they stood when they were read (PRD 9.1).
 *
 * @param mention      at or above it, a mention is commented on automatically
 * @param mentionFloor below it, a score is not a mention at all
 * @param close        check 3, for closing an item
 */
@Builder
public record Thresholds(double mention, double mentionFloor, double close) {}
