package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

import com.cka.core.WorkItem;
import com.cka.provider.ProviderHealth;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** The provider over real HTTP, against {@link FakeGitHub}. */
@DisplayName("GitHub issues as work items (T13)")
@ExtendWith(OutputCaptureExtension.class)
class GitHubWorkItemProviderTest {

    private static final String TOKEN = "github_pat_synthetic";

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
    @DisplayName("Lists every page of issues, open and closed")
    void listsEveryPageOfIssuesOpenAndClosed() {
        IntStream.rangeClosed(1, 5).forEach(number -> github.addIssue(number, "Issue " + number));

        assertThat(provider.candidatePool()).extracting(WorkItem::id).containsExactly("1", "2", "3", "4", "5");
        assertThat(github.requests.getFirst())
                .isEqualTo("GET /repos/acme/shop/issues?state=all&direction=asc&per_page=100");
        assertThat(github.apiVersions).containsOnly("2026-03-10");
        assertThat(github.authorizations).hasSize(3).containsOnly("Bearer " + TOKEN);
    }

    @Test
    @DisplayName("Says which issues are closed")
    void saysWhichIssuesAreClosed() {
        github.issues.add(Map.of("number", 1, "title", "Finished", "state", "closed"));
        github.issues.add(Map.of("number", 2, "title", "To do", "state", "open"));

        assertThat(provider.candidatePool())
                .extracting(WorkItem::id, WorkItem::closed)
                .containsExactly(tuple("1", true), tuple("2", false));
    }

    @Test
    @DisplayName("An issue closed since it was listed gets no comment, and the failure says why")
    void anIssueClosedSinceGetsNoComment() {
        github.issues.add(Map.of("number", 1, "title", "Finished", "state", "closed"));

        assertThatThrownBy(() -> provider.comment("1", commentAbout("Sprint Refinement")))
                .isInstanceOf(GitHubException.class)
                .hasMessageContaining("it has been closed");
        assertThat(github.requests).noneMatch(request -> request.startsWith("POST"));
    }

    @Test
    @DisplayName("A closed issue that already has this meeting's comment is not a failure")
    void aClosedIssueWithThisMeetingsCommentIsNotAFailure() {
        var comment = commentAbout("Sprint Refinement");
        github.issues.add(Map.of("number", 1, "title", "Finished", "state", "closed"));
        github.comments.put("1", new CopyOnWriteArrayList<>(List.of(GitHubComment.text(comment))));

        provider.comment("1", comment);

        assertThat(github.comments.get("1")).hasSize(1);
    }

    @Test
    @DisplayName("Only a comment that was posted is counted, not one that was there already (T27)")
    void postedCommentsAreCounted() {
        var counted = new SimpleMeterRegistry();
        Metrics.addRegistry(counted);
        try {
            github.addIssue(1, "To do");
            provider.comment("1", commentAbout("Sprint Refinement"));
            provider.comment("1", commentAbout("Sprint Refinement"));

            assertThat(counted.get("cka.comments.posted").counter().count()).isEqualTo(1);
        } finally {
            Metrics.removeRegistry(counted);
        }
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
        assertThatThrownBy(() -> provider.comment("999", commentAbout("Sprint Refinement")))
                .isInstanceOfSatisfying(
                        GitHubException.class, e -> assertThat(e.status()).isEqualTo(404));
    }

    @Test
    @DisplayName("Posts the same comment twice and leaves one, even when the first is not on the first page")
    void postingTwiceLeavesOneComment() {
        github.addIssue(1, "Discussed often");
        github.comments.put("1", new CopyOnWriteArrayList<>(List.of("from a person", FakeGitHub.NO_BODY)));
        var comment = commentAbout("Sprint Refinement");

        provider.comment("1", comment);
        provider.comment("1", comment);

        assertThat(github.comments.get("1")).hasSize(3).containsOnlyOnce(GitHubComment.text(comment));
        assertThat(github.requests).contains("GET /repos/acme/shop/issues/1/comments?per_page=100");
    }

    /** A retry, a duplicate after a crash and a recapture all mint a new chain for the same meeting. */
    @Test
    @DisplayName("A meeting captured again, under a new chain, does not comment again")
    void aMeetingCapturedAgainDoesNotCommentAgain() {
        github.addIssue(1, "Discussed once");
        var first = commentAbout("Sprint Refinement");
        var recaptured = first.toBuilder().chainId(UUID.randomUUID()).build();

        provider.comment("1", first);
        provider.comment("1", recaptured);

        assertThat(github.comments.get("1")).containsExactly(GitHubComment.text(first));
    }

    @Test
    @DisplayName("Two meetings each comment on the same issue, and one meeting on two issues")
    void differentMeetingsAndIssuesEachGetAComment() {
        github.addIssue(1, "One");
        github.addIssue(2, "Two");

        provider.comment("1", commentAbout("Sprint Refinement"));
        provider.comment("1", commentAbout("Retrospective"));
        provider.comment("2", commentAbout("Sprint Refinement"));

        assertThat(github.comments.get("1")).hasSize(2);
        assertThat(github.comments.get("2")).hasSize(1);
    }

    @Test
    @DisplayName("Two deliveries at the same moment leave one comment")
    void simultaneousDeliveriesLeaveOneComment() {
        github.addIssue(1, "Discussed once");
        var comment = commentAbout("Sprint Refinement");

        // Threads of its own, as a broker has. The JDK's client finishes requests on the common pool,
        // so filling that with threads waiting for the lock would stop the one that holds it.
        try (var deliveries = Executors.newFixedThreadPool(8)) {
            IntStream.range(0, 8).forEach(i -> deliveries.execute(() -> provider.comment("1", comment)));
        }

        assertThat(github.comments.get("1")).hasSize(1);
    }

    @Test
    @DisplayName("A comment that arrived although its answer was lost is not posted again on retry")
    void aRetryAfterALostAnswerDoesNotPostAgain() {
        github.addIssue(1, "Discussed once");
        var comment = commentAbout("Sprint Refinement");
        github.loseAnswers = true;

        assertThatThrownBy(() -> provider.comment("1", comment))
                .isInstanceOfSatisfying(
                        GitHubException.class, e -> assertThat(e.status()).isNull());
        provider.comment("1", comment);

        assertThat(github.comments.get("1")).hasSize(1);
    }

    @Test
    @DisplayName(
            "Says once why a closed issue was closed, even if the first answer was lost, beside the meeting's comment")
    void saysOnceWhyAnIssueWasClosed() {
        github.addIssue(1, "Discussed, then closed");
        provider.comment("1", commentAbout("Sprint Refinement"));
        github.issues.set(0, Map.of("number", 1, "title", "Discussed, then closed", "state", "closed"));
        var why = GitHubCommentTest.closed("Sprint Refinement").build();
        github.loseAnswers = true;

        assertThatThrownBy(() -> provider.sayWhyClosed("1", why)).hasMessageContaining("It may have been done");
        provider.sayWhyClosed("1", why);

        assertThat(github.comments.get("1")).hasSize(2);
    }

    @Test
    @DisplayName(
            "A change whose answer is lost or garbled may have been made, and the failure says so. A refusal does not")
    void anUncertainChangeSaysSo() {
        github.addIssue(1, "One");
        github.loseAnswers = true;
        assertUncertain(true);
        github.failWritesWith(504, "Gateway Timeout");
        assertUncertain(true);
        github.failWritesWith(403, "No");
        assertUncertain(false);
    }

    private void assertUncertain(boolean uncertain) {
        // Another meeting each time, or the marker would stop the second comment.
        var meeting = "Meeting " + github.requests.size();
        // The last close may have arrived, and a closed issue is not closed again.
        github.issues.set(0, Map.of("number", 1, "title", "One", "state", "open"));
        for (var failure : List.of(
                catchThrowable(() -> provider.comment("1", commentAbout(meeting))),
                catchThrowable(() -> provider.close("1", false)))) {
            assertThat(failure.getMessage().contains("It may have been done"))
                    .as(failure.getMessage())
                    .isEqualTo(uncertain);
        }
    }

    @Test
    @DisplayName("A retry never closes an issue somebody has reopened. A person who agrees to close it now can")
    void aRetryLeavesAReopenedIssueOpen() {
        github.addIssue(1, "Reopened");
        github.addIssue(2, "Never closed");
        // On GitHub's second page, and not the last thing that happened.
        for (var event : List.of("labeled", "closed", "reopened", "labeled")) {
            github.events.add(Map.of("event", event));
        }

        assertThatThrownBy(() -> provider.close("1", true))
                .isInstanceOf(GitHubException.class)
                .hasMessageContaining("somebody has reopened it");
        assertThat(github.requests).allMatch(request -> request.startsWith("GET"));

        assertThat(provider.close("1", false)).isTrue();
        assertThat(provider.close("2", true)).isTrue();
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

        assertThatThrownBy(() -> provider.comment("2", commentAbout("Sprint Refinement")))
                .isInstanceOf(GitHubException.class)
                .hasMessageContaining("pull request");
        assertThatThrownBy(() -> provider.close("2", false))
                .isInstanceOf(GitHubException.class)
                .hasMessageContaining("pull request");

        assertThat(github.requests).allMatch(request -> request.startsWith("GET"));
    }

    @Test
    @DisplayName("A token that can read but not write fails visibly on both changes")
    void aReadOnlyTokenFailsVisibly() {
        github.addIssue(1, "One");
        github.failWritesWith(403, "{\"message\":\"Resource not accessible by personal access token\"}");

        assertThatThrownBy(() -> provider.comment("1", commentAbout("Sprint Refinement")))
                .isInstanceOfSatisfying(
                        GitHubException.class, e -> assertThat(e.status()).isEqualTo(403));
        assertThatThrownBy(() -> provider.close("1", false))
                .isInstanceOfSatisfying(
                        GitHubException.class, e -> assertThat(e.status()).isEqualTo(403));
    }

    @Test
    @DisplayName("A long error page is cut short")
    void aLongErrorPageIsCutShort() {
        github.failWith(502, "x".repeat(100_000));

        assertThat(catchThrowable(provider::candidatePool).getMessage()).hasSizeLessThan(500);
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"#1", "", "1/../2", "PROJ-1"})
    @DisplayName("An identifier that is not an issue number never becomes a request")
    void onlyAnIssueNumberBecomesARequest(String identifier) {
        assertThatThrownBy(() -> provider.close(identifier, false)).isInstanceOf(GitHubException.class);
        assertThatThrownBy(() -> provider.comment(identifier, commentAbout("Sprint Refinement")))
                .isInstanceOf(GitHubException.class);

        assertThat(github.requests).isEmpty();
    }

    /** 301 is a renamed repository. RestClient does not treat it as an error unless told to. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(ints = {301, 401, 403, 404, 410, 422, 500})
    @DisplayName("Every answer that is not a success is an exception carrying GitHub's status and words")
    void everyFailureCarriesGitHubsStatusAndWords(int status) {
        github.failWith(status, "{\"message\":\"GitHub's reason\"}");

        for (var failure : List.of(
                catchThrowable(() -> provider.candidatePool()),
                catchThrowable(() -> provider.comment("1", commentAbout("Sprint Refinement"))),
                catchThrowable(() -> provider.close("1", false)))) {
            assertThat(failure)
                    .isInstanceOfSatisfying(
                            GitHubException.class, e -> assertThat(e.status()).isEqualTo(status))
                    .hasMessageContaining(String.valueOf(status))
                    .hasMessageContaining("GitHub's reason");
        }
    }

    @Test
    @DisplayName("A success with nothing in it is the same exception, not a null somewhere else")
    void anEmptyAnswerIsAFailure() {
        github.failWith(200, "");

        assertThatThrownBy(provider::candidatePool).isInstanceOf(GitHubException.class);
        assertThatThrownBy(() -> provider.close("1", false)).isInstanceOf(GitHubException.class);
    }

    @Test
    @DisplayName("GitHub being unreachable is the same exception, with no status")
    void unreachableHasNoStatus() {
        github.close();

        assertThatThrownBy(() -> provider.close("1", false))
                .isInstanceOfSatisfying(
                        GitHubException.class, e -> assertThat(e.status()).isNull())
                .hasMessageContaining("close issue 1 in acme/shop");
    }

    @Test
    @DisplayName("The token is in no log line and no exception, with every logger at TRACE")
    void theTokenIsNeverLoggedOrThrown(CapturedOutput output) {
        var logging = LoggingSystem.get(getClass().getClassLoader());
        logging.setLogLevel("ROOT", LogLevel.TRACE);
        var thrown = new StringWriter();
        try {
            github.addIssue(1, "One");
            provider.candidatePool();
            provider.comment("1", commentAbout("Sprint Refinement"));
            github.failWith(401, "{\"message\":\"Bad credentials\"}");
            catchThrowable(provider::candidatePool).printStackTrace(new PrintWriter(thrown));
            github.close();
            catchThrowable(provider::candidatePool).printStackTrace(new PrintWriter(thrown));
        } finally {
            logging.setLogLevel("ROOT", LogLevel.INFO);
        }

        // Proves the capture was listening, without which the next line would pass on silence.
        assertThat(output.getAll()).contains("Writing [").doesNotContain(TOKEN);
        assertThat(thrown.toString()).contains("Bad credentials").doesNotContain(TOKEN);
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
                .doesNotContain("github_pat");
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
                .isEqualTo(ProviderHealth.down("cannot read issues in acme/shop: GitHub did not answer"));
    }

    private static MeetingComment commentAbout(String meeting) {
        return GitHubCommentTest.comment(meeting, null);
    }
}
