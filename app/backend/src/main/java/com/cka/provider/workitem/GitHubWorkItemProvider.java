package com.cka.provider.workitem;

import static com.cka.provider.workitem.GitHubIssue.CLOSED;

import com.cka.core.WorkItem;
import com.cka.provider.ProviderHealth;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * One GitHub repository's issues (T13): list them, comment on one, close one.
 *
 * <p>Every request that fails or is refused is a {@link GitHubException}. Nothing is retried here;
 * T17 decides that.
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "cka.provider", name = "workitem", havingValue = "github")
public class GitHubWorkItemProvider implements WorkItemProvider {

    private static final Pattern NEXT_PAGE = Pattern.compile("<([^>]+)>;\\s*rel=\"next\"");

    /** Enough of GitHub's answer to act on, and not a proxy's whole error page. */
    private static final int MAX_REASON = 300;

    private final String repository;
    private final String issuesUrl;
    private final GitHubIssueMapper mapper;
    private final RestClient github;
    private final Clock clock;

    GitHubWorkItemProvider(
            @Value("${cka.workitem.github.api-url}") String apiUrl,
            @Value("${cka.workitem.github.repository}") String repository,
            @Value("${cka.workitem.github.token}") String token,
            Clock clock) {
        require(repository.matches("[\\w.-]+/[\\w.-]+"), "GITHUB_ISSUES_REPOSITORY", "owner/name");
        // Checked here because the JDK's client quotes an invalid header value in its exception.
        require(token.matches("[!-~]+"), "GITHUB_ISSUES_TOKEN", "a fine-grained token");
        this.repository = repository;
        this.clock = clock;
        this.issuesUrl = apiUrl + "/repos/" + repository + "/issues";
        this.mapper = new GitHubIssueMapper(issuesUrl + "/");
        var http = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        http.setReadTimeout(Duration.ofSeconds(30));
        this.github = RestClient.builder()
                .requestFactory(http)
                .defaultHeaders(headers -> headers.setBearerAuth(token))
                .defaultHeader("X-GitHub-Api-Version", "2026-03-10")
                // Not only 4xx and 5xx: a renamed repository answers 301, and a comment posted to
                // one would otherwise be lost and look posted.
                .defaultStatusHandler(status -> !status.is2xxSuccessful(), (request, response) -> {
                    var reason = new String(response.getBody().readNBytes(MAX_REASON), StandardCharsets.UTF_8);
                    var status = response.getStatusCode().value();
                    throw new GitHubException("GitHub answered " + status + ": " + reason, status, null);
                })
                .build();
    }

    private static void require(boolean valid, String variable, String expected) {
        if (!valid) {
            throw new IllegalStateException("Set " + variable + " in app/.env to " + expected
                    + ", or set CKA_PROVIDER_WORKITEM=none to start the stack without work items.");
        }
    }

    /** Open and closed: without the closed ones, a mention of one would look like a ticket that does not exist. */
    @Override
    public List<WorkItem> candidatePool() {
        // Oldest first, so an issue opened while the pages are read lands at the end.
        return everyPage("list the issues", issuesUrl + "?state=all&direction=asc&per_page=100", GitHubIssue[].class)
                .stream()
                .filter(issue -> issue.pullRequest() == null)
                .map(mapper::toWorkItem)
                .toList();
    }

    /**
     * Looks for this meeting's comment before posting. That makes a repeated delivery or a second
     * capture harmless, and a retry after a timeout safe: the first attempt may have arrived.
     *
     * <p>Synchronized because looking and posting are two requests. Two CKA processes on one
     * repository could still both post.
     */
    @Override
    public synchronized void comment(String workItemId, MeetingComment comment) {
        var doing = "comment on issue " + workItemId;
        var issue = issue(workItemId, doing).getBody();
        var url = issuesUrl + "/" + workItemId + "/comments";
        if (everyPage(doing, url + "?per_page=100", Body[].class).stream()
                .anyMatch(existing ->
                        existing.body() != null && GitHubComment.isAbout(comment.meeting(), existing.body()))) {
            log.info("Issue {} already has this meeting's comment", workItemId);
            return;
        }
        // It was open when the meeting was judged, which can be a while ago.
        if (CLOSED.equals(issue.state())) {
            throw new GitHubException("Could not " + doing + ": it has been closed", null, null);
        }
        change(
                doing,
                () -> github.post()
                        .uri(URI.create(url))
                        .body(new Body(GitHubComment.text(comment)))
                        .retrieve()
                        .toBodilessEntity());
    }

    @Override
    public boolean close(String workItemId, Instant agreedAt) {
        var doing = "close issue " + workItemId;
        var answer = issue(workItemId, doing);
        if (CLOSED.equals(answer.getBody().state())) {
            return false;
        }
        var agreed =
                onGitHubsClock(agreedAt, clock.instant(), answer.getHeaders().getDate());
        if (everyPage(doing, issuesUrl + "/" + workItemId + "/events?per_page=100", Event[].class).stream()
                .anyMatch(event ->
                        "reopened".equals(event.event()) && !event.createdAt().isBefore(agreed))) {
            throw new GitHubException(
                    "Could not " + doing + ": it was reopened after closing it was agreed. "
                            + "If it should still be closed, close it on GitHub",
                    null,
                    null);
        }
        change(
                doing,
                () -> github.patch()
                        .uri(URI.create(issuesUrl + "/" + workItemId))
                        .body(Map.of("state", CLOSED))
                        .retrieve()
                        .toBodilessEntity());
        return true;
    }

    /**
     * This computer's clock may be minutes off, so what counts is how long ago it was. GitHub gives whole
     * seconds, and so does this, which makes anything in the same second count as later.
     *
     * @param gitHubsNow the {@code Date} of an answer that has just come, in milliseconds
     */
    static Instant onGitHubsClock(Instant then, Instant now, long gitHubsNow) {
        return Instant.ofEpochMilli(gitHubsNow)
                .minus(Duration.between(then, now))
                .truncatedTo(ChronoUnit.SECONDS);
    }

    /**
     * Reads one issue rather than the repository, so in a private repository a token without
     * access to issues fails.
     */
    @Override
    public ProviderHealth checkHealth() {
        try {
            attempt(
                    "read issues",
                    () -> github.get()
                            .uri(URI.create(issuesUrl + "?per_page=1"))
                            .retrieve()
                            .toBodilessEntity());
            return ProviderHealth.up("can read issues in " + repository + "; permission to write is not checked");
        } catch (Exception e) {
            return ProviderHealth.down(e.getMessage());
        }
    }

    /**
     * Reads an issue that is about to be changed. The identifier may come from a model or
     * a person, so it must be a number, and must not be a pull request's: GitHub numbers the two
     * together and would accept either.
     */
    private ResponseEntity<GitHubIssue> issue(String workItemId, String doing) {
        if (!workItemId.matches("[0-9]+")) {
            throw new GitHubException("Not a GitHub issue number: \"" + workItemId + "\"", null, null);
        }
        var answer = read(doing, issuesUrl + "/" + workItemId, GitHubIssue.class);
        if (answer.getBody().pullRequest() != null) {
            throw new GitHubException("Could not " + doing + ": it is a pull request", null, null);
        }
        return answer;
    }

    /** Follows GitHub's own link to each next page, as its documentation asks. */
    private <T> List<T> everyPage(String doing, String firstPage, Class<T[]> type) {
        var found = new ArrayList<T>();
        var next = firstPage;
        while (next != null) {
            var response = read(doing, next, type);
            found.addAll(Arrays.asList(response.getBody()));
            var links = NEXT_PAGE.matcher(String.join(",", response.getHeaders().getOrEmpty(HttpHeaders.LINK)));
            next = links.find() ? links.group(1) : null;
        }
        return found;
    }

    /** One GET, whose answer always has a body. */
    private <T> ResponseEntity<T> read(String doing, String url, Class<T> type) {
        var response = attempt(
                doing, () -> github.get().uri(URI.create(url)).retrieve().toEntity(type));
        if (response.getBody() == null) {
            throw new GitHubException("Could not " + doing + ": GitHub's answer was empty", null, null);
        }
        return response;
    }

    /** One request that changes something. GitHub may have done it although its answer was lost, or was a 5xx. */
    private void change(String doing, Supplier<?> request) {
        try {
            attempt(doing, request);
        } catch (GitHubException e) {
            throw e.status() != null && e.status() < 500
                    ? e
                    : new GitHubException(e.getMessage() + ". It " + MAY_BE_DONE, e.status(), e);
        }
    }

    /** Runs one request, and says what was being attempted if it fails. */
    private <T> T attempt(String doing, Supplier<T> request) {
        var could = "Could not " + doing + " in " + repository + ". ";
        try {
            return request.get();
        } catch (GitHubException e) {
            throw new GitHubException(could + e.getMessage(), e.status(), e);
        } catch (RestClientException e) {
            throw new GitHubException(could + e.getMessage(), null, e);
        }
    }

    private record Body(String body) {}

    private record Event(
            String event, @JsonProperty("created_at") Instant createdAt) {}
}
