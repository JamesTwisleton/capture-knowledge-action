package com.cka.provider.workitem;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * The parts of GitHub's issue this provider reads.
 *
 * @param state          "open" or {@link #CLOSED}
 * @param type           the issue type, which only organisations have; {@code null} otherwise
 * @param parentIssueUrl the parent's API address, for a sub-issue; {@code null} otherwise
 * @param pullRequest    present only when the "issue" is really a pull request
 * @param htmlUrl        its page on GitHub
 */
record GitHubIssue(
        int number,
        String title,
        String body,
        String state,
        Type type,
        @JsonProperty("parent_issue_url") String parentIssueUrl,
        @JsonProperty("pull_request") Map<String, Object> pullRequest,
        @JsonProperty("html_url") String htmlUrl) {

    static final String CLOSED = "closed";

    record Type(String name) {}
}
