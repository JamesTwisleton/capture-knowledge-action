package com.cka.provider.workitem;

import static com.cka.provider.workitem.GitHubIssue.CLOSED;

import com.cka.core.WorkItem;
import com.cka.provider.ProviderHealth;
import io.micrometer.core.instrument.Metrics;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * One GitHub repository's issues (T13): list them, comment on one, close one.
 *
 * <p>Every request that fails or is refused is a {@link GitHubException}. Nothing is retried here:
 * that is a person's choice.
 */
@Slf4j
public class GitHubWorkItemProvider implements WorkItemProvider {

    private static final Pattern NEXT_PAGE = Pattern.compile("<([^>]+)>;\\s*rel=\"next\"");

    /** Enough of GitHub's answer to act on, and not a proxy's whole error page. */
    private static final int MAX_REASON = 300;

    private final String repository;
    private final String repositoryUrl;
    private final String issuesUrl;
    private final GitHubIssueMapper mapper;
    private final RestClient github;

    public GitHubWorkItemProvider(String apiUrl, String repository, String token) {
        require(repository.matches("[\\w.-]+/[\\w.-]+"), "GITHUB_ISSUES_REPOSITORY", "owner/name");
        // Checked here because the JDK's client quotes an invalid header value in its exception.
        require(token.matches("[!-~]+"), "GITHUB_ISSUES_TOKEN", "a fine-grained token");
        this.repository = repository;
        this.repositoryUrl = apiUrl + "/repos/" + repository;
        this.issuesUrl = repositoryUrl + "/issues";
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
                    // The reason is stored and shown, and GitHub, or a proxy before it, may repeat the
                    // token. Reading that much more means one that is cut short is still recognised.
                    var answer = response.getBody().readNBytes(MAX_REASON + token.length());
                    var reason = new String(answer, StandardCharsets.UTF_8).contains(token)
                            ? "(its answer repeated the token)"
                            : new String(answer, 0, Math.min(answer.length, MAX_REASON), StandardCharsets.UTF_8);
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

    /** In lower case, because GitHub does not mind which case a repository is written in. */
    @Override
    public String tracker() {
        var server = repositoryUrl.startsWith("https://api.github.com/")
                ? "github "
                : "github at " + URI.create(repositoryUrl).getAuthority() + " ";
        return (server + repository).toLowerCase(Locale.ROOT);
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
        var issue = issue(workItemId, doing);
        if (hasComment(workItemId, doing, text -> GitHubComment.isAbout(comment, text))) {
            log.info("Issue {} already has this meeting's comment", workItemId);
            return;
        }
        // It was open when the meeting was judged, which can be a while ago.
        if (CLOSED.equals(issue.state())) {
            throw new GitHubException("Could not " + doing + ": it has been closed", null, null);
        }
        post(workItemId, doing, GitHubComment.text(comment));
    }

    /** Looks before it posts, for the reason {@link #comment} gives. One approval is never carried out twice at once. */
    @Override
    public void sayWhyClosed(String workItemId, CloseReason reason) {
        var doing = "say on issue " + workItemId + " why it was closed";
        if (!hasComment(workItemId, doing, text -> GitHubComment.saysWhyClosed(reason.chainId(), text))) {
            post(workItemId, doing, GitHubComment.text(reason));
        }
    }

    private boolean hasComment(String workItemId, String doing, Predicate<String> wanted) {
        return everyPage(doing, issuesUrl + "/" + workItemId + "/comments?per_page=100", Body[].class).stream()
                .anyMatch(existing -> existing.body() != null && wanted.test(existing.body()));
    }

    private void post(String workItemId, String doing, String text) {
        change(
                doing,
                () -> github.post()
                        .uri(URI.create(issuesUrl + "/" + workItemId + "/comments"))
                        .body(new Body(text))
                        .retrieve()
                        .toBodilessEntity());
        Metrics.counter("cka.comments.posted").increment();
    }

    @Override
    public boolean close(String workItemId, boolean retry) {
        var doing = "close issue " + workItemId;
        if (CLOSED.equals(issue(workItemId, doing).state())) {
            return false;
        }
        // Reopened at any time: this computer's clock may be minutes off, so times cannot be compared safely.
        if (retry
                && everyPage(doing, issuesUrl + "/" + workItemId + "/events?per_page=100", Event[].class).stream()
                        .anyMatch(event -> "reopened".equals(event.event()))) {
            throw new GitHubException(
                    "Could not " + doing + ": somebody has reopened it, and a retry never closes a reopened ticket."
                            + " Close it on GitHub, or dismiss this",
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
        } catch (GitHubException e) {
            return ProviderHealth.down("cannot read issues in " + repository + ": GitHub "
                    + (e.status() == null ? "did not answer" : "answered " + e.status()));
        } catch (Exception e) {
            return ProviderHealth.down("cannot read issues in " + repository, e);
        }
    }

    /** The one repository this can reach, as owner/name. */
    public String repository() {
        return repository;
    }

    /** What GitHub says about the repository itself, for the demo's reset (T19). */
    public <T> T details(Class<T> type) {
        return read("read the repository", repositoryUrl, type).getBody();
    }

    /** Every page of a list, for the demo's reset (T19). */
    public <T> List<T> list(String doing, String path, Class<T[]> type) {
        return everyPage(doing, repositoryUrl + path, type);
    }

    /** Only {@code com.cka.demo} may call this and the two below, because it checks the repository first. */
    public <T> T createIssue(Object fields, Class<T> answer) {
        return send("create an issue", HttpMethod.POST, "/issues", fields, answer);
    }

    public <T> T updateIssue(int number, Object fields, Class<T> answer) {
        return send("update issue " + number, HttpMethod.PATCH, "/issues/" + number, fields, answer);
    }

    public void deleteComment(long id) {
        send("delete comment " + id, HttpMethod.DELETE, "/issues/comments/" + id, null, Void.class);
    }

    private <T> T send(String doing, HttpMethod method, String path, Object body, Class<T> answer) {
        return attempt(doing, () -> {
            var request = github.method(method).uri(URI.create(repositoryUrl + path));
            if (body != null) {
                request.body(body);
            }
            return request.retrieve().body(answer);
        });
    }

    /**
     * Reads an issue that is about to be changed. The identifier may come from a model or
     * a person, so it must be a number, and must not be a pull request's: GitHub numbers the two
     * together and would accept either.
     */
    private GitHubIssue issue(String workItemId, String doing) {
        if (!workItemId.matches("[0-9]+")) {
            throw new GitHubException("Not a GitHub issue number: \"" + workItemId + "\"", null, null);
        }
        var issue = read(doing, issuesUrl + "/" + workItemId, GitHubIssue.class).getBody();
        if (issue.pullRequest() != null) {
            throw new GitHubException("Could not " + doing + ": it is a pull request", null, null);
        }
        return issue;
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

    private record Event(String event) {}
}
