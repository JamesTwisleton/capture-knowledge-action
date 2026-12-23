package com.cka.provider.workitem;

import com.cka.core.WorkItem;
import com.cka.provider.ProviderHealth;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
import org.springframework.http.HttpMethod;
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
    private final String repositoryUrl;
    private final String issuesUrl;
    private final GitHubIssueMapper mapper;
    private final RestClient github;

    public GitHubWorkItemProvider(
            @Value("${cka.workitem.github.api-url}") String apiUrl,
            @Value("${cka.workitem.github.repository}") String repository,
            @Value("${cka.workitem.github.token}") String token) {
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

    /** Open and closed, because a closed issue still gets discussed. */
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
        var url = issueUrl(workItemId, doing) + "/comments";
        if (everyPage(doing, url + "?per_page=100", Body[].class).stream()
                .anyMatch(existing ->
                        existing.body() != null && GitHubComment.isAbout(comment.meeting(), existing.body()))) {
            log.info("Issue {} already has this meeting's comment", workItemId);
            return;
        }
        attempt(
                doing,
                () -> github.post()
                        .uri(URI.create(url))
                        .body(new Body(GitHubComment.text(comment)))
                        .retrieve()
                        .toBodilessEntity());
    }

    @Override
    public void close(String workItemId) {
        var doing = "close issue " + workItemId;
        var url = issueUrl(workItemId, doing);
        attempt(
                doing,
                () -> github.patch()
                        .uri(URI.create(url))
                        .body(Map.of("state", "closed"))
                        .retrieve()
                        .toBodilessEntity());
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
     * The address of an issue that is about to be changed. The identifier may come from a model or
     * a person, so it must be a number, and must not be a pull request's: GitHub numbers the two
     * together and would accept either.
     */
    private String issueUrl(String workItemId, String doing) {
        if (!workItemId.matches("[0-9]+")) {
            throw new GitHubException("Not a GitHub issue number: \"" + workItemId + "\"", null, null);
        }
        var url = issuesUrl + "/" + workItemId;
        var issue = read(doing, url, GitHubIssue.class).getBody();
        if (issue.pullRequest() != null) {
            throw new GitHubException("Could not " + doing + ": it is a pull request", null, null);
        }
        return url;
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
}
