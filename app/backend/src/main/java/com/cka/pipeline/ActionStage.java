package com.cka.pipeline;

import com.cka.core.Action;
import com.cka.core.ActionType;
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
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderSet;
import com.cka.provider.decision.DecisionFailedException;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.TrialGate;
import com.cka.provider.workitem.WorkItemProvider;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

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

    private final PipelineProviders providers;
    private final CommentPolicy comments;

    /** By pipeline. Asked on every run, because a person can change the thresholds while CKA runs (T23). */
    private final Function<String, Thresholds> thresholds;

    /** The most comments one meeting can post without a person. The rest wait in triage. */
    private final int maxAutomaticComments;

    /**
     * How long a meeting may take to judge. Without a limit a slow one would go on asking, and paying,
     * after the broker had taken its message back, then post late. The meetings queued behind it would
     * wait all that time.
     */
    private final Duration judgingLimit;

    private final TriggerPhrase triggerPhrase;
    private final EventBus bus;
    private final AuditTrail audit;
    private final TriageRecorder triage;

    public void start() {
        bus.subscribe("action", KnowledgeStored.class, stored -> handle(stored, set -> set));
    }

    /** Judges one meeting again, with another decision provider (T17). The setting stays as it is. */
    public void handleWith(KnowledgeStored stored, DecisionProvider decision) {
        handle(stored, set -> new ProviderSet(set.llm(), set.knowledge(), decision, set.workItems()));
    }

    /** Judges one meeting and acts on it. */
    private void handle(KnowledgeStored stored, UnaryOperator<ProviderSet> choice) {
        ProviderSet used;
        Verdict verdict;
        String heldBack;
        try {
            // Before too, or a meeting that fails in a trial could be judged again after it, and be posted about.
            triage.whyHeldBack(stored);
            used = choice.apply(providers.current(stored.pipelineId()));
            var judged = judgeInTime(stored, used);
            judged.auditEntries().forEach(Runnable::run);
            verdict = judged.verdict();
            heldBack = triage.whyHeldBack(stored);
        } catch (RuntimeException e) {
            // The bus sets the event aside, so without this entry the chain would simply stop. Logged
            // first, in case the audit store is what failed.
            log.warn("Could not judge the meeting [chain {}]", stored.chainId(), e);
            try {
                audit.judgingFailed(stored, reason(e));
            } catch (RuntimeException unsaved) {
                e.addSuppressed(unsaved); // Why the judging failed is what a person needs to see.
            }
            throw e;
        }
        // First, so that a meeting cut off twice while posting comments still has its proposals.
        var unpublished = new ArrayList<RuntimeException>();
        verdict.propose().forEach(action -> publish(proposed(stored, action, null), action, unpublished));
        for (var action : verdict.apply()) {
            // Asked just before each comment, because a person can say no while the meeting is judged again.
            if (triage.turnedDown(stored, action)) {
                audit.notPostedAgain(stored, action);
                publish(proposed(stored, action, null), action, unpublished);
            } else {
                var event =
                        heldBack != null ? proposed(stored, action, heldBack) : apply(stored, action, used.workItems());
                if (event instanceof ActionProposed proposal) {
                    heldBack = proposal.heldBack(); // Switched on since, so it holds for the rest too.
                }
                publish(event, action, unpublished);
            }
        }
        if (!unpublished.isEmpty()) {
            // Set aside, not counted as handled: a proposal may be lost. Judging the meeting again never
            // comments twice on one ticket, because the first comment is found there.
            throw new IllegalStateException(
                    unpublished.size() + " of the meeting's results could not be published", unpublished.getFirst());
        }
        triage.judged(stored);
    }

    /** What to do about a meeting: what goes ahead now, highest score first, and what waits for a person. */
    private record Verdict(List<Action> apply, List<Action> propose) {}

    /**
     * @param auditEntries what is written to the chain besides the verdict. Not written while judging,
     *                     so that a meeting given up on cannot add to its chain afterwards
     */
    private record Judged(Verdict verdict, List<Runnable> auditEntries) {}

    /** Judges on another thread, because a question already asked can outlast the limit by itself. */
    private Judged judgeInTime(KnowledgeStored stored, ProviderSet used) {
        var deadline = System.nanoTime() + judgingLimit.toNanos();
        try {
            // Interrupts the judging when it gives up.
            return JUDGING.invokeAny(
                    List.of(() -> judge(stored, used, deadline)), judgingLimit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw undecided(outOfTime());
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
    private Judged judge(KnowledgeStored stored, ProviderSet used, long deadline) {
        var decision = ProviderSet.required(used.decision(), "CKA_PROVIDER_DECISION");
        var workItems = ProviderSet.required(used.workItems(), "CKA_PROVIDER_WORKITEM");
        var limits = thresholds.apply(stored.pipelineId());
        var tickets = workItems.candidatePool();
        try {
            return judge(stored, decision, limits, tickets, deadline);
        } catch (RuntimeException e) {
            throw undecided(e);
        }
    }

    /** Says that the decision provider is what failed, which is when another one could do it instead (T17). */
    private static DecisionFailedException undecided(RuntimeException e) {
        return new DecisionFailedException(reason(e), e);
    }

    private Judged judge(
            KnowledgeStored stored,
            DecisionProvider decision,
            Thresholds limits,
            List<WorkItem> tickets,
            long deadline) {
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
                requestedChange(decision, stored, requests, item, limits, deadline, entries)
                        .ifPresent(actions::add);
            } else {
                ignored.add(mention);
                if (!requests.isEmpty()) {
                    entries.add(() -> audit.requestNotProposed(stored, item.id(), "it scored below the mention floor"));
                }
            }
        }

        tickets.stream()
                .filter(WorkItem::closed)
                .filter(item -> sentences.stream().anyMatch(said -> triggerPhrase.isSaidWith(item.id(), said)))
                .forEach(
                        item -> entries.add(() -> audit.requestNotProposed(stored, item.id(), "it is already closed")));
        notListed.forEach(mention -> {
            entries.add(() -> audit.mentionUnmatched(stored, mention, limits.mentionFloor()));
            entries.add(() -> triage.mentionUnmatched(stored, mention, limits.mentionFloor()));
        });
        ignored.stream()
                .max(Comparator.comparingDouble(Mention::confidence))
                .ifPresent(closest -> entries.add(
                        () -> audit.mentionsIgnored(stored, ignored.size(), closest, limits.mentionFloor())));
        // requestedChange records running out of time as one ticket's failure. It is the meeting's.
        requireTimeLeft(deadline);
        return new Judged(cap(stored, actions, entries), entries);
    }

    /**
     * Checks 1, 3 and 4, then the limit on automatic comments. The limit is on attempts: one that
     * fails still uses its place, because it may have been posted before the error.
     */
    private Verdict cap(KnowledgeStored stored, List<Action> actions, List<Runnable> entries) {
        // Only comments, while no other type is automatic.
        var automatic = actions.stream()
                .filter(action -> action.confidence() >= action.threshold()
                        && action.type().automatic())
                .sorted(Comparator.comparingDouble(Action::confidence).reversed())
                .toList();
        var apply = automatic.stream().limit(Math.max(0, maxAutomaticComments)).toList();
        if (apply.size() < automatic.size()) {
            entries.add(() -> audit.commentsHeldBack(stored, automatic.size() - apply.size(), apply.size()));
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
                    + " tickets it was not asked about, and left out " + missing);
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
            DecisionProvider decision,
            KnowledgeStored stored,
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
                entries.add(() -> audit.requestNotProposed(stored, item.id(), "no change CKA can make was asked for"));
            }
            return change;
        } catch (RuntimeException e) {
            log.warn("Could not judge the request about {} [chain {}]", item.id(), stored.chainId(), e);
            entries.add(() -> audit.requestNotProposed(stored, item.id(), reason(e)));
            return Optional.empty();
        }
    }

    /** For a person to decide on, unless this meeting already has one: then the row that is there stays. */
    private static PipelineEvent proposed(KnowledgeStored stored, Action action, @Nullable String heldBack) {
        return ActionProposed.builder()
                .pipelineId(stored.pipelineId())
                .chainId(stored.chainId())
                .action(action)
                .heldBack(heldBack)
                .build();
    }

    /** Does it, and says how that went. */
    private PipelineEvent apply(KnowledgeStored stored, Action action, WorkItemProvider workItems) {
        try {
            switch (action.type()) {
                case COMMENT ->
                    workItems.comment(
                            action.workItemId(),
                            comments.comment(stored.chainId(), stored.knowledge(), action.excerpt()));
                // Unreachable while CLOSE is not automatic.
                case CLOSE -> throw new IllegalStateException("closing without a person is not supported");
            }
        } catch (TrialGate.HeldBack e) {
            // Also if it is off again by now, because this comment was held back.
            triage.joinTrial(stored);
            return proposed(stored, action, e.getMessage());
        } catch (RuntimeException e) {
            if (Thread.currentThread().isInterrupted()) {
                // CKA is stopping, and the comment may have been posted. The bus gives the meeting out
                // again, which finds the comment if it is there.
                throw e;
            }
            log.warn("Could not apply {} on {} [chain {}]", action.type(), action.workItemId(), stored.chainId(), e);
            return ActionFailed.builder()
                    .pipelineId(stored.pipelineId())
                    .chainId(stored.chainId())
                    .action(action)
                    .error(reason(e))
                    .build();
        }
        return ActionApplied.builder()
                .pipelineId(stored.pipelineId())
                .chainId(stored.chainId())
                .action(action)
                .build();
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
