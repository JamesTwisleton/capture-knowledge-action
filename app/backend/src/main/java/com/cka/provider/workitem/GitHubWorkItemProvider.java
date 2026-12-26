package com.cka.provider.workitem;

import static com.cka.provider.workitem.GitHubIssue.CLOSED;

import com.cka.core.WorkItem;
import com.cka.provider.ProviderHealth;
import io.micrometer.core.instrument.Metrics;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

/**
 * One GitHub repository's issues (T13): list them, comment on one, close one.
 *
 * <p>Every request that fails or is refused is a {@link TrackerException}.
 */
@Slf4j
public class GitHubWorkItemProvider implements WorkItemProvider {

    private static final Pattern NEXT_PAGE = Pattern.compile("<([^>]+)>;\\s*rel=\"next\"");

    private final String repository;
    private final String repositoryUrl;
    private final String issuesUrl;
    private final GitHubIssueMapper mapper;
    private final TrackerHttp http;
    private final RestClient github;

    public GitHubWorkItemProvider(String apiUrl, String repository, String token) {
        TrackerHttp.require(repository.matches("[\\w.-]+/[\\w.-]+"), "GITHUB_ISSUES_REPOSITORY", "owner/name");
        // Checked here because the JDK's client quotes an invalid header value in its exception.
        TrackerHttp.require(token.matches("[!-~]+"), "GITHUB_ISSUES_TOKEN", "a fine-grained token");
        this.repository = repository;
        this.repositoryUrl = apiUrl + "/repos/" + repository;
        this.issuesUrl = repositoryUrl + "/issues";
        this.mapper = new GitHubIssueMapper(issuesUrl + "/");
        this.http = new TrackerHttp(
                "GitHub",
                repository,
                headers -> {
                    headers.setBearerAuth(token);
                    headers.set("X-GitHub-Api-Version", "2026-03-10");
                },
                token);
        this.github = http.client();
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
        var url = issuesUrl + "/" + workItemId + "/comments";
        if (everyPage(doing, url + "?per_page=100", Body[].class).stream()
                .anyMatch(existing -> existing.body() != null && GitHubComment.isAbout(comment, existing.body()))) {
            log.info("Issue {} already has this meeting's comment", workItemId);
            return;
        }
        // It was open when the meeting was judged, which can be a while ago.
        if (CLOSED.equals(issue.state())) {
            throw new TrackerException("Could not " + doing + ": it has been closed");
        }
        http.change(doing, github.post().uri(URI.create(url)).body(new Body(GitHubComment.text(comment))));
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
            throw new TrackerException(
                    "Could not " + doing + ": somebody has reopened it, and a retry never closes a reopened ticket."
                            + " Close it on GitHub, or dismiss this");
        }
        http.change(
                doing,
                github.patch().uri(URI.create(issuesUrl + "/" + workItemId)).body(Map.of("state", CLOSED)));
        return true;
    }

    /**
     * Reads one issue rather than the repository, so in a private repository a token without
     * access to issues fails.
     */
    @Override
    public ProviderHealth checkHealth() {
        return http.health(() -> read("read issues", issuesUrl + "?per_page=1", GitHubIssue[].class));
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
        return http.attempt(doing, () -> {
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
            throw new TrackerException("Not a GitHub issue number: \"" + workItemId + "\"");
        }
        var issue = read(doing, issuesUrl + "/" + workItemId, GitHubIssue.class).getBody();
        if (issue.pullRequest() != null) {
            throw new TrackerException("Could not " + doing + ": it is a pull request");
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

    private <T> ResponseEntity<T> read(String doing, String url, Class<T> type) {
        return http.read(doing, type, github.get().uri(URI.create(url)));
    }

    private record Body(String body) {}

    private record Event(String event) {}
}
