package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.cka.core.WorkItem;
import com.cka.provider.triage.TrialStore;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.web.client.RestClient;

/**
 * The same provider against GitHub itself, which is the only thing that can say
 * {@link FakeGitHub} is honest. Skipped unless all three variables are set; the steps are in
 * {@code docs/delivery/walkthroughs/T13.md}. It comments on
 * the issue it is given and closes it, so point it at a throwaway repository. It
 * skips {@code cka-demo}, whose issue numbers T19 needs in order.
 */
@DisplayName("Against a real repository (opt-in)")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_GITHUB_TOKEN", matches = ".+")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_GITHUB_REPOSITORY", matches = "(?i)(?!.*/cka-demo$).+/.+")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_GITHUB_ISSUE", matches = "\\d+")
class GitHubLiveTest {

    private static final String API = "https://api.github.com";

    private final String repository = System.getenv("CKA_LIVE_GITHUB_REPOSITORY");
    private final String token = System.getenv("CKA_LIVE_GITHUB_TOKEN");
    private final String issue = System.getenv("CKA_LIVE_GITHUB_ISSUE");

    @Test
    @DisplayName("Lists the issue, comments once when asked twice, and closes it")
    void listsCommentsOnceAndCloses() {
        var provider = new GitHubWorkItemProvider(API, repository, token, new TrialGate(mock(TrialStore.class)));
        var meeting = "GitHubLiveTest " + UUID.randomUUID();
        var comment = GitHubCommentTest.comment(meeting, "@octocat `synthetic` -->");

        assertThat(provider.checkHealth().up()).isTrue();
        assertThat(provider.candidatePool()).extracting(WorkItem::id).contains(issue);
        provider.comment(issue, comment);
        provider.comment(issue, comment);
        provider.close(issue, false);

        assertThat(read("/comments?per_page=100")).containsOnlyOnce(meeting);
        assertThat(read("")).contains("\"state\":\"closed\"");
    }

    /** Read without the provider, so it is not marking its own work. */
    private String read(String path) {
        return RestClient.create(API)
                .get()
                .uri("/repos/" + repository + "/issues/" + issue + path)
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(String.class);
    }
}
