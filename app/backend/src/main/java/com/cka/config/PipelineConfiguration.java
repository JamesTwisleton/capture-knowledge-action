package com.cka.config;

import com.cka.pipeline.ActionStage;
import com.cka.pipeline.AuditTrail;
import com.cka.pipeline.CaptureStage;
import com.cka.pipeline.FailedSteps;
import com.cka.pipeline.KnowledgeStage;
import com.cka.pipeline.RecaptureDeletedNotes;
import com.cka.pipeline.SummariseStage;
import com.cka.pipeline.TriageRecorder;
import com.cka.pipeline.TriggerPhrase;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.QuestionDecisionProvider;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.decision.questions.OtherQuestionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.eventbus.FailedQueueReader;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;

/**
 * Where the pipeline is assembled: which provider bean each stage gets, and when the stages
 * start listening. The stages themselves are plain classes with constructor dependencies and no
 * Spring annotations — deliberately, and it is what lets {@code PipelineWiringTest} build the
 * whole chain out of mocks with no container at all.
 *
 * <p>Four stages, and two sinks that record what they publish: the audit trail and the triage recorder.
 */
@Slf4j
@Configuration
class PipelineConfiguration {

    /** The only pipeline there is. T30 part 2 replaces this. */
    static final String PIPELINE_ID = "default";

    /** Inside RabbitMQ's 30 minutes, which it checks once a minute, leaving a few to post comments. */
    private static final Duration JUDGING_LIMIT = Duration.ofMinutes(25);

    /** Whether deleting a page asks for its meeting again — see application.yaml for why. */
    @Value("${cka.capture.recapture-deleted-notes}")
    private boolean recaptureDeletedNotes;

    /** How often the store is compared against what was captured. */
    @Value("${cka.capture.poll-interval}")
    private Duration reconcileInterval;

    /** What makes a spoken instruction deliberate (PRD 7.4). */
    @Value("${cka.decision.trigger-phrase}")
    private String triggerPhrase;

    /** Past this many, one meeting's comments wait for a person. */
    @Value("${cka.decision.max-automatic-comments}")
    private int maxAutomaticComments;

    /**
     * Stages are built and started here, on {@link ApplicationReadyEvent}, rather than declared
     * as beans conditional on their providers.
     *
     * <p>The obvious shape — a {@code @Bean} carrying {@code @ConditionalOnBean(LlmProvider.class)}
     * — is quietly unreliable. {@code @ConditionalOnBean} is evaluated while configuration classes
     * are processed, so its answer depends on whether the bean it asks about has been registered
     * yet; Spring's own documentation limits it to auto-configuration for exactly that reason.
     * Both this class and the providers are found by scanning, so "is there an LLM provider?"
     * would be answered in whatever order the scan happens to produce. Asking once every bean
     * definition exists gets one answer instead — which an {@link ObjectProvider} read inside
     * the listener does, and so would a plain {@code Optional} parameter; what matters is only
     * that the question is not asked while configuration classes are still being processed.
     *
     * <p>Nothing to start is a supported way to run: with {@code CKA_PROVIDER_LLM=none} the
     * capture and knowledge halves still work, and the log says why summarising is off rather
     * than leaving someone to infer it from silence.
     *
     * <p><strong>A broker that is not there stops the backend starting, and should.</strong>
     * {@code EventBus.subscribe} declares its queue before attaching a listener, so a failure
     * here leaves a stage that never subscribed, and nothing tries again. Catching this would
     * leave a backend that is up, reports healthy, and silently drops every captured recording;
     * letting it fail lets Compose restart until the broker answers, which is what its healthcheck
     * ordering is already for. A connection lost later is different: the bus declares its queues
     * again and listens on. This is the one place the "an unreachable dependency must not take the
     * backend down" rule does not apply, because here the degraded state cannot recover.
     */
    @Bean
    ApplicationListener<ApplicationReadyEvent> pipelineStarter(
            ObjectProvider<ContentListener> contentListener,
            CapturedItems capturedItems,
            ObjectProvider<LlmProvider> llmProvider,
            ObjectProvider<KnowledgeProvider> knowledgeProvider,
            ObjectProvider<DecisionProvider> decisionProvider,
            ObjectProvider<WorkItemProvider> workItemProvider,
            ObjectProvider<AuditStore> auditStore,
            SqlThresholds thresholds,
            CommentPolicy comments,
            TriageStore triageStore,
            Clock clock,
            FailedSteps failedSteps,
            ObjectProvider<OtherQuestionProvider> otherProvider,
            ObjectProvider<FailedQueueReader> failedQueue,
            ObjectProvider<EventBus> eventBus) {
        return ready -> {
            var realBus = eventBus.getIfAvailable();
            if (realBus == null) {
                // Said once rather than per stage: with no bus nothing can start, and repeating
                // that for each stage adds nothing a reader does not already have.
                log.info("No pipeline stages started: no event bus (cka.provider.eventbus)");
                return;
            }
            var bus = failedSteps.remembering(realBus);
            // Before every stage, so that it is listening when they publish.
            var auditing = auditStore.getIfAvailable();
            var audit = auditing == null ? null : new AuditTrail(auditing, bus, clock);
            if (audit == null) {
                log.info("Audit trail not started: no provider (cka.provider.audit)");
            } else {
                audit.start();
                log.info("Audit trail listening");
            }
            var triage = new TriageRecorder(triageStore, bus);
            triage.start();
            // Last stage first, and Capture last. It starts handing meetings on at once, and one
            // published before the next stage has ever listened goes to nobody. Each stage is still
            // independent of the others: a vault with no capture configured stores whatever
            // reaches the bus, which is how half a pipeline can be run on its own.
            startActions(
                    decisionProvider.getIfAvailable(),
                    workItemProvider.getIfAvailable(),
                    audit,
                    triage,
                    comments,
                    thresholds,
                    bus,
                    failedSteps,
                    otherProvider.getIfAvailable());
            start(
                    "Knowledge",
                    knowledgeProvider,
                    "cka.provider.knowledge",
                    vault -> new KnowledgeStage(vault, bus).start());
            start("Summarise", llmProvider, "cka.provider.llm", llm -> new SummariseStage(llm, bus).start());
            start(
                    "Capture",
                    contentListener,
                    "cka.provider.capture",
                    listener -> new CaptureStage(PIPELINE_ID, listener, bus).start());

            failedQueue.ifAvailable(FailedQueueReader::start);

            // Needs both halves, and is off if either is absent: there is nothing to reconcile
            // without something that captures and something that stores.
            var capturing = contentListener.getIfAvailable() != null;
            var store = knowledgeProvider.getIfAvailable();
            if (capturing && store != null) {
                var reconciler = new RecaptureDeletedNotes(
                        PIPELINE_ID, capturedItems, store, reconcileInterval, recaptureDeletedNotes);
                reconciler.start();
                // Tied to this context's close, because the reconciler is not a bean and so has
                // no lifecycle of its own. Without it, DevTools closing a context on a class
                // change leaves the old thread polling a connection pool that has shut down —
                // one warning an interval, forever, and another thread on the next change.
                //
                // An anonymous class rather than a lambda: Spring reads the event type from the
                // class's generic signature, which a lambda erases, and would then call it for
                // every event the context publishes.
                ready.getApplicationContext().addApplicationListener(new ApplicationListener<ContextClosedEvent>() {
                    @Override
                    public void onApplicationEvent(ContextClosedEvent closed) {
                        reconciler.stop();
                    }
                });
            }
        };
    }

    /**
     * Starts one stage if the provider it calls exists, and names the property that would supply
     * it if not. Stages are independent: a vault with no LLM configured still stores whatever
     * reaches the bus, which is what lets half the pipeline be run and demonstrated on its own.
     */
    private <P> void start(String stage, ObjectProvider<P> provider, String property, Consumer<P> wire) {
        var found = provider.getIfAvailable();
        if (found == null) {
            log.info("{} stage not started: no provider ({})", stage, property);
            return;
        }
        wire.accept(found);
        log.info("{} stage listening", stage);
    }

    /** The Action stage needs three providers, so it names every one that is missing. */
    private void startActions(
            DecisionProvider decision,
            WorkItemProvider workItems,
            AuditTrail audit,
            TriageRecorder triage,
            CommentPolicy comments,
            SqlThresholds thresholds,
            EventBus bus,
            FailedSteps failedSteps,
            OtherQuestionProvider otherProvider) {
        var missing = new ArrayList<String>();
        if (decision == null) {
            missing.add("cka.provider.decision");
        }
        if (workItems == null) {
            missing.add("cka.provider.workitem");
        }
        if (audit == null) {
            missing.add("cka.provider.audit");
        }
        if (!missing.isEmpty()) {
            log.info("Action stage not started: no provider ({})", String.join(", ", missing));
            return;
        }
        var phrase = new TriggerPhrase(triggerPhrase);
        Function<DecisionProvider, ActionStage> judging = judge -> new ActionStage(
                judge,
                workItems,
                comments,
                () -> thresholds.current(PIPELINE_ID),
                maxAutomaticComments,
                JUDGING_LIMIT,
                phrase,
                bus,
                audit,
                triage);
        judging.apply(decision).start();
        if (otherProvider != null) {
            var other = otherProvider.find();
            // Never started: it judges only the meetings a person sends it.
            failedSteps.judgeInstead(new FailedSteps.Judge(
                    other.name(),
                    other.whyNot(),
                    other.name() == null
                            ? null
                            : judging.apply(new QuestionDecisionProvider(other.provider()))::handle));
        }
        log.info("Action stage listening");
        if (!phrase.isSet()) {
            log.info("No change will ever be proposed, only comments: no trigger phrase (CKA_TRIGGER_PHRASE)");
        }
    }
}
