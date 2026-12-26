package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.WorkItem;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.web.client.RestClient;

/**
 * The same provider against Jira itself, which is the only thing that can say {@link FakeJira} is honest.
 * Nobody has run it yet. Skipped unless its variables are set; the steps are in
 * {@code docs/delivery/walkthroughs/T24-5.md}. It comments on the issue it is given and closes it.
 */
@DisplayName("Against a real Jira (opt-in)")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_JIRA_TOKEN", matches = ".+")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_JIRA_EMAIL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_JIRA_CLOUD_ID", matches = ".+")
@EnabledIfEnvironmentVariable(named = "CKA_LIVE_JIRA_ISSUE", matches = "[A-Z][A-Z0-9_]+-\\d+")
class JiraLiveTest {

    private static final String API = "https://api.atlassian.com";

    private final String token = System.getenv("CKA_LIVE_JIRA_TOKEN");
    private final String email = System.getenv("CKA_LIVE_JIRA_EMAIL");
    private final String cloudId = System.getenv("CKA_LIVE_JIRA_CLOUD_ID");
    private final String issue = System.getenv("CKA_LIVE_JIRA_ISSUE");

    @Test
    @DisplayName("Lists the issue, comments once when asked twice, and closes it")
    void listsCommentsOnceAndCloses() {
        var project = issue.substring(0, issue.lastIndexOf('-'));
        var provider = new JiraWorkItemProvider(API, cloudId, project, "Done", email, token);
        var meeting = "JiraLiveTest " + UUID.randomUUID();
        var comment = WorkItemContract.comment(meeting, "[~accountid:1] @someone *synthetic*\n\nsecond line");

        assertThat(provider.checkHealth().up()).isTrue();
        assertThat(provider.candidatePool()).extracting(WorkItem::id).contains(issue);
        provider.comment(issue, comment);
        provider.comment(issue, comment);
        assertThat(provider.close(issue, true)).isTrue();
        assertThat(provider.close(issue, true)).isFalse();

        assertThat(read("/comment")).containsOnlyOnce(meeting).doesNotContain("\"mention\"");
        assertThat(read("?fields=status")).contains("\"key\":\"done\"");
    }

    /** Read without the provider, so it is not marking its own work. */
    private String read(String path) {
        return RestClient.create(API)
                .get()
                .uri("/ex/jira/" + cloudId + "/rest/api/3/issue/" + issue + path)
                .headers(headers -> headers.setBasicAuth(email, token))
                .retrieve()
                .body(String.class);
    }
}
