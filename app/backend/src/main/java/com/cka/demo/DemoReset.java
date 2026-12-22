package com.cka.demo;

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

    private final GitHubWorkItemProvider github;
    private final String databaseUrl;
    private final String vault;
    private final long pauseAfterWriteMillis;

    /** @param pauseAfterWriteMillis GitHub asks for a second between writes, and refuses 80 in a minute */
    DemoReset(
            GitHubWorkItemProvider github,
            @Value("${spring.datasource.url}") String databaseUrl,
            @Value("${cka.vault.path}") String vault,
            @Value("1000") long pauseAfterWriteMillis) {
        this.github = github;
        this.databaseUrl = databaseUrl;
        this.vault = vault;
        this.pauseAfterWriteMillis = pauseAfterWriteMillis;
    }

    /**
     * Synchronized because two at once on an empty repository would each create an issue 1, and the
     * numbers could not be repaired.
     *
     * @param repository the repository the person means to reset, as owner/name
     * @throws IllegalStateException if a check fails, or GitHub gives an issue the wrong number
     */
    public synchronized void reset(String repository) {
        var demo = DemoRepository.afterEveryCheck(github, pauseAfterWriteMillis, repository, databaseUrl, vault);
        SeedIssue.all().forEach(demo::restore);
        demo.deleteCkasComments();
        log.info("The demo issues in {} are back to their starting state", repository);
    }
}
