package com.cka.demo;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.provider.workitem.GitHubWorkItemProvider;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;

/**
 * Seeds or resets a real repository, which uses up its issue numbers for good. Until T19's button
 * exists this is also how the demo repository gets its issues. Skipped unless both variables are
 * set, and only a repository whose name starts with {@code cka-demo} is accepted. The steps are in {@code docs/delivery/walkthroughs/T19.md}.
 */
@DisplayName("Against a real repository (opt-in)")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_DEMO_TOKEN", matches = ".+")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_DEMO_REPOSITORY", matches = ".+/cka-demo.*")
class DemoLiveTest {

    private static final String API = "https://api.github.com";

    @Test
    @DisplayName("Puts the repository's issues in their starting state")
    void putsTheIssuesInTheirStartingState() {
        var token = System.getenv("CKA_LIVE_DEMO_TOKEN");
        var repository = System.getenv("CKA_LIVE_DEMO_REPOSITORY");
        // The first three checks are met by construction here, so GitHub's two are the ones that count.
        // Nothing opens the database or the vault.
        new DemoReset(
                        new GitHubWorkItemProvider(API, repository, token),
                        "jdbc:sqlite:../data/demo/cka.db",
                        "../data/demo/vault")
                .reset(repository);

        // Read without the code under test, so it is not marking its own work.
        List<Map<String, Object>> issues = RestClient.create(API)
                .get()
                .uri("/repos/" + repository + "/issues?state=all&direction=asc&per_page=100")
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        assertThat(issues)
                .extracting(issue -> issue.get("number") + " " + issue.get("title") + " " + issue.get("state"))
                .containsExactlyElementsOf(SeedIssue.all().stream()
                        .map(seed -> seed.number() + " " + seed.title() + " " + seed.state())
                        .toList());
    }
}
