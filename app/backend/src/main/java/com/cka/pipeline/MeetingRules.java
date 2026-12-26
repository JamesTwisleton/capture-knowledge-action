package com.cka.pipeline;

import com.cka.provider.workitem.CommentPolicy;
import org.springframework.core.env.PropertyResolver;

/**
 * The settings about what CKA may do with a meeting by itself. Read with the providers, once for each
 * event, so that a meeting is judged by one version of the settings.
 *
 * @param triggerPhrase        what makes a spoken instruction deliberate (PRD 7.4)
 * @param maxAutomaticComments the most comments one meeting can post without a person. The rest wait in triage
 */
public record MeetingRules(TriggerPhrase triggerPhrase, int maxAutomaticComments, CommentPolicy comments) {

    /** @throws IllegalStateException if one of them has no value CKA can use */
    public static MeetingRules from(PropertyResolver settings) {
        return new MeetingRules(
                new TriggerPhrase(settings.getRequiredProperty("cka.decision.trigger-phrase")),
                settings.getRequiredProperty("cka.decision.max-automatic-comments", Integer.class),
                new CommentPolicy(
                        settings.getRequiredProperty("cka.comment.include-excerpt", Boolean.class),
                        // Off if a version has neither. CKA adds them when it starts, so only one from before they
                        // existed.
                        settings.getProperty("cka.comment.on-close", Boolean.class, false),
                        settings.getProperty("cka.comment.include-approver", Boolean.class, false)));
    }
}
