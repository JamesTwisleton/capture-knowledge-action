package com.cka.pipeline;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.Knowledge;
import com.cka.core.Mention;
import com.cka.core.MentionScores;
import com.cka.core.Provenance;
import com.cka.core.Thresholds;
import com.cka.core.WorkItem;
import com.cka.core.event.ActionApplied;
import com.cka.core.event.ActionFailed;
import com.cka.core.event.ActionProposed;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Action: knowledge stored in; comments posted, and proposals for a person, out. This is the gate
 * chain of PRD 9.1. The decision provider answers questions; every comparison is made here.
 *
 * <p>The whole meeting is judged before anything is posted, so a model that fails or answers
 * nonsense halfway through leaves nothing behind.
 */
@Slf4j
@RequiredArgsConstructor
public class ActionStage {

    private final DecisionProvider decision;
    private final WorkItemProvider workItems;
    private final CommentPolicy comments;

    /** Asked on every run, because a person can change the thresholds while CKA runs (T23). */
    private final Supplier<Thresholds> thresholds;

    /** The most comments one meeting can post without a person. The rest wait in triage. */
    private final int maxAutomaticComments;

    private final TriggerPhrase triggerPhrase;
    private final EventBus bus;
    private final AuditTrail audit;

    public void start() {
        bus.subscribe("action", KnowledgeStored.class, stored -> {
            Verdict verdict;
            try {
                verdict = judge(stored);
            } catch (RuntimeException e) {
                // The bus sets the event aside, so without this entry the chain would simply stop. Logged
                // first, in case the audit store is what failed.
                log.warn("Could not judge the meeting [chain {}]", stored.chainId(), e);
                audit.judgingFailed(stored.chainId(), reason(e));
                throw e;
            }
            // First, so that a meeting cut off twice while posting comments still has its proposals.
            var unpublished = new ArrayList<RuntimeException>();
            verdict.propose()
                    .forEach(action -> publish(
                            ActionProposed.builder()
                                    .chainId(stored.chainId())
                                    .action(action)
                                    .build(),
                            action,
                            unpublished));
            verdict.apply()
                    .forEach(action ->
                            publish(apply(stored.chainId(), stored.knowledge(), action), action, unpublished));
            if (!unpublished.isEmpty()) {
                // Set aside, not counted as handled: a proposal may be lost. Judging the meeting again never
                // comments twice on one ticket, because the first comment is found there.
                throw new IllegalStateException(
                        unpublished.size() + " of the meeting's results could not be published",
                        unpublished.getFirst());
            }
        });
    }

    /** What to do about a meeting: what goes ahead now, highest score first, and what waits for a person. */
    private record Verdict(List<Action> apply, List<Action> propose) {}

    /** Asks every question about a meeting. Nothing has been posted or proposed when it returns. */
    private Verdict judge(KnowledgeStored stored) {
        var limits = thresholds.get();
        var pool = workItems.candidatePool();
        var transcript = stored.knowledge().content().transcript();

        // One mention per ticket, so a ticket discussed all meeting gets one comment.
        var best = new LinkedHashMap<String, Mention>();
        var notListed = new ArrayList<Mention>();
        for (var passage : Transcript.passages(transcript)) {
            var scores = decision.scoreMentions(passage, pool);
            requireOneScorePerTicket(scores, pool);
            scores.byWorkItemId()
                    .forEach((id, score) ->
                            best.merge(id, mention(passage, id, score, scores.scoredBy()), ActionStage::moreConfident));
            if (scores.notListed() >= limits.mentionFloor()) {
                notListed.add(mention(passage, null, scores.notListed(), scores.scoredBy()));
            }
        }

        var sentences = Transcript.sentences(transcript);
        var actions = new ArrayList<Action>();
        var ignored = new ArrayList<Mention>();
        for (var item : pool) {
            var mention = best.get(item.id());
            if (mention == null) {
                continue; // an empty transcript, so nothing was asked
            }
            var requests = sentences.stream()
                    .filter(sentence -> triggerPhrase.isSaidWith(item.id(), sentence))
                    .toList();
            if (mention.confidence() >= limits.mentionFloor()) {
                actions.add(commentFor(mention, limits));
                requestedChange(stored.chainId(), requests, item, limits).ifPresent(actions::add);
            } else {
                ignored.add(mention);
                if (!requests.isEmpty()) {
                    audit.requestNotProposed(stored.chainId(), item.id(), "it scored below the mention floor");
                }
            }
        }

        notListed.forEach(mention -> audit.mentionUnmatched(stored.chainId(), mention, limits.mentionFloor()));
        ignored.stream()
                .max(Comparator.comparingDouble(Mention::confidence))
                .ifPresent(closest ->
                        audit.mentionsIgnored(stored.chainId(), ignored.size(), closest, limits.mentionFloor()));
        return cap(stored.chainId(), actions);
    }

    /**
     * Checks 1, 3 and 4, then the limit on automatic comments. The limit is on attempts: one that
     * fails still uses its place, because it may have been posted before the error.
     */
    private Verdict cap(UUID chainId, List<Action> actions) {
        // Only comments, while no other type is automatic.
        var automatic = actions.stream()
                .filter(action -> action.confidence() >= action.threshold()
                        && action.type().automatic())
                .sorted(Comparator.comparingDouble(Action::confidence).reversed())
                .toList();
        var apply = automatic.stream().limit(Math.max(0, maxAutomaticComments)).toList();
        if (apply.size() < automatic.size()) {
            audit.commentsHeldBack(chainId, automatic.size() - apply.size(), apply.size());
        }
        return new Verdict(
                apply,
                actions.stream().filter(action -> !apply.contains(action)).toList());
    }

    /** A ticket the model invented, or one it left out, means the answer cannot be trusted. */
    private static void requireOneScorePerTicket(MentionScores scores, List<WorkItem> pool) {
        var missing = pool.stream().map(WorkItem::id).collect(Collectors.toCollection(TreeSet::new));
        var invented = new TreeSet<>(scores.byWorkItemId().keySet());
        invented.removeAll(missing);
        missing.removeAll(scores.byWorkItemId().keySet());
        if (!invented.isEmpty() || !missing.isEmpty()) {
            throw new IllegalStateException("the decision provider scored " + invented.size()
                    + " tickets it was not given, and left out " + missing);
        }
    }

    private static Mention mention(String passage, String workItemId, double score, Provenance scoredBy) {
        return Mention.builder()
                .excerpt(passage)
                .workItemId(workItemId)
                .confidence(score)
                .scoredBy(scoredBy)
                .build();
    }

    /**
     * The highest score wins, and brings its own passage: a ticket was discussed if any passage
     * discusses it, and an average would sink one clear minute in an hour about other things. The
     * first passage wins a tie.
     */
    private static Mention moreConfident(Mention kept, Mention next) {
        return next.confidence() > kept.confidence() ? next : kept;
    }

    private static Action commentFor(Mention mention, Thresholds limits) {
        return Action.builder()
                .type(ActionType.COMMENT)
                .workItemId(mention.workItemId())
                .excerpt(mention.excerpt())
                .confidence(mention.confidence())
                .threshold(limits.mention())
                .decidedBy(mention.scoredBy())
                .build();
    }

    /**
     * The question behind check 3, about sentences that passed check 2. Asked of any mention at or
     * above the floor, not only those above the threshold: a close waits for a person either way,
     * and a spoken request should not vanish because the mention scored 0.85. The most confident
     * sentence wins. A failure costs this ticket its proposal and no other.
     */
    private Optional<Action> requestedChange(UUID chainId, List<String> requests, WorkItem item, Thresholds limits) {
        if (requests.isEmpty()) {
            return Optional.empty();
        }
        try {
            var change = requests.stream()
                    .flatMap(sentence -> decision.requestedChange(sentence, item).stream()
                            .map(asked -> Action.builder()
                                    .type(asked.type())
                                    .workItemId(item.id())
                                    .excerpt(sentence)
                                    .confidence(asked.confidence())
                                    .threshold(limits.close())
                                    .decidedBy(asked.scoredBy())
                                    .build()))
                    .max(Comparator.comparingDouble(Action::confidence));
            if (change.isEmpty()) {
                audit.requestNotProposed(chainId, item.id(), "no change CKA can make was asked for");
            }
            return change;
        } catch (RuntimeException e) {
            log.warn("Could not judge the request about {} [chain {}]", item.id(), chainId, e);
            audit.requestNotProposed(chainId, item.id(), reason(e));
            return Optional.empty();
        }
    }

    /** Does it, and says how that went. */
    private PipelineEvent apply(UUID chainId, Knowledge knowledge, Action action) {
        try {
            switch (action.type()) {
                case COMMENT ->
                    workItems.comment(action.workItemId(), comments.comment(chainId, knowledge, action.excerpt()));
                // Unreachable while CLOSE is not automatic.
                case CLOSE -> throw new IllegalStateException("closing without a person is not supported");
            }
        } catch (RuntimeException e) {
            log.warn("Could not apply {} on {} [chain {}]", action.type(), action.workItemId(), chainId, e);
            return ActionFailed.builder()
                    .chainId(chainId)
                    .action(action)
                    .error(reason(e))
                    .build();
        }
        return ActionApplied.builder().chainId(chainId).action(action).build();
    }

    /** One that cannot be published does not cost the other tickets their turn. */
    private void publish(PipelineEvent event, Action action, List<RuntimeException> unpublished) {
        try {
            bus.publish(event);
        } catch (RuntimeException e) {
            log.error("Could not publish what happened to {} [chain {}]", action.workItemId(), event.chainId(), e);
            unpublished.add(e);
        }
    }

    private static String reason(RuntimeException e) {
        return Objects.requireNonNullElse(e.getMessage(), e.toString());
    }
}
