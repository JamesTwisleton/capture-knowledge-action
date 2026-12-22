package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.WorkItem;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.web.client.RestClient;

/**
 * The same provider against GitHub itself, which is the only thing that can say
 * {@link FakeGitHub} is honest. Skipped unless both variables are set; the steps are in
 * {@code docs/delivery/walkthroughs/T13.md}. The repository is fixed, so it cannot write to any other.
 */
@DisplayName("Against the real cka-demo repository (opt-in)")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_GITHUB_TOKEN", matches = ".+")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_GITHUB_ISSUE", matches = "\\d+")
class GitHubLiveTest {

    private static final String API = "https://api.github.com";
    private static final String REPOSITORY = "JamesTwisleton/cka-demo";

    private final String token = System.getenv("CKA_LIVE_GITHUB_TOKEN");
    private final String issue = System.getenv("CKA_LIVE_GITHUB_ISSUE");

    @Test
    @DisplayName("Lists the issue, comments once when asked twice, and closes it")
    void listsCommentsOnceAndCloses() {
        var provider = new GitHubWorkItemProvider(API, REPOSITORY, token);
        var chainId = UUID.randomUUID();
        var text = "Synthetic comment from GitHubLiveTest.\n\n" + AutomaticComment.marker(chainId);

        assertThat(provider.checkHealth().up()).isTrue();
        assertThat(provider.candidatePool()).extracting(WorkItem::id).contains(issue);
        provider.comment(issue, text);
        provider.comment(issue, text);
        provider.close(issue);

        assertThat(read("/comments?per_page=100")).containsOnlyOnce(chainId.toString());
        assertThat(read("")).contains("\"state\":\"closed\"");
    }

    /** Read without the provider, so it is not marking its own work. */
    private String read(String path) {
        return RestClient.create(API)
                .get()
                .uri("/repos/" + REPOSITORY + "/issues/" + issue + path)
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(String.class);
    }
}
