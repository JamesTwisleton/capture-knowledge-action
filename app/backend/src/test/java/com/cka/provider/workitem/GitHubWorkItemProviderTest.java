package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.cka.core.WorkItem;
import com.cka.provider.ProviderHealth;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The provider over real HTTP, against {@link FakeGitHub}. */
@DisplayName("GitHub issues as work items (T13)")
class GitHubWorkItemProviderTest extends WorkItemContract {

    private FakeGitHub github;
    private GitHubWorkItemProvider provider;

    @BeforeEach
    void start() throws Exception {
        github = new FakeGitHub();
        provider = new GitHubWorkItemProvider(github.url(), "acme/shop", TOKEN);
    }

    @AfterEach
    void stop() {
        github.close();
    }

    @Override
    WorkItemProvider provider() {
        return provider;
    }

    @Override
    String credential() {
        return TOKEN;
    }

    @Override
    String addTicket(String title) {
        var number = github.issues.size() + 1;
        github.addIssue(number, title);
        return String.valueOf(number);
    }

    @Override
    void setClosed(String id, boolean closed) {
        github.setClosed(Integer.parseInt(id), closed);
    }

    /** With no body, which GitHub allows. */
    @Override
    void commentFromAPerson(String id) {
        github.comments.computeIfAbsent(id, _ -> new CopyOnWriteArrayList<>()).add(FakeGitHub.NO_BODY);
    }

    /** GitHub acts on nothing inside code. */
    @Override
    List<String> commentsWithoutPlainText(String id) {
        return github.comments.get(id).stream()
                .map(text -> text.replaceAll("(?s)\n```\n.*?\n```\n", "").replaceAll("`[^`\n]*`", ""))
                .toList();
    }

    @Override
    List<String> changes() {
        return github.requests.stream()
                .filter(request -> !request.startsWith("GET"))
                .toList();
    }

    @Override
    void loseAnswers(boolean lose) {
        github.loseAnswers = lose;
    }

    @Override
    void failWith(int status, String body) {
        github.failWith(status, body);
    }

    @Override
    void failChangesWith(int status, String body) {
        github.failWritesWith(status, body);
    }

    @Override
    void stopTheTracker() {
        github.close();
    }

    @ParameterizedTest
    @DisplayName("It says which tracker it is: another repository or server is another one, and another case is not")
    @CsvSource({
        "https://api.github.com,         Acme/Shop,  github acme/shop",
        "https://api.github.com,         acme/other, github acme/other",
        "https://github.example/api/v3,  acme/shop,  github at github.example acme/shop"
    })
    void whichTracker(String apiUrl, String repository, String tracker) {
        assertThat(new GitHubWorkItemProvider(apiUrl, repository, "synthetic").tracker())
                .isEqualTo(tracker);
    }

    @Test
    @DisplayName("Asks for issues as GitHub documents, on every page")
    void asksAsGitHubDocuments() {
        IntStream.rangeClosed(1, 5).forEach(number -> github.addIssue(number, "Issue " + number));

        assertThat(provider.candidatePool()).hasSize(5);
        assertThat(github.requests.getFirst())
                .isEqualTo("GET /repos/acme/shop/issues?state=all&direction=asc&per_page=100");
        assertThat(github.apiVersions).containsOnly("2026-03-10");
        assertThat(github.authorizations).hasSize(3).containsOnly("Bearer " + TOKEN);

        provider.comment("1", about("Sprint Refinement"));
        assertThat(github.requests).contains("GET /repos/acme/shop/issues/1/comments?per_page=100");
    }

    @Test
    @DisplayName("Leaves out pull requests, which GitHub lists as issues")
    void leavesOutPullRequests() {
        github.addIssue(1, "A real issue");
        github.issues.add(Map.of("number", 2, "title", "A pull request", "pull_request", Map.of("url", "x")));

        assertThat(provider.candidatePool()).extracting(WorkItem::id).containsExactly("1");
    }

    @Test
    @DisplayName("Reads the description, issue type and parent from GitHub's own fields")
    void readsTheFieldsGitHubSends() {
        github.issues.add(Map.of(
                "number",
                7,
                "title",
                "Login fails",
                "body",
                "On Safari",
                "type",
                Map.of("name", "Bug"),
                "parent_issue_url",
                github.issueUrl(1)));

        var item = provider.candidatePool().getFirst();

        assertThat(item.description()).isEqualTo("On Safari");
        assertThat(item.providerTypeName()).isEqualTo("Bug");
        assertThat(item.parentId()).isEqualTo("1");
    }

    @Test
    @DisplayName("An identifier with no issue is absent from the pool, and commenting on it fails with a 404")
    void anIdentifierWithNoIssueIsAbsentAndCannotBeCommentedOn() {
        github.addIssue(1, "The only issue");

        assertThat(provider.candidatePool()).extracting(WorkItem::id).doesNotContain("999");
        assertThatThrownBy(() -> provider.comment("999", about("Sprint Refinement")))
                .isInstanceOfSatisfying(
                        TrackerException.class, e -> assertThat(e.status()).isEqualTo(404));
    }

    @Test
    @DisplayName("Closes an issue")
    void closesAnIssue() {
        github.addIssue(1, "Done");

        assertThat(provider.close("1", false)).isTrue();

        assertThat(github.requests.getLast()).isEqualTo("PATCH /repos/acme/shop/issues/1 {\"state\":\"closed\"}");
    }

    /** GitHub serves both from the same addresses, so a pull request's number would otherwise work. */
    @Test
    @DisplayName("Neither comments on nor closes a pull request")
    void neverActsOnAPullRequest() {
        github.issues.add(Map.of("number", 2, "title", "A pull request", "pull_request", Map.of("url", "x")));

        assertThatThrownBy(() -> provider.comment("2", about("Sprint Refinement")))
                .isInstanceOf(TrackerException.class)
                .hasMessageContaining("pull request");
        assertThatThrownBy(() -> provider.close("2", false))
                .isInstanceOf(TrackerException.class)
                .hasMessageContaining("pull request");

        assertThat(github.requests).allMatch(request -> request.startsWith("GET"));
    }

    @Test
    @DisplayName("A long error page is cut short")
    void aLongErrorPageIsCutShort() {
        github.failWith(502, "x".repeat(100_000));

        assertThat(catchThrowable(provider::candidatePool).getMessage()).hasSizeLessThan(500);
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"", "#1", "1/../2", "PROJ-1"})
    @DisplayName("An identifier that is not an issue number never becomes a request")
    void onlyAnIssueNumberBecomesARequest(String identifier) {
        assertThatThrownBy(() -> provider.close(identifier, false)).isInstanceOf(TrackerException.class);
        assertThatThrownBy(() -> provider.comment(identifier, about("Sprint Refinement")))
                .isInstanceOf(TrackerException.class);

        assertThat(github.requests).isEmpty();
    }

    @Test
    @DisplayName("GitHub being unreachable is the same exception, with no status")
    void unreachableHasNoStatus() {
        github.close();

        assertThatThrownBy(() -> provider.close("1", false))
                .isInstanceOfSatisfying(
                        TrackerException.class, e -> assertThat(e.status()).isNull())
                .hasMessageContaining("close issue 1 in acme/shop");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 200, 290})
    @DisplayName("An answer that repeats the token is not kept, even where it is cut short in the middle of one")
    void anEchoedTokenIsRemoved(int before) {
        github.failWith(502, "é".repeat(before / 2) + TOKEN + "x".repeat(70) + TOKEN);

        assertThatThrownBy(provider::candidatePool)
                .hasMessageContaining("GitHub answered 502")
                .extracting(Throwable::getMessage)
                .asString()
                .doesNotContain("synthetic");
    }

    /** The JDK's HTTP client quotes an invalid header value back, so a bad token must not reach it. */
    @ParameterizedTest(name = "{index}")
    @ValueSource(strings = {"github_pat_\nsecret", "github_pat_\u2013secret", "github_pat_ secret"})
    @DisplayName("A token with a line break, a pasted dash or a space is refused at startup, unrepeated")
    void aBrokenTokenIsRefusedWithoutBeingRepeated(String token) {
        assertThatThrownBy(() -> new GitHubWorkItemProvider(github.url(), "acme/shop", token))
                .hasMessageContaining("GITHUB_ISSUES_TOKEN")
                .hasMessageNotContaining("secret");
    }

    @Test
    @DisplayName("A missing token or repository stops startup and names the variable to set")
    void missingSettingsNameTheVariable() {
        assertThatThrownBy(() -> new GitHubWorkItemProvider(github.url(), "acme/shop", ""))
                .hasMessageContaining("GITHUB_ISSUES_TOKEN");
        assertThatThrownBy(() -> new GitHubWorkItemProvider(github.url(), "shop", TOKEN))
                .hasMessageContaining("GITHUB_ISSUES_REPOSITORY");
    }

    @Test
    @DisplayName("Health reports a working connection, and a refused one without throwing")
    void healthReportsRatherThanThrows() {
        assertThat(provider.checkHealth().up()).isTrue();

        github.failWith(401, "{\"message\":\"Bad credentials: " + TOKEN + "\"}");

        // The status and not GitHub's words, because the browser is sent this.
        assertThat(provider.checkHealth())
                .isEqualTo(ProviderHealth.down("cannot read issues in acme/shop: GitHub answered 401"));

        github.close();
        assertThat(provider.checkHealth())
                .isEqualTo(ProviderHealth.down("cannot read issues in acme/shop: GitHub gave no usable answer"));
    }
}
