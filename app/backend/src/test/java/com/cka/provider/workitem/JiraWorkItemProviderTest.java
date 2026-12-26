package com.cka.provider.workitem;

import static com.cka.provider.workitem.FakeJira.DONE;
import static com.cka.provider.workitem.FakeJira.TO_DO;
import static com.cka.provider.workitem.FakeJira.WONT_DO;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** The provider over real HTTP, against {@link FakeJira}. No test here has met a real Jira. */
@DisplayName("Jira issues as work items (T24)")
class JiraWorkItemProviderTest extends WorkItemContract {

    private static final JsonMapper JSON = new JsonMapper();

    private static final String HEADER =
            Base64.getEncoder().encodeToString((FakeJira.EMAIL + ":" + TOKEN).getBytes(StandardCharsets.UTF_8));

    private FakeJira jira;
    private JiraWorkItemProvider provider;

    @BeforeEach
    void start() throws Exception {
        jira = new FakeJira(TOKEN);
        provider = provider("Done");
    }

    @AfterEach
    void stop() {
        jira.close();
    }

    private JiraWorkItemProvider provider(String closeStatus) {
        return new JiraWorkItemProvider(jira.url(), FakeJira.CLOUD, "CKA", closeStatus, FakeJira.EMAIL, TOKEN);
    }

    @Override
    WorkItemProvider provider() {
        return provider;
    }

    @Override
    String credential() {
        return HEADER;
    }

    @Override
    String addTicket(String title) {
        return jira.add(title).key;
    }

    @Override
    void setClosed(String id, boolean closed) {
        jira.move(jira.issues.get(id), closed ? DONE : TO_DO);
    }

    @Override
    void commentFromAPerson(String id) {
        jira.issues
                .get(id)
                .comments
                .add(Map.of(
                        "id",
                        String.valueOf(jira.requests.size()
                                + jira.issues.get(id).comments.size()),
                        "body",
                        Map.of()));
    }

    /** Jira acts on what a document's nodes are, and on none of the characters in a text. */
    @Override
    List<String> commentsWithoutPlainText(String id) {
        return jira.issues.get(id).comments.stream()
                .map(comment ->
                        JSON.writeValueAsString(comment.get("body")).replaceAll("\"text\":\"([^\"\\\\]|\\\\.)*\"", ""))
                .toList();
    }

    @Override
    List<String> changes() {
        return jira.requests.stream().filter(FakeJira::isChange).toList();
    }

    @Override
    void loseAnswers(boolean lose) {
        jira.loseAnswers = lose;
    }

    @Override
    void failWith(int status, String body) {
        jira.failWith(status, body);
    }

    @Override
    void failChangesWith(int status, String body) {
        jira.failChangesWith(status, body);
    }

    @Override
    void stopTheTracker() {
        jira.close();
    }

    @Test
    @DisplayName("It says which tracker it is: another project or site is another one")
    void whichTracker() {
        assertThat(provider.tracker()).isEqualTo("jira cka on site " + FakeJira.CLOUD.toLowerCase(Locale.ROOT));
        assertThat(tracker(FakeJira.CLOUD, "OTHER")).isNotEqualTo(provider.tracker());
        assertThat(tracker("99999999-2222-3333-4444-555555555555", "CKA")).isNotEqualTo(provider.tracker());
    }

    @Test
    @DisplayName("Another close status is the same tracker, so a close that failed can be tried again")
    void theCloseStatusIsNotTheTracker() {
        var corrected = new JiraWorkItemProvider(jira.url(), FakeJira.CLOUD, "CKA", "Shipped", FakeJira.EMAIL, TOKEN);

        assertThat(corrected.tracker()).isEqualTo(provider.tracker());
    }

    private String tracker(String site, String project) {
        return new JiraWorkItemProvider(jira.url(), site, project, "Done", FakeJira.EMAIL, TOKEN).tracker();
    }

    @Test
    @DisplayName("A comment is a Jira document, with the meeting and chain in a property people do not see")
    void writesAJiraDocument() {
        var id = addTicket("One");

        provider.comment(id, WorkItemContract.comment("Sprint Refinement", "we said\nthis"));

        assertThat(JSON.readTree(jira.requests.getLast().replace("POST /issue/CKA-1/comment ", "")))
                .isEqualTo(JSON.readTree("""
                        {"body": {"type": "doc", "version": 1, "content": [
                          {"type": "paragraph", "content": [
                            {"type": "text", "text": "This item was discussed in "},
                            {"type": "text", "text": "Sprint Refinement", "marks": [{"type": "code"}]},
                            {"type": "text", "text": ", captured on 22 December 2026 (UTC)."}]},
                          {"type": "paragraph", "content": [
                            {"type": "text", "text": "Notes: "},
                            {"type": "text", "text": "file:///data/vault/Sprint%20Refinement.md",
                             "marks": [{"type": "code"}]}]},
                          {"type": "codeBlock", "content": [{"type": "text", "text": "we said\\nthis"}]}]},
                         "properties": [{"key": "cka-meeting", "value": {
                           "meeting": "75b1d443a0ca39845dc086df9cfd2c99b2cd0dd72745a697b28de87e55242fa8",
                           "chain": "019b45f0-0000-7000-8000-000000000000"}}]}
                        """));
    }

    @Test
    @DisplayName("If Jira does not show every comment, nothing is posted, because this meeting's may be there")
    void postsNothingWhenAnyCommentIsHidden() {
        var id = addTicket("One");
        provider.comment(id, about("Sprint Refinement"));
        jira.hidesComments = true;

        assertThatThrownBy(() -> provider.comment(id, about("Sprint Refinement")))
                .hasMessageContaining("did not show every comment");

        assertThat(changes()).hasSize(1);
    }

    @Test
    @DisplayName("This meeting's comment is found behind a thousand others, which is all that Jira gives at once")
    void findsItsCommentBehindAThousand() {
        var id = addTicket("Discussed often");
        IntStream.range(0, 1000).forEach(_ -> commentFromAPerson(id));
        provider.comment(id, about("Sprint Refinement"));

        provider.comment(id, about("Sprint Refinement"));

        assertThat(changes()).hasSize(1);
    }

    @Test
    @DisplayName("If a list comes back shorter than Jira says it is, nothing is posted or closed")
    void doesNothingOnHalfAList() {
        var id = addTicket("One");
        provider.comment(id, about("Sprint Refinement"));
        jira.move(jira.issues.get(id), DONE);
        jira.move(jira.issues.get(id), TO_DO);
        jira.hidesPages = true;

        assertThatThrownBy(() -> provider.comment(id, about("Sprint Refinement")))
                .hasMessageContaining("Jira gave 0 of 1 comments");
        assertThatThrownBy(() -> provider.close(id, true)).hasMessageContaining("Jira gave 0 of 2 changes");

        assertThat(changes()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"service_desk", "customer_service", ""})
    @DisplayName("Nothing is posted where a customer would see it")
    void neverWritesToACustomer(String type) {
        var id = addTicket("One");
        jira.projectType = type;

        assertThatThrownBy(() -> provider.comment(id, about("Sprint Refinement")))
                .hasMessageContaining("customers");

        assertThat(changes()).isEmpty();
    }

    @Test
    @DisplayName("An issue moved to another project since is not touched")
    void leavesAMovedIssueAlone() {
        var id = addTicket("One");
        jira.issues.get(id).key = "OPS-9";

        for (var failure : List.of(
                catchThrowable(() -> provider.comment(id, about("Sprint Refinement"))),
                catchThrowable(() -> provider.close(id, false)))) {
            assertThat(failure).hasMessageContaining("is now OPS-9");
        }
        assertThat(changes()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"OPS-1", "cka-1", "CKA-01", "CKA-1\n", "1"})
    @DisplayName("Another project's issue never becomes a request")
    void onlyThisProjectsIssues(String id) {
        addTicket("One");

        assertThatThrownBy(() -> provider.close(id, false)).hasMessageStartingWith("Not an issue of");

        assertThat(jira.requests).isEmpty();
    }

    @Test
    @DisplayName("Closes by the move that leads to the configured status, whatever its case")
    void closesToTheConfiguredStatus() {
        var id = addTicket("One");

        assertThat(provider(" won't DO\n").close(id, false)).isTrue();

        assertThat(jira.issues.get(id).status).isEqualTo(WONT_DO);
        assertThat(jira.requests.getLast()).isEqualTo("POST /issue/CKA-1/transitions {\"transition\":{\"id\":\"61\"}}");
    }

    @Test
    @DisplayName("An issue in any finished status is closed, and so is one in the configured status")
    void whatCountsAsClosed() {
        var review = new FakeJira.Status("7", "Released", "indeterminate");
        jira.move(jira.issues.get(addTicket("Won't do")), WONT_DO);
        jira.move(jira.issues.get(addTicket("Released")), review);
        addTicket("Open");
        jira.issues.get("CKA-3").status = new FakeJira.Status("8", "In Review", "indeterminate");

        assertThat(provider("Released").candidatePool())
                .extracting(WorkItem::closed)
                .containsExactly(true, true, false);
        assertThat(provider("Released").close("CKA-2", false)).isFalse();
        assertThat(changes()).isEmpty();
    }

    @Test
    @DisplayName("If the workflow has no such move, nothing changes and the failure names the moves there are")
    void namesTheMovesThereAre() {
        var id = addTicket("One");

        assertThatThrownBy(() -> provider("Shipped").close(id, false))
                .hasMessageContaining("no move from its status to \"Shipped\", which is JIRA_CLOSE_STATUS")
                .hasMessageContaining("\"To Do\", \"Done\", \"Won't do\"");
        jira.moves.clear();
        assertThatThrownBy(() -> provider.close(id, false)).hasMessageContaining("may not move issues");

        assertThat(changes()).isEmpty();
    }

    @Test
    @DisplayName(
            "A move that needs something filled in is not tried, and the failure names it. Another way there is taken")
    void namesWhatHasToBeFilledIn() {
        var id = addTicket("One");
        jira.moves.clear();
        jira.moves.add(new FakeJira.Move(
                "51",
                DONE,
                Map.of(
                        "customfield_1", Map.of("name", "Root cause", "required", true, "hasDefaultValue", false),
                        "resolution", Map.of("name", "Resolution", "required", true, "hasDefaultValue", true),
                        "comment", Map.of("name", "Comment", "required", false))));

        assertThatThrownBy(() -> provider.close(id, false))
                .hasMessageContaining("Jira wants Root cause filled in first");
        assertThat(changes()).isEmpty();

        jira.moves.add(new FakeJira.Move("52", DONE, Map.of()));
        assertThat(provider.close(id, false)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "resolution, 10000, , true",
        "resolution, , 10000, false",
        "status, 1, 3, false",
        "status, 5, 6, true",
        "status, 6, 1, true",
        "status, 99, 1, true"
    })
    @DisplayName("A retry reads the history: a lost resolution or leaving any finished status is a reopening")
    void whatCountsAsReopened(String field, String from, String to, boolean reopened) {
        var id = addTicket("One");
        var issue = jira.issues.get(id);
        jira.change(issue, "assignee", "a", "A", "b");
        jira.change(issue, "labels", null, null, "x");
        // 99 is a status the project no longer has.
        jira.change(issue, field, from, "99".equals(from) ? "Done" : "Other", to);

        assertThat(catchThrowable(() -> provider.close(id, true)) != null).isEqualTo(reopened);
        assertThat(changes()).hasSize(reopened ? 0 : 1);
    }

    @Test
    @DisplayName("Reads the description's words, the issue type and the parent")
    void readsTheFieldsJiraSends() {
        var issue = jira.add("Login fails");
        issue.fields.put("issuetype", Map.of("name", "Bug"));
        issue.fields.put("parent", Map.of("key", "CKA-9"));
        issue.fields.put("description", JSON.readValue("""
                {"type": "doc", "version": 1, "content": [
                  {"type": "heading", "content": [{"type": "text", "text": "On Safari"}]},
                  {"type": "bulletList", "content": [
                    {"type": "listItem", "content": [{"type": "paragraph", "content": [
                      {"type": "text", "text": "ask "}, {"type": "mention", "attrs": {"id": "5b1", "text": "@Priya"}}]}]},
                    {"type": "listItem", "content": [{"type": "paragraph", "content": [
                      {"type": "text", "text": "then"}, {"type": "hardBreak"}, {"type": "text", "text": "retry"}]}]}]}]}
                """, Map.class));

        var item = provider.candidatePool().getFirst();

        assertThat(item)
                .isEqualTo(WorkItem.builder()
                        .id("CKA-1")
                        .title("Login fails")
                        .description("On Safari\nask @Priya\nthen\nretry")
                        .type(WorkItemType.BUG)
                        .providerTypeName("Bug")
                        .parentId("CKA-9")
                        .build());
        addTicket("No description");
        assertThat(provider.candidatePool().getLast().description()).isNull();
        var mapper = new JiraIssueMapper("Done");
        assertThat(mapper.toWorkItem(mapper.toNative(item))).isEqualTo(item);
    }

    /** Atlassian says that a caller who is not signed in is anonymous, and such a caller finds nothing. */
    @Test
    @DisplayName("Finding nothing is checked against the project, so that it is not taken for an empty one")
    void anEmptyListIsChecked() {
        assertThat(provider.candidatePool()).isEmpty();
        assertThat(jira.requests.getLast()).isEqualTo("GET /project/CKA");
    }

    @Test
    @DisplayName("An answer without the part that matters is a failure")
    void anAnswerWithoutItsPartIsAFailure() {
        jira.failWith(200, "{}");

        assertThat(provider.checkHealth().up()).isFalse();
        assertThatThrownBy(provider::candidatePool).hasMessageStartingWith("Could not list the issues in CKA");
        assertThatThrownBy(() -> provider.close("CKA-1", false)).hasMessageStartingWith("Could not close CKA-1 in CKA");
        for (var fields : List.of(
                "{\"status\":{\"name\":\"To Do\",\"statusCategory\":{\"key\":\"new\"}}}",
                "{\"issuetype\":{\"name\":\"Task\"}}")) {
            jira.failWith(200, "{\"issues\":[{\"key\":\"CKA-1\",\"fields\":" + fields + "}]}");
            assertThatThrownBy(provider::candidatePool).hasMessageStartingWith("Could not list the issues in CKA");
        }
    }

    @Test
    @DisplayName("Neither the token nor the header made from it is repeated from Jira's answer")
    void theHeaderIsNotRepeated() {
        jira.failWith(502, "x".repeat(290) + HEADER);

        assertThatThrownBy(provider::candidatePool)
                .hasMessageContaining("Jira answered 502")
                .hasMessageNotContaining(HEADER.substring(0, 8));
    }

    @ParameterizedTest
    @CsvSource({
        "'', CKA, Done, a@example.com, t, JIRA_CLOUD_ID",
        "acme.atlassian.net, CKA, Done, a@example.com, t, JIRA_CLOUD_ID",
        "11111111-2222-3333-4444-555555555555, 'CKA\" OR project = \"OPS', Done, a@example.com, t, JIRA_PROJECT",
        "11111111-2222-3333-4444-555555555555, CKA, ' ', a@example.com, t, JIRA_CLOSE_STATUS",
        "11111111-2222-3333-4444-555555555555, CKA, Done, secret, t, JIRA_EMAIL",
        "11111111-2222-3333-4444-555555555555, CKA, Done, a@example.com, '', JIRA_TOKEN",
        "11111111-2222-3333-4444-555555555555, CKA, Done, a@example.com, a secret, JIRA_TOKEN"
    })
    @DisplayName("A setting that is missing or cannot be right stops the start, named and unrepeated")
    void aBadSettingIsNamed(String cloud, String project, String status, String email, String token, String named) {
        assertThatThrownBy(() -> new JiraWorkItemProvider(jira.url(), cloud, project, status, email, token))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(named)
                .hasMessageNotContaining("secret");
    }
}
