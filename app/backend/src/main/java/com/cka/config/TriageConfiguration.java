package com.cka.config;

import com.cka.pipeline.AuditTrail;
import com.cka.pipeline.TriageService;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import java.time.Clock;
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
            ObjectProvider<EventBus> bus,
            ObjectProvider<WorkItemProvider> workItems,
            CommentPolicy comments,
            Clock clock,
            TransactionOperations transaction) {
        var auditing = auditStore.getIfAvailable();
        return new TriageService(
                PipelineConfiguration.PIPELINE_ID,
                triage,
                // Not started: this one only writes the entries a person's decision needs.
                auditing == null ? null : new AuditTrail(auditing, bus.getIfAvailable(), clock),
                workItems.getIfAvailable(),
                comments,
                transaction);
    }
}
