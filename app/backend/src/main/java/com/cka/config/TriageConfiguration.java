package com.cka.config;

import com.cka.pipeline.AuditTrail;
import com.cka.pipeline.Calibration;
import com.cka.pipeline.CalibrationService;
import com.cka.pipeline.FailedSteps;
import com.cka.pipeline.Meetings;
import com.cka.pipeline.TriageService;
import com.cka.provider.PipelineProviders;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.Verdicts;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;

/** Deciding needs no event bus, so these services are beans and not stages of the pipeline. */
@Configuration
class TriageConfiguration {

    /**
     * Interrupted actions are failed while the bean is built, which is before the web server takes a
     * request. Later, one that somebody had just accepted would be failed with them.
     */
    @Bean(initMethod = "failInterrupted")
    TriageService triageService(
            TriageStore triage,
            ObjectProvider<AuditStore> auditStore,
            PipelineProviders providers,
            ConfigurationVersions versions,
            Clock clock,
            TransactionOperations transaction) {
        return new TriageService(
                PipelineConfiguration.PIPELINE_ID,
                triage,
                auditTrail(auditStore, clock),
                providers,
                (using, madeAt) -> versions.sameTracker(PipelineConfiguration.PIPELINE_ID, using.values(), madeAt),
                transaction);
    }

    /** Retries run one at a time, so that "retry all" does not put every meeting to a model at once. */
    @Bean(initMethod = "failInterrupted", destroyMethod = "stop")
    FailedSteps failedSteps(
            FailedEvents failed,
            ObjectProvider<AuditStore> auditStore,
            Clock clock,
            TransactionOperations transaction) {
        return new FailedSteps(
                PipelineConfiguration.PIPELINE_ID,
                failed,
                auditStore.getIfAvailable(),
                auditTrail(auditStore, clock),
                transaction,
                Executors.newSingleThreadExecutor(
                        Thread.ofPlatform().name("retry").daemon().factory()));
    }

    @Bean(initMethod = "failInterrupted", destroyMethod = "stop")
    ConfigurationProposals configurationProposals(
            LivePipeline pipeline,
            ConfigurationVersions versions,
            JdbcOperations jdbc,
            JsonMapper json,
            CapturedItems captured,
            ObjectProvider<AuditStore> auditStore,
            Clock clock,
            TransactionOperations transaction) {
        return new ConfigurationProposals(
                pipeline,
                versions,
                captured,
                jdbc,
                json,
                auditTrail(auditStore, clock),
                clock,
                transaction,
                Executors.newSingleThreadExecutor(
                        Thread.ofPlatform().name("settings").daemon().factory()),
                Duration.ofSeconds(30));
    }

    @Bean
    Meetings meetings(
            TriageStore triage,
            PipelineProviders providers,
            ObjectProvider<AuditStore> auditStore,
            CapturedItems captured,
            FailedSteps failed) {
        return new Meetings(
                PipelineConfiguration.PIPELINE_ID, triage, providers, auditStore.getIfAvailable(), captured, failed);
    }

    @Bean
    CalibrationService calibrationService(
            @Value("${cka.calibration.minimum-decisions}") int minimumDecisions,
            SqlThresholds thresholds,
            Verdicts verdicts,
            ObjectProvider<AuditStore> auditStore,
            Clock clock,
            TransactionOperations transaction) {
        return new CalibrationService(
                PipelineConfiguration.PIPELINE_ID,
                new Calibration(minimumDecisions, Calibration.DEFAULT_WINDOW),
                thresholds,
                verdicts,
                auditTrail(auditStore, clock),
                clock,
                transaction);
    }

    /** Never started, so it needs no bus: it only writes the entries a decision needs. */
    private static AuditTrail auditTrail(ObjectProvider<AuditStore> auditStore, Clock clock) {
        var store = auditStore.getIfAvailable();
        return store == null ? null : new AuditTrail(store, null, clock);
    }
}
