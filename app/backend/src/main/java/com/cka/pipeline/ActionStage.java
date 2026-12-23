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
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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

    private static final ExecutorService JUDGING = Executors.newVirtualThreadPerTaskExecutor();

    private final DecisionProvider decision;
    private final WorkItemProvider workItems;
    private final CommentPolicy comments;

    /** Asked on every run, because a person can change the thresholds while CKA runs (T23). */
    private final Supplier<Thresholds> thresholds;

    /**
     * How long a meeting may take to judge. Without a limit a slow one would go on asking, and paying,
     * after the broker had taken its message back, then post late. After about an hour the meetings
     * queued behind it would be lost.
     */
    private final Duration judgingLimit;

    private final TriggerPhrase triggerPhrase;
    private final EventBus bus;
    private final AuditTrail audit;

    public void start() {
        bus.subscribe(KnowledgeStored.class, stored -> {
            List<Action> actions;
            try {
                var judged = judgeInTime(stored);
                judged.auditEntries().forEach(Runnable::run);
                actions = judged.actions();
            } catch (RuntimeException e) {
                // The bus drops the event, so without this entry the chain would simply stop. Logged
                // first, in case the audit store is what failed.
                log.warn("Could not judge the meeting [chain {}]", stored.chainId(), e);
                audit.judgingFailed(stored.chainId(), reason(e));
                throw e;
            }
            for (var action : actions) {
                try {
                    settle(stored.chainId(), stored.knowledge(), action);
                } catch (RuntimeException e) {
                    // Only the bus can fail here. The other tickets still get their turn.
                    log.error(
                            "Could not publish what happened to {} [chain {}]",
                            action.workItemId(),
                            stored.chainId(),
                            e);
                }
            }
        });
    }

    /**
     * @param auditEntries what is written to the chain besides the actions. Not written while judging,
     *                     so that a meeting given up on cannot add to its chain afterwards
     */
    private record Judged(List<Action> actions, List<Runnable> auditEntries) {}

    /** Judges on another thread, because a question already asked can outlast the limit by itself. */
    private Judged judgeInTime(KnowledgeStored stored) {
        var deadline = System.nanoTime() + judgingLimit.toNanos();
        try {
            // Interrupts the judging when it gives up.
            return JUDGING.invokeAny(
                    List.of(() -> judge(stored, deadline)), judgingLimit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw outOfTime();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof RuntimeException cause ? cause : new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("CKA stopped while judging the meeting", e);
        }
    }

    /** Asked before every question, because a provider may not stop when it is interrupted. */
    private void requireTimeLeft(long deadline) {
        if (System.nanoTime() - deadline >= 0) {
            throw outOfTime();
        }
    }

    private IllegalStateException outOfTime() {
        return new IllegalStateException("judging the meeting took over " + judgingLimit.toMinutes() + " minutes");
    }

    /** Asks every question about a meeting. Nothing has been posted or recorded when it returns. */
    private Judged judge(KnowledgeStored stored, long deadline) {
        var limits = thresholds.get();
        var tickets = workItems.candidatePool();
        var pool = tickets.stream().filter(item -> !item.closed()).toList();
        var transcript = stored.knowledge().content().transcript();

        // One mention per ticket, so a ticket discussed all meeting gets one comment.
        var best = new LinkedHashMap<String, Mention>();
        var notListed = new ArrayList<Mention>();
        for (var passage : Transcript.passages(transcript)) {
            requireTimeLeft(deadline);
            var scores = decision.scoreMentions(passage, tickets);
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
        var entries = new ArrayList<Runnable>();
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
                requestedChange(stored.chainId(), requests, item, limits, deadline, entries)
                        .ifPresent(actions::add);
            } else {
                ignored.add(mention);
                if (!requests.isEmpty()) {
                    entries.add(() ->
                            audit.requestNotProposed(stored.chainId(), item.id(), "it scored below the mention floor"));
                }
            }
        }

        tickets.stream()
                .filter(WorkItem::closed)
                .filter(item -> sentences.stream().anyMatch(said -> triggerPhrase.isSaidWith(item.id(), said)))
                .forEach(item -> entries.add(
                        () -> audit.requestNotProposed(stored.chainId(), item.id(), "it is already closed")));
        notListed.forEach(
                mention -> entries.add(() -> audit.mentionUnmatched(stored.chainId(), mention, limits.mentionFloor())));
        ignored.stream()
                .max(Comparator.comparingDouble(Mention::confidence))
                .ifPresent(closest -> entries.add(
                        () -> audit.mentionsIgnored(stored.chainId(), ignored.size(), closest, limits.mentionFloor())));
        // requestedChange records running out of time as one ticket's failure. It is the meeting's.
        requireTimeLeft(deadline);
        return new Judged(actions, entries);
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
    private Optional<Action> requestedChange(
            UUID chainId,
            List<String> requests,
            WorkItem item,
            Thresholds limits,
            long deadline,
            List<Runnable> entries) {
        if (requests.isEmpty()) {
            return Optional.empty();
        }
        try {
            var change = requests.stream()
                    .peek(_ -> requireTimeLeft(deadline))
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
                entries.add(() -> audit.requestNotProposed(chainId, item.id(), "no change CKA can make was asked for"));
            }
            return change;
        } catch (RuntimeException e) {
            log.warn("Could not judge the request about {} [chain {}]", item.id(), chainId, e);
            entries.add(() -> audit.requestNotProposed(chainId, item.id(), reason(e)));
            return Optional.empty();
        }
    }

    /** Checks 1, 3 and 4: confident enough, and of a type trusted to go ahead without a person. */
    private void settle(UUID chainId, Knowledge knowledge, Action action) {
        if (action.confidence() < action.threshold() || !action.type().automatic()) {
            bus.publish(ActionProposed.builder().chainId(chainId).action(action).build());
            return;
        }
        try {
            switch (action.type()) {
                case COMMENT ->
                    workItems.comment(action.workItemId(), comments.comment(chainId, knowledge, action.excerpt()));
                // Unreachable while CLOSE is not automatic.
                case CLOSE -> throw new IllegalStateException("closing without a person is not supported");
            }
        } catch (RuntimeException e) {
            log.warn("Could not apply {} on {} [chain {}]", action.type(), action.workItemId(), chainId, e);
            bus.publish(ActionFailed.builder()
                    .chainId(chainId)
                    .action(action)
                    .error(reason(e))
                    .build());
            return;
        }
        bus.publish(ActionApplied.builder().chainId(chainId).action(action).build());
    }

    private static String reason(RuntimeException e) {
        return Objects.requireNonNullElse(e.getMessage(), e.toString());
    }
}
