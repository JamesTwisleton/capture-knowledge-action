package com.cka.provider.workitem;

import static java.util.Objects.requireNonNull;

import com.cka.core.WorkItem;
import com.cka.provider.ProviderHealth;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;

/**
 * One Jira Cloud project's issues (T24): list them, comment on one, move one to the status that counts as
 * closed here.
 *
 * <p>Written from Atlassian's published description of its REST API, version 3. It has not met a real Jira.
 */
@Slf4j
public class JiraWorkItemProvider implements WorkItemProvider {

    /** The most that {@code /comment/list} takes. */
    private static final int COMMENTS_AT_ONCE = 1000;

    private final String project;
    private final String closeStatus;
    private final String api;
    private final JiraIssueMapper mapper;
    private final TrackerHttp http;

    /**
     * @param cloudId     the site's id, which a token limited to some scopes needs in its address
     * @param closeStatus the name of the status that closing moves an issue to
     * @param email       the account the token belongs to
     */
    public JiraWorkItemProvider(
            String apiUrl, String cloudId, String project, String closeStatus, String email, String token) {
        TrackerHttp.require(cloudId.matches("[0-9a-fA-F-]{36}"), "JIRA_CLOUD_ID", "your site's cloud ID");
        TrackerHttp.require(project.matches("[A-Z][A-Z0-9_]+"), "JIRA_PROJECT", "a project's key, such as CKA");
        TrackerHttp.require(!closeStatus.isBlank(), "JIRA_CLOSE_STATUS", "the status that closing moves a ticket to");
        TrackerHttp.require(email.matches("[!-~&&[^:]]+@[!-~&&[^:]]+"), "JIRA_EMAIL", "the token's account");
        TrackerHttp.require(token.matches("[!-~]+"), "JIRA_TOKEN", "an API token with scopes");
        this.project = project;
        this.closeStatus = closeStatus.strip();
        this.api = apiUrl + "/ex/jira/" + cloudId + "/rest/api/3";
        this.mapper = new JiraIssueMapper(this.closeStatus);
        var basic = HttpHeaders.encodeBasicAuth(email, token, StandardCharsets.UTF_8);
        this.http = new TrackerHttp("Jira", project, headers -> headers.setBasicAuth(basic), token, basic);
    }

    /**
     * Open and closed. Jira's search can be seconds or minutes behind, which is why {@link #comment} and
     * {@link #close} read the issue itself.
     */
    @Override
    public List<WorkItem> candidatePool() {
        var doing = "list the issues";
        var search = new HashMap<String, Object>(Map.of(
                "jql",
                "project = \"" + project + "\" ORDER BY created ASC",
                "fields",
                List.of(JiraIssue.FIELDS.split(",")),
                "maxResults",
                100));
        var found = new ArrayList<WorkItem>();
        Found page;
        do {
            page = http.read(
                            doing,
                            Found.class,
                            http.client().post().uri(uri("/search/jql")).body(search))
                    .getBody();
            page.issues().stream().map(mapper::toWorkItem).forEach(found::add);
            search.put("nextPageToken", page.nextPageToken());
        } while (page.nextPageToken() != null && !Boolean.TRUE.equals(page.isLast()));
        if (found.isEmpty()) {
            // Jira may treat a caller it does not know as anonymous, and find nothing. This tells the two apart.
            readProject();
        }
        return found;
    }

    /**
     * Looks for this meeting's comment before posting. That makes a repeated delivery or a second
     * capture harmless, and a retry after a timeout safe: the first attempt may have arrived.
     *
     * <p>Synchronized because looking and posting are two requests. Two CKA processes on one
     * project could still both post.
     */
    @Override
    public synchronized void comment(String workItemId, MeetingComment comment) {
        var doing = "comment on " + workItemId;
        var issue = issue(workItemId, doing);
        if (hasOneAbout(comment, workItemId, doing)) {
            log.info("{} already has this meeting's comment", workItemId);
            return;
        }
        // It was open when the meeting was judged, which can be a while ago.
        if (mapper.isClosed(issue.fields().status())) {
            throw new TrackerException("Could not " + doing + ": it has been closed");
        }
        // Jira shows a comment made this way to the customer, and describes no way to ask it not to.
        var in = issue.fields().project();
        var type = in == null ? null : in.projectTypeKey();
        if (type == null || List.of("service_desk", "customer_service").contains(type)) {
            throw new TrackerException("Could not " + doing + ": it is in a service project, or Jira does not say,"
                    + " and customers there would see what CKA writes. Comment on it yourself");
        }
        http.change(
                doing,
                http.client()
                        .post()
                        .uri(uri("/issue/" + workItemId + "/comment"))
                        .body(JiraComment.of(comment)));
    }

    /** Listing an issue's comments leaves out their properties, so those are asked for by the comments' ids. */
    private boolean hasOneAbout(MeetingComment comment, String workItemId, String doing) {
        var ids = everyPage(
                doing, start -> "/issue/" + workItemId + "/comment?maxResults=100&startAt=" + start, Comments.class);
        for (var from = 0; from < ids.size(); from += COMMENTS_AT_ONCE) {
            var some = ids.subList(from, Math.min(from + COMMENTS_AT_ONCE, ids.size())).stream()
                    .map(Comment::id)
                    .toList();
            var details = http.read(
                            doing,
                            Details.class,
                            http.client()
                                    .post()
                                    .uri(uri("/comment/list?expand=properties"))
                                    .body(Map.of("ids", some)))
                    .getBody()
                    .values();
            if (details.stream()
                    .anyMatch(one -> one.properties() != null && JiraComment.isAbout(comment, one.properties()))) {
                return true;
            }
            if (details.size() < some.size()) {
                // The one that is missing may be this meeting's, and posting again cannot be undone.
                throw new TrackerException(
                        "Could not " + doing + ": Jira did not show every comment, so this meeting's may be there");
            }
        }
        return false;
    }

    /**
     * Moves the issue to the configured status. Which moves there are depends on where it is now and on the
     * team's workflow, so Jira is asked each time.
     */
    @Override
    public boolean close(String workItemId, boolean retry) {
        var doing = "close " + workItemId;
        if (mapper.isClosed(issue(workItemId, doing).fields().status())) {
            return false;
        }
        var move = moveToClosed(workItemId, doing);
        if (retry && wasReopened(workItemId, move.to().id(), doing)) {
            throw new TrackerException("Could not " + doing
                    + ": somebody has reopened it, and a retry never closes a reopened ticket."
                    + " Close it in Jira, or dismiss this");
        }
        http.change(
                doing,
                http.client()
                        .post()
                        .uri(uri("/issue/" + workItemId + "/transitions"))
                        .body(Map.of("transition", Map.of("id", move.id()))));
        return true;
    }

    private Transition moveToClosed(String workItemId, String doing) {
        var moves = get(doing, "/issue/" + workItemId + "/transitions?expand=transitions.fields", Transitions.class)
                .transitions();
        var there = moves.stream()
                .filter(move -> closeStatus.equalsIgnoreCase(move.to().name()))
                .toList();
        if (there.isEmpty()) {
            throw new TrackerException(
                    "Could not " + doing + ": Jira offers no move from its status to \"" + closeStatus
                            + "\", which is JIRA_CLOSE_STATUS. It offers "
                            + (moves.isEmpty()
                                    ? "none, so perhaps the token's account may not move issues"
                                    : moves.stream()
                                            .map(move -> "\"" + move.to().name() + "\"")
                                            .distinct()
                                            .collect(Collectors.joining(", "))));
        }
        return there.stream()
                .filter(move -> move.missing().isEmpty())
                .findFirst()
                .orElseThrow(() -> new TrackerException("Could not " + doing + ": Jira wants "
                        + String.join(", ", there.getFirst().missing()) + " filled in first. Close it in Jira"));
    }

    /**
     * Whether it has ever left a finished status, or lost its resolution, which is what is left when the status
     * has since been deleted. At any time: this computer's clock may be minutes off, so times cannot be
     * compared safely.
     */
    private boolean wasReopened(String workItemId, String closedStatusId, String doing) {
        var finished = Stream.concat(
                        Stream.of(closedStatusId),
                        Arrays.stream(get(doing, "/project/" + project + "/statuses", StatusesOfType[].class))
                                .flatMap(type -> type.statuses().stream())
                                .filter(mapper::isClosed)
                                .map(JiraIssue.Status::id))
                .toList();
        return everyPage(
                        doing,
                        start -> "/issue/" + workItemId + "/changelog?maxResults=100&startAt=" + start,
                        Changes.class)
                .stream()
                .flatMap(change -> change.items().stream())
                .anyMatch(item -> "status".equals(item.field()) && finished.contains(item.from())
                        || "resolution".equals(item.field()) && item.from() != null && item.to() == null);
    }

    @Override
    public ProviderHealth checkHealth() {
        return http.health(this::readProject);
    }

    private void readProject() {
        get("read the project", "/project/" + project, JiraIssue.Project.class);
    }

    /**
     * Reads an issue that is about to be changed. The identifier may come from a model or a person, so it must be
     * this project's. Jira follows an issue that was moved to another project, so its answer is checked too.
     */
    private JiraIssue issue(String workItemId, String doing) {
        if (!workItemId.matches(project + "-[1-9][0-9]*")) {
            throw new TrackerException("Not an issue of the Jira project " + project + ": \"" + workItemId + "\"");
        }
        var issue = get(doing, "/issue/" + workItemId + "?fields=" + JiraIssue.FIELDS, JiraIssue.class);
        if (!workItemId.equals(issue.key())) {
            throw new TrackerException("Could not " + doing + ": it has been moved, and is now " + issue.key());
        }
        return issue;
    }

    private <T> List<T> everyPage(String doing, IntFunction<String> path, Class<? extends Page<T>> type) {
        var found = new ArrayList<T>();
        Page<T> page;
        do {
            page = get(doing, path.apply(found.size()), type);
            found.addAll(page.items());
        } while (!page.items().isEmpty());
        if (page.total() != null && found.size() < page.total()) {
            // What is missing may be this meeting's comment, or somebody reopening the ticket.
            throw new TrackerException(
                    "Could not " + doing + ": Jira gave " + found.size() + " of " + page.total() + " " + page.what());
        }
        return found;
    }

    private <T> T get(String doing, String path, Class<T> type) {
        return http.read(doing, type, http.client().get().uri(uri(path))).getBody();
    }

    private URI uri(String path) {
        return URI.create(api + path);
    }

    private record Found(List<JiraIssue> issues, String nextPageToken, Boolean isLast) {
        Found {
            requireNonNull(issues);
        }
    }

    private interface Page<T> {
        List<T> items();

        /** Atlassian calls it both the number there are and the number in this page. */
        Integer total();

        String what();
    }

    private record Comments(List<Comment> comments, Integer total) implements Page<Comment> {
        Comments {
            requireNonNull(comments);
        }

        @Override
        public String what() {
            return "comments";
        }

        @Override
        public List<Comment> items() {
            return comments;
        }
    }

    private record Comment(Long id, List<JiraComment.Property> properties) {}

    private record Details(List<Comment> values) {
        Details {
            requireNonNull(values);
        }
    }

    private record Transitions(List<Transition> transitions) {
        Transitions {
            requireNonNull(transitions);
        }
    }

    private record Transition(String id, JiraIssue.Status to, Map<String, Field> fields) {
        Transition {
            requireNonNull(to);
        }

        /** The names of what a person would have to fill in. */
        List<String> missing() {
            return Stream.ofNullable(fields)
                    .map(Map::values)
                    .flatMap(Collection::stream)
                    .filter(field -> field.required() && !Boolean.TRUE.equals(field.hasDefaultValue()))
                    .map(Field::name)
                    .toList();
        }
    }

    private record StatusesOfType(List<JiraIssue.Status> statuses) {
        StatusesOfType {
            requireNonNull(statuses);
        }
    }

    /** @param hasDefaultValue may be left out */
    private record Field(String name, boolean required, Boolean hasDefaultValue) {}

    private record Changes(List<Change> values, Integer total) implements Page<Change> {
        Changes {
            requireNonNull(values);
        }

        @Override
        public String what() {
            return "changes";
        }

        @Override
        public List<Change> items() {
            return values;
        }
    }

    private record Change(List<Item> items) {
        Change {
            requireNonNull(items);
        }
    }

    private record Item(String field, String from, String to) {}
}
