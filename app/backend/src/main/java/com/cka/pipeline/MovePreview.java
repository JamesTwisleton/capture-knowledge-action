package com.cka.pipeline;

import com.cka.provider.triage.Verdicts.Comments;
import com.cka.provider.triage.Verdicts.Mentions;

/**
 * What lies between where a line is and where somebody thinks of moving it, so that they see it before they do.
 *
 * @param windowDays how far back it looks
 */
public record MovePreview(double from, double to, long windowDays, Comments comments, Mentions mentions) {}
