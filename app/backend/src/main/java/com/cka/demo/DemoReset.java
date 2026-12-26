package com.cka.demo;

import static com.cka.config.PipelineConfiguration.PIPELINE_ID;

import com.cka.core.Provenance;
import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.FolderWatcher;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.eventbus.FailedEvent;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.eventbus.RabbitEventBus;
import com.cka.provider.knowledge.MarkdownVaultKnowledgeProvider;
import com.cka.provider.triage.TrialStore;
import com.cka.provider.workitem.GitHubWorkItemProvider;
import java.time.Clock;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Puts the demo back to its starting state (T19): its GitHub issues first, then its own database and
 * vault. If GitHub fails, local data is kept and a second press carries on.
 *
 * <p>It exists only in demo mode.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "cka.demo.mode", havingValue = "true")
@RequiredArgsConstructor
public class DemoReset {

    private final PipelineProviders providers;
    private final JdbcOperations jdbc;
    private final TransactionOperations transaction;
    private final AuditStore audit;
    private final FailedEvents failed;
    private final ObjectProvider<FolderWatcher> watcher;
    private final ObjectProvider<RabbitEventBus> bus;
    private final Clock clock;
    private final TrialStore trial;

    @Value("${cka.vault.path}")
    String vault;

    /** GitHub asks for a second between writes, and refuses more than 80 in a minute. */
    long pauseAfterWriteMillis = 1000;

    /**
     * Synchronized because two at once on an empty repository would each create an issue 1, and the
     * numbers could not be repaired.
     *
     * @param repository the repository the person means to reset, as owner/name
     * @throws IllegalStateException if a check fails, or GitHub does not do what it was asked
     */
    public synchronized void reset(String repository) {
        var mode = trial.mode();
        if (mode.on()) {
            throw new IllegalStateException(
                    "Demo reset refused, and nothing was changed. " + mode.why() + ". Switch it off first.");
        }
        // Asked once, because the providers can change while CKA runs: the one checked is the one written to.
        var using = providers.current(PIPELINE_ID);
        if (!(using.workItems() instanceof GitHubWorkItemProvider github)) {
            throw new IllegalStateException(
                    "Demo reset refused, and nothing was changed: CKA_PROVIDER_WORKITEM is not github.");
        }
        // Any other would be given the invented notes outside the vault that is emptied here.
        if (!(using.knowledge() instanceof MarkdownVaultKnowledgeProvider knowledge)) {
            throw new IllegalStateException(
                    "Demo reset refused, and nothing was changed: CKA_PROVIDER_KNOWLEDGE is not markdown-vault.");
        }
        var decision = ProviderSet.required(using.decision(), "CKA_PROVIDER_DECISION");
        refuseWhileBusy();
        DemoData.afterEveryCheck(jdbc, vault);
        var issues = DemoRepository.afterEveryCheck(github, pauseAfterWriteMillis, repository);
        var scoredBy = whoScores(decision);

        issues.reset();

        // Checked again, because GitHub can take minutes.
        refuseWhileBusy();
        transaction.executeWithoutResult(_ -> {
            DemoData.afterEveryCheck(jdbc, vault).wipe();
            new DemoHistory(jdbc, audit, knowledge, scoredBy).seed(clock.instant());
        });
        log.info("The demo is back to its starting state, and so are the issues in {}", repository);
    }

    /** Or CKA would capture the recording again at once, and pay for another summary. */
    private void refuseWhileBusy() {
        List<String> inFolder;
        try {
            inFolder = watcher.stream().flatMap(w -> w.titles().stream()).toList();
        } catch (RuntimeException e) {
            throw busy("CKA cannot read the watched folder, so a recording may still be in it");
        }
        if (!inFolder.isEmpty()) {
            throw busy("move " + String.join(", ", inFolder) + " out of the watched folder first");
        }
        boolean working;
        try {
            working = bus.stream().anyMatch(RabbitEventBus::isBusy);
        } catch (AmqpException e) {
            throw busy("RabbitMQ does not answer, so CKA may still be working on a meeting");
        }
        if (working || failed.open(PIPELINE_ID).stream().anyMatch(step -> step.state() == FailedEvent.State.RETRYING)) {
            throw busy("CKA is still working on a meeting. Try again when it has finished");
        }
    }

    private static IllegalStateException busy(String what) {
        return new IllegalStateException("Demo reset refused, and no notes or history were deleted: " + what + ".");
    }

    /** Only an answer says which model gives it, so this asks one small question. */
    private static Provenance whoScores(DecisionProvider decision) {
        var ticket = WorkItem.builder()
                .id("1")
                .title("Book a place on a workshop")
                .type(WorkItemType.OTHER)
                .providerTypeName("Issue")
                .build();
        return decision.scoreMentions("Can people book the workshop yet?", List.of(ticket))
                .scoredBy();
    }
}
