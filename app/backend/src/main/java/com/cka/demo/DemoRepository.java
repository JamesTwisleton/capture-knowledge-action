package com.cka.demo;

import com.cka.provider.workitem.GitHubComment;
import com.cka.provider.workitem.GitHubWorkItemProvider;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;

/**
 * The demo repository, and the only thing in this package that writes to GitHub.
 *
 * <p>{@link #afterEveryCheck} is the only way to get one, so nothing can be written until every
 * check has passed. Demo mode itself is checked by {@link DemoReset}, which does not exist without it.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class DemoRepository {

    /** Added on GitHub by a person. CKA's token cannot: topics need Administration access. */
    static final String TOPIC = "cka-demo-resettable";

    private static final String SQLITE = "jdbc:sqlite:";

    private final GitHubWorkItemProvider github;
    private final long pauseAfterWriteMillis;

    /** Those already there. The one numbered 1 is first and none is missing. */
    private final List<Issue> issues;

    static DemoRepository afterEveryCheck(
            GitHubWorkItemProvider github,
            long pauseAfterWriteMillis,
            String requestedRepository,
            String databaseUrl,
            String vault) {
        require(
                isDemoData(databaseUrl, vault),
                "the database and the vault are not both directly inside data/demo, so they may be the real ones");
        require(
                github.repository().equals(requestedRepository),
                "the request does not name " + github.repository() + ", the repository CKA is set up for");

        var repository = github.send("read the repository", HttpMethod.GET, "", null, Repository.class);
        require(repository.isPrivate(), github.repository() + " is not private");
        require(
                repository.topics() != null && repository.topics().contains(TOPIC),
                github.repository() + " does not have the topic " + TOPIC);

        var issues =
                github.list("list the issues", "/issues?state=all&direction=asc&per_page=100", Issue[].class).stream()
                        .sorted(Comparator.comparingInt(Issue::number))
                        .toList();
        for (int i = 0; i < issues.size(); i++) {
            var issue = issues.get(i);
            require(issue.isSeeded(), "issue or pull request " + issue.number() + " was not made by CKA's seeding");
            require(issue.number() == i + 1, "issue " + (i + 1) + " is missing, and its number cannot be used again");
        }
        return new DemoRepository(github, pauseAfterWriteMillis, issues);
    }

    /** T19 keeps the demo's data in {@code data/demo}, on the host and in the container alike. */
    private static boolean isDemoData(String databaseUrl, String vault) {
        if (!databaseUrl.startsWith(SQLITE)) {
            return false;
        }
        var directory = directoryOf(databaseUrl.substring(SQLITE.length()));
        return directory.endsWith(Path.of("data", "demo")) && directory.equals(directoryOf(vault));
    }

    private static Path directoryOf(String path) {
        return Path.of(path).toAbsolutePath().normalize().getParent();
    }

    private static void require(boolean passed, String reason) {
        if (!passed) {
            throw new IllegalStateException("Demo reset refused, and nothing was changed: " + reason + ".");
        }
    }

    /** Creates the issue if it is not there yet, then corrects whatever differs from the seed file. */
    void restore(SeedIssue seed) {
        var issue = seed.number() <= issues.size() ? issues.get(seed.number() - 1) : create(seed);
        if (!issue.matches(seed)) {
            write(
                    "restore issue " + seed.number(),
                    HttpMethod.PATCH,
                    "/issues/" + seed.number(),
                    Map.of(
                            "title", seed.title(),
                            "body", seed.markedBody(),
                            "labels", seed.labels(),
                            "state", seed.state()),
                    Void.class);
        }
    }

    private Issue create(SeedIssue seed) {
        var created = write(
                "create issue " + seed.number(),
                HttpMethod.POST,
                "/issues",
                Map.of("title", seed.title(), "body", seed.markedBody(), "labels", seed.labels()),
                Issue.class);
        if (created.number() != seed.number()) {
            throw new IllegalStateException("Seeding stopped: GitHub numbered an issue " + created.number()
                    + " that has to be " + seed.number() + ". Numbers are never used again, so " + github.repository()
                    + " cannot hold the demo. Start again with a new, empty repository.");
        }
        return created;
    }

    void deleteCkasComments() {
        github.list("list the comments", "/issues/comments?per_page=100", Comment[].class).stream()
                .filter(comment -> GitHubComment.isCkas(comment.body()))
                .forEach(comment -> write(
                        "delete comment " + comment.id(),
                        HttpMethod.DELETE,
                        "/issues/comments/" + comment.id(),
                        null,
                        Void.class));
    }

    private <T> T write(String doing, HttpMethod method, String path, Object body, Class<T> answer) {
        var answered = github.send(doing, method, path, body, answer);
        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(pauseAfterWriteMillis));
        return answered;
    }

    private record Repository(@JsonProperty("private") boolean isPrivate, List<String> topics) {}

    /** GitHub lists pull requests as issues too, and one of those never carries the marker. */
    private record Issue(int number, String title, String body, String state, List<Label> labels) {

        boolean isSeeded() {
            return body != null && body.strip().endsWith(SeedIssue.marker(number));
        }

        boolean matches(SeedIssue seed) {
            return title.equals(seed.title())
                    && seed.markedBody().equals(body)
                    && state.equals(seed.state())
                    && labels.stream()
                            .map(Label::name)
                            .collect(Collectors.toSet())
                            .equals(Set.copyOf(seed.labels()));
        }
    }

    private record Label(String name) {}

    private record Comment(long id, String body) {}
}
