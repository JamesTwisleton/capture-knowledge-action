package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.WorkItemType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The contract {@link WorkItemMapperTest} states, kept by the GitHub mapper. */
@DisplayName("A GitHub issue keeps its meaning as a work item (PRD 7.9)")
class GitHubIssueMapperTest {

    private static final String ISSUES = "https://api.github.com/repos/acme/shop/issues/";

    private final GitHubIssueMapper mapper = new GitHubIssueMapper(ISSUES);

    @ParameterizedTest(name = "{0} is {1}")
    @CsvSource({"Bug,BUG", "Task,TASK", "Epic,EPIC", "Story,STORY", "Feature,OTHER"})
    @DisplayName("Maps GitHub's issue type, and calls one with no match OTHER")
    void mapsTheIssueType(String gitHubType, WorkItemType expected) {
        var item = mapper.toWorkItem(issue(gitHubType, null));

        assertThat(item.type()).isEqualTo(expected);
        assertThat(item.providerTypeName()).isEqualTo(gitHubType);
    }

    @Test
    @DisplayName("An issue with no type is OTHER, labelled Issue")
    void anUntypedIssueIsOther() {
        var item = mapper.toWorkItem(issue(null, null));

        assertThat(item.type()).isEqualTo(WorkItemType.OTHER);
        assertThat(item.providerTypeName()).isEqualTo("Issue");
    }

    @Test
    @DisplayName("Nests a sub-issue under its parent, whatever case the repository was configured in")
    void nestsASubIssue() {
        var parent = "https://api.github.com/repos/Acme/Shop/issues/1";

        assertThat(mapper.toWorkItem(issue("Bug", parent)).parentId()).isEqualTo("1");
        assertThat(mapper.toWorkItem(issue("Bug", null)).parentId()).isNull();
    }

    @Test
    @DisplayName("A parent in another repository is not mistaken for this repository's issue of that number")
    void aParentElsewhereIsNotAParentHere() {
        var elsewhere = "https://api.github.com/repos/acme/warehouse/issues/1";

        assertThat(mapper.toWorkItem(issue("Bug", elsewhere)).parentId()).isNull();
    }

    @Test
    @DisplayName("Round-trips back to GitHub's own shape")
    void roundTrips() {
        var typedChild = issue("Feature", ISSUES + "1");
        var untyped = issue(null, null);
        var closed =
                new GitHubIssue(8, "Old", null, "closed", null, null, null, "https://github.com/acme/shop/issues/8");

        assertThat(mapper.toNative(mapper.toWorkItem(closed))).isEqualTo(closed);
        assertThat(mapper.toNative(mapper.toWorkItem(typedChild))).isEqualTo(typedChild);
        assertThat(mapper.toNative(mapper.toWorkItem(untyped))).isEqualTo(untyped);
    }

    private static GitHubIssue issue(String type, String parentUrl) {
        return new GitHubIssue(
                7,
                "Login fails",
                "On Safari",
                "open",
                type == null ? null : new GitHubIssue.Type(type),
                parentUrl,
                null,
                "https://github.com/acme/shop/issues/7");
    }
}
