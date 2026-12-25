package com.cka.provider.workitem;

import com.cka.core.HiddenCharacters;
import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import java.util.Arrays;
import lombok.RequiredArgsConstructor;

/** GitHub's issue to the core's work item and back (PRD 7.9). */
@RequiredArgsConstructor
class GitHubIssueMapper implements WorkItemMapper<GitHubIssue> {

    /** What an issue with no type is called. Personal repositories have no issue types at all. */
    private static final String UNTYPED = "Issue";

    /** The API address of this repository's issues, ending in a slash. */
    private final String issuesUrl;

    @Override
    public WorkItem toWorkItem(GitHubIssue issue) {
        var typeName = issue.type() == null ? UNTYPED : issue.type().name();
        return WorkItem.builder()
                .id(String.valueOf(issue.number()))
                .title(HiddenCharacters.removedFrom(issue.title()))
                .description(issue.body() == null ? null : HiddenCharacters.removedFrom(issue.body()))
                .type(genericType(typeName))
                .providerTypeName(typeName)
                .parentId(parentId(issue.parentIssueUrl()))
                .closed(GitHubIssue.CLOSED.equals(issue.state()))
                .url(issue.htmlUrl())
                .build();
    }

    @Override
    public GitHubIssue toNative(WorkItem item) {
        return new GitHubIssue(
                Integer.parseInt(item.id()),
                item.title(),
                item.description(),
                item.closed() ? GitHubIssue.CLOSED : "open",
                UNTYPED.equals(item.providerTypeName()) ? null : new GitHubIssue.Type(item.providerTypeName()),
                item.parentId() == null ? null : issuesUrl + item.parentId(),
                null,
                item.url());
    }

    /** Only a type with the same name. "Feature" is not a story, so it stays OTHER. */
    private static WorkItemType genericType(String name) {
        return Arrays.stream(WorkItemType.values())
                .filter(type -> type.name().equalsIgnoreCase(name))
                .findFirst()
                .orElse(WorkItemType.OTHER);
    }

    /** A parent can be in another repository, where its number would name the wrong issue here. */
    private String parentId(String url) {
        return url != null && url.regionMatches(true, 0, issuesUrl, 0, issuesUrl.length())
                ? url.substring(issuesUrl.length())
                : null;
    }
}
