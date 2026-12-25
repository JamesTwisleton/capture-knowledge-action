package com.cka.config;

import com.cka.pipeline.ActionStage;
import com.cka.pipeline.AuditTrail;
import com.cka.pipeline.CaptureStage;
import com.cka.pipeline.FailedSteps;
import com.cka.pipeline.KnowledgeStage;
import com.cka.pipeline.MeetingRules;
import com.cka.pipeline.RecaptureDeletedNotes;
import com.cka.pipeline.SummariseStage;
import com.cka.pipeline.TriageRecorder;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.decision.questions.OtherQuestionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.eventbus.FailedQueueReader;
import com.cka.provider.triage.TriageStore;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;

/**
 * Where the pipeline is assembled: which providers the pipeline uses, and when the stages
 * start listening. The stages themselves are plain classes with constructor dependencies and no
 * Spring annotations — deliberately, and it is what lets {@code PipelineWiringTest} build the
 * whole chain out of mocks with no container at all.
 *
 * <p>Four stages, and two sinks that record what they publish: the audit trail and the triage recorder.
 */
@Slf4j
@Configuration
public class PipelineConfiguration {

    /** The only pipeline there is. T30 part 2 replaces this. */
    public static final String PIPELINE_ID = "default";

    /** Inside RabbitMQ's 30 minutes, which it checks once a minute, leaving a few to post comments. */
    private static final Duration JUDGING_LIMIT = Duration.ofMinutes(25);

    /** Whether deleting a page asks for its meeting again — see application.yaml for why. */
    @Value("${cka.capture.recapture-deleted-notes}")
    private boolean recaptureDeletedNotes;

    /** How often the store is compared against what was captured. */
    @Value("${cka.capture.poll-interval}")
    private Duration reconcileInterval;

    /**
     * Stages are built and started here, on {@link ApplicationReadyEvent}, rather than declared as beans.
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
            CapturedItems capturedItems,
            PipelineProviders providers,
            ObjectProvider<AuditStore> auditStore,
            SqlThresholds thresholds,
            TriageStore triageStore,
            Clock clock,
            FailedSteps failedSteps,
            ObjectProvider<OtherQuestionProvider> other,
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
            var listening = new HashSet<String>();
            Runnable startStages = () -> {
                var using = providers.current(PIPELINE_ID);
                startActions(listening, providers, using, audit, triage, thresholds, bus, failedSteps, other);
                start(
                        listening,
                        "Knowledge",
                        using.knowledge(),
                        "cka.provider.knowledge",
                        () -> new KnowledgeStage(providers, bus).start());
                start(
                        listening,
                        "Summarise",
                        using.llm(),
                        "cka.provider.llm",
                        () -> new SummariseStage(providers, bus).start());
            };
            var capture = new Capture(providers, bus, capturedItems);
            // One that had no provider when CKA started may have one later. None ever stops listening: the bus
            // cannot do that, so a meeting that reaches a step switched off since is set aside as failed. So is
            // one that reaches a step which began listening for a change that then failed.
            providers.onEachChange(startStages, capture::follow);
            // Tied to this context's close, because it is not a bean and so has no lifecycle of its own. Without
            // it, DevTools closing a context on a class change leaves the old threads polling a connection pool
            // that has shut down, and two more on the next change.
            //
            // An anonymous class rather than a lambda: Spring reads the event type from the class's generic
            // signature, which a lambda erases, and would then call it for every event the context publishes.
            ready.getApplicationContext().addApplicationListener(new ApplicationListener<ContextClosedEvent>() {
                @Override
                public void onApplicationEvent(ContextClosedEvent closed) {
                    capture.stop();
                }
            });

            failedQueue.ifAvailable(FailedQueueReader::start);
        };
    }

    /** What finds meetings, and what looks for deleted notes to find them again. */
    @RequiredArgsConstructor
    private class Capture {

        private final PipelineProviders providers;
        private final EventBus bus;
        private final CapturedItems captured;

        private ContentListener listening;
        private RecaptureDeletedNotes reconciler;
        private boolean stopped;

        /** Goes over to the listener in use now. The old one hands nothing more on. */
        synchronized void follow() {
            var next = providers.current(PIPELINE_ID).capture();
            if (stopped || next == listening) {
                if (next == null) {
                    log.info("Capture stage not started: no provider (cka.provider.capture)");
                }
                return;
            }
            if (listening != null) {
                listening.stop();
            }
            listening = next;
            if (next == null) {
                log.info("Capture has stopped (cka.provider.capture)");
                return;
            }
            new CaptureStage(PIPELINE_ID, next, bus).start();
            log.info("Capture stage listening");
            // There is nothing to reconcile without something that captures. A second kind of store must not
            // be chosen while CKA runs before T24 records which one holds each note: in a new store, every
            // note so far would look deleted.
            if (reconciler == null) {
                reconciler = new RecaptureDeletedNotes(
                        PIPELINE_ID,
                        captured,
                        () -> providers.current(PIPELINE_ID).knowledge(),
                        reconcileInterval,
                        recaptureDeletedNotes);
                reconciler.start();
            }
        }

        synchronized void stop() {
            stopped = true;
            if (listening != null) {
                listening.stop();
            }
            if (reconciler != null) {
                reconciler.stop();
            }
        }
    }

    /**
     * Starts one stage if the provider it calls exists, and names the property that would supply
     * it if not. Stages are independent: a vault with no LLM configured still stores whatever
     * reaches the bus, which is what lets half the pipeline be run and demonstrated on its own.
     */
    private void start(Set<String> listening, String stage, Object provider, String property, Runnable start) {
        if (listening.contains(stage)) {
            return;
        }
        if (provider == null) {
            log.info("{} stage not started: no provider ({})", stage, property);
            return;
        }
        start.run();
        listening.add(stage);
        log.info("{} stage listening", stage);
    }

    /** The Action stage needs three providers, so it names every one that is missing. */
    private void startActions(
            Set<String> listening,
            PipelineProviders providers,
            ProviderSet using,
            AuditTrail audit,
            TriageRecorder triage,
            SqlThresholds thresholds,
            EventBus bus,
            FailedSteps failedSteps,
            ObjectProvider<OtherQuestionProvider> other) {
        other.ifAvailable(questions -> failedSteps.useInstead(questions.find(using.settings())));
        if (listening.contains("Action")) {
            return;
        }
        var missing = new ArrayList<String>();
        if (using.decision() == null) {
            missing.add("cka.provider.decision");
        }
        if (using.workItems() == null) {
            missing.add("cka.provider.workitem");
        }
        if (audit == null) {
            missing.add("cka.provider.audit");
        }
        if (!missing.isEmpty()) {
            log.info("Action stage not started: no provider ({})", String.join(", ", missing));
            return;
        }
        var stage = new ActionStage(providers, thresholds::current, JUDGING_LIMIT, bus, audit, triage);
        stage.start();
        failedSteps.judgeWith(stage::handleWith);
        listening.add("Action");
        log.info("Action stage listening");
        if (!MeetingRules.from(using.settings()).triggerPhrase().isSet()) {
            log.info("No change will ever be proposed, only comments: no trigger phrase (CKA_TRIGGER_PHRASE)");
        }
    }
}
