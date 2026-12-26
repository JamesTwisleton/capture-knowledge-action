package com.cka.pipeline;

import com.cka.core.AuditStep;
import com.cka.core.Decider;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.ProviderHealth;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.questions.OtherQuestionProvider.Other;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.eventbus.FailedEvent;
import com.cka.provider.eventbus.FailedEvents;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionOperations;

/**
 * What a person does with a step CKA could not finish: retry it, send it to another provider, or dismiss it
 * (T17). The step is given its own event again, from the database. Nothing is published again, so the steps
 * that worked are not repeated.
 */
@Slf4j
@RequiredArgsConstructor
public class FailedSteps {

    private static final String JUDGING = "action";

    static final String INTERRUPTED = "CKA stopped while trying this again";

    /** What a step leaves in the meeting's chain once it has handed on its result. */
    private static final Map<String, AuditStep> LEAVES =
            Map.of("summarise", AuditStep.CONTENT_SUMMARISED, "knowledge", AuditStep.KNOWLEDGE_STORED);

    private final String pipelineId;
    private final FailedEvents failed;

    /** {@code null} when none is configured, and then nothing can be decided. */
    private final AuditStore entries;

    /** Writes to the same store, and is {@code null} with it. */
    private final AuditTrail audit;

    private final TransactionOperations transaction;

    /** Where a retry runs, because judging a meeting takes minutes and a click cannot wait for that. */
    private final Executor worker;

    private final Map<String, Consumer<PipelineEvent>> steps = new ConcurrentHashMap<>();
    private volatile EventBus bus;
    private volatile Other other = new Other(null, null, "No decision provider is set up");
    private volatile BiConsumer<KnowledgeStored, DecisionProvider> judge;

    /** What does the judging when a person switches provider. */
    public void judgeWith(BiConsumer<KnowledgeStored, DecisionProvider> judge) {
        this.judge = judge;
    }

    /** The provider that "switch provider" offers now. */
    public void useInstead(Other other) {
        this.other = other;
    }

    /** The same bus, except that what subscribes to it can be retried here. */
    public EventBus remembering(EventBus real) {
        bus = real;
        return new EventBus() {
            @Override
            public void publish(PipelineEvent event) {
                real.publish(event);
            }

            @Override
            public <E extends PipelineEvent> void subscribe(String name, Class<E> type, Consumer<? super E> handler) {
                steps.put(name, event -> handler.accept(type.cast(event)));
                real.subscribe(name, type, handler);
            }

            @Override
            public ProviderHealth checkHealth() {
                return real.checkHealth();
            }
        };
    }

    /** Those waiting for a person and those being tried again, newest first. */
    public List<FailedStep> open() {
        return failed.open(pipelineId).stream().map(this::shown).toList();
    }

    /**
     * The source IDs of meetings with a failed step still to be retried or dismissed, if it is the summary, the
     * note, or recording what happened.
     */
    public Set<String> unfinishedMeetings() {
        return failed.open(pipelineId).stream()
                .filter(step -> LEAVES.containsKey(step.subscriber()) || "triage".equals(step.subscriber()))
                .filter(step -> step.sourceId() != null)
                .map(FailedEvent::sourceId)
                .collect(Collectors.toSet());
    }

    /** Has a failed step done again. @return it as it now stands, unchanged if somebody was quicker */
    public FailedStep retry(long id, String person) {
        return retry(id, Decider.human(person));
    }

    /** An assistant may have a meeting judged again, and no other step (T18). */
    public FailedStep retry(long id, Decider by) {
        var step = find(id, by);
        if (by.isAssistant() && !step.subscriber().equals(JUDGING)) {
            throw new Refused(
                    Refused.Why.NEEDS_A_PERSON,
                    "An assistant may only have a meeting judged again. A person has to retry this step in CKA");
        }
        return again(step, steps.get(step.subscriber()), by, null);
    }

    /**
     * As {@link #retry}, by the other provider and only this once: the setting stays as it is. Only for a
     * person who is signed in, never for an assistant (T18).
     */
    public FailedStep switchProvider(long id, String person) {
        var step = find(id);
        var using = other; // Once: it can change, and the audit trail has to name the one that judges.
        var shown = shown(step, using);
        if (shown.switchTo() == null) {
            throw new Refused(Refused.Why.CONFLICT, shown.whyNotSwitch());
        }
        return again(
                step,
                event -> judge.accept((KnowledgeStored) event, using.provider()),
                Decider.human(person),
                shown.switchTo());
    }

    /**
     * Gives a failed step up, for good: that meeting is then never judged, or gets no note. Only for a person who is
     * signed in, never for an assistant (T18). @return as for {@link #retry}
     */
    public FailedStep dismiss(long id, String person) {
        requireAudit();
        transaction.executeWithoutResult(_ -> {
            var step = find(id);
            // One that cannot be read belongs to no meeting CKA knows, so there is no chain to write to.
            if (failed.dismiss(id) && step.chainId() != null) {
                audit.stepDismissed(pipelineId, step, Decider.human(person));
            }
        });
        return shown(find(id));
    }

    /** For startup, before a request can arrive. */
    public void failInterrupted() {
        failed.failInterrupted(INTERRUPTED);
    }

    /** A retry left running could save nothing: the database closes next. */
    public void stop() {
        if (worker instanceof ExecutorService running) {
            running.shutdownNow();
        }
    }

    private FailedStep again(FailedEvent step, Consumer<PipelineEvent> handler, Decider by, String provider) {
        requireAudit();
        if (step.state() != FailedEvent.State.FAILED) {
            return shown(step);
        }
        var event = failed.event(step.id())
                .orElseThrow(() -> new Refused(
                        Refused.Why.CONFLICT, "CKA cannot read what this step was given, so it can only be dismissed"));
        if (handler == null) {
            throw new Refused(Refused.Why.NOT_CONFIGURED, "The provider that does this step is switched off");
        }
        var claimed = transaction.execute(_ -> {
            if (!failed.claim(step.id())) {
                return false;
            }
            audit.stepRetried(event, step.subscriber(), provider, by);
            return true;
        });
        if (claimed) {
            worker.execute(() -> run(step, event, handler));
        }
        return shown(find(step.id()));
    }

    private void run(FailedEvent step, PipelineEvent event, Consumer<PipelineEvent> handler) {
        try {
            var unsent = failed.unsent(step.id());
            if (unsent.isPresent()) {
                // Whoever received it the first time ignores it now.
                bus.publish(unsent.get());
            } else if (!handedOn(step)) {
                handler.accept(event);
            }
        } catch (Throwable e) {
            log.warn("The {} step failed again [chain {}]", step.subscriber(), step.chainId(), e);
            failed.failedAgain(step.id(), e);
            return;
        }
        failed.done(step.id());
    }

    /** CKA can stop, twice, just after a step had handed on its result. */
    private boolean handedOn(FailedEvent step) {
        var leaves = LEAVES.get(step.subscriber());
        return leaves != null && entries.chain(step.chainId()).stream().anyMatch(entry -> entry.step() == leaves);
    }

    private FailedStep shown(FailedEvent step) {
        return shown(step, other);
    }

    private FailedStep shown(FailedEvent step, Other other) {
        var whyNot = !step.subscriber().equals(JUDGING)
                ? "CKA has no other provider for this step"
                : !step.decisionFailed()
                        ? "Another decision provider would not help: that is not what failed"
                        : judge == null
                                ? "CKA is not looking for tickets: a provider for that is missing"
                                : other.whyNot();
        return new FailedStep(
                step.id(),
                step.chainId(),
                step.title(),
                step.subscriber(),
                step.error(),
                step.failedAt(),
                step.state(),
                whyNot == null ? other.name() : null,
                whyNot);
    }

    /** One that cannot be read may be another pipeline's, so an assistant is not told of it. */
    private FailedEvent find(long id, Decider by) {
        var step = find(id);
        if (by.isAssistant() && step.chainId() == null) {
            throw unknown(id);
        }
        return step;
    }

    private FailedEvent find(long id) {
        return failed.find(pipelineId, id).orElseThrow(() -> unknown(id));
    }

    private static Refused unknown(long id) {
        return new Refused(Refused.Why.UNKNOWN, "There is no failed step " + id);
    }

    private void requireAudit() {
        if (audit == null) {
            throw new Refused(Refused.Why.NOT_CONFIGURED, "Nothing can be decided while CKA_PROVIDER_AUDIT is none");
        }
    }
}
