package com.cka.demo;

import com.cka.config.PipelineConfiguration;
import com.cka.provider.PipelineProviders;
import com.cka.provider.workitem.GitHubWorkItemProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Puts the demo's GitHub issues back to their starting state (T19). It compares them with the seed
 * file and changes only what differs, so running it on an empty repository creates them, and
 * running it again after a failure carries on.
 *
 * <p>It exists only in demo mode.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "cka.demo.mode", havingValue = "true")
public class DemoReset {

    private final PipelineProviders providers;
    private final String databaseUrl;
    private final String vault;

    /** GitHub asks for a second between writes, and refuses more than 80 in a minute. */
    long pauseAfterWriteMillis = 1000;

    DemoReset(
            PipelineProviders providers,
            @Value("${spring.datasource.url}") String databaseUrl,
            @Value("${cka.vault.path}") String vault) {
        this.providers = providers;
        this.databaseUrl = databaseUrl;
        this.vault = vault;
    }

    /**
     * Synchronized because two at once on an empty repository would each create an issue 1, and the
     * numbers could not be repaired.
     *
     * @param repository the repository the person means to reset, as owner/name
     * @throws IllegalStateException if a check fails, or GitHub does not do what it was asked
     */
    public synchronized void reset(String repository) {
        // Asked once, because the providers can change while CKA runs: the one checked is the one written to.
        if (!(providers.current(PipelineConfiguration.PIPELINE_ID).workItems()
                instanceof GitHubWorkItemProvider github)) {
            throw new IllegalStateException(
                    "Demo reset refused, and nothing was changed: CKA_PROVIDER_WORKITEM is not github.");
        }
        var demo = DemoRepository.afterEveryCheck(github, pauseAfterWriteMillis, repository, databaseUrl, vault);
        SeedIssue.all().forEach(demo::restore);
        demo.deleteCkasComments();
        log.info("The demo issues in {} are back to their starting state", repository);
    }
}
