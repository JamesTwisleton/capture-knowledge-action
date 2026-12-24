package com.cka.config;

import com.cka.pipeline.AuditTrail;
import com.cka.pipeline.FailedSteps;
import com.cka.pipeline.TriageService;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import java.time.Clock;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionOperations;

/** Deciding needs no event bus, so the service is a bean and not one of the pipeline's stages. */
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
            ObjectProvider<WorkItemProvider> workItems,
            CommentPolicy comments,
            Clock clock,
            TransactionOperations transaction) {
        var auditing = auditStore.getIfAvailable();
        return new TriageService(
                PipelineConfiguration.PIPELINE_ID,
                triage,
                // Never started, so it needs no bus: it only writes the entries a decision needs.
                auditing == null ? null : new AuditTrail(auditing, null, clock),
                workItems.getIfAvailable(),
                comments,
                transaction);
    }

    /** Retries run one at a time, so that "retry all" does not put every meeting to a model at once. */
    @Bean(initMethod = "failInterrupted")
    FailedSteps failedSteps(
            FailedEvents failed,
            ObjectProvider<AuditStore> auditStore,
            Clock clock,
            TransactionOperations transaction) {
        var auditing = auditStore.getIfAvailable();
        return new FailedSteps(
                PipelineConfiguration.PIPELINE_ID,
                failed,
                auditing,
                auditing == null ? null : new AuditTrail(auditing, null, clock),
                transaction,
                Executors.newSingleThreadExecutor(
                        Thread.ofPlatform().name("retry").daemon().factory()));
    }
}
