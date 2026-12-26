package com.cka.provider.workitem;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Jira Cloud's REST API, version 3, over real HTTP, holding one project's issues in memory. Built from
 * Atlassian's published description of it (25 December 2026), and never compared with a real Jira.
 *
 * <p>It serves two items a page however many are asked for. It is as unhelpful as the description says: a
 * search gives only what it was asked for, listed comments come without their properties, and a move's fields
 * are left out unless they are asked for.
 */
class FakeJira implements AutoCloseable {

    static final String CLOUD = "11111111-2222-3333-4444-555555555555";
    static final String EMAIL = "cka@example.com";

    private static final int PAGE_SIZE = 2;
    private static final String API = "/ex/jira/" + CLOUD + "/rest/api/3";

    static final Status TO_DO = new Status("1", "To Do", "new");
    static final Status DONE = new Status("5", "Done", "done");
    static final Status WONT_DO = new Status("6", "Won't do", "done");

    /** What can be moved to from anywhere. */
    final List<Move> moves = new CopyOnWriteArrayList<>(List.of(
            new Move("11", TO_DO, Map.of()), new Move("51", DONE, Map.of()), new Move("61", WONT_DO, Map.of())));

    final Map<String, Issue> issues = new LinkedHashMap<>();

    /** Each request as "METHOD path body", in order, with the path after the version number. */
    final List<String> requests = new CopyOnWriteArrayList<>();

    /** The project's type. Empty: tickets do not say. */
    volatile String projectType = "software";

    /** Whether comments are left out when they are asked for by id. */
    volatile boolean hidesComments;

    /** Whether lists come back empty, though they say how much there is. */
    volatile boolean hidesPages;

    volatile boolean loseAnswers;

    private final JsonMapper json = new JsonMapper();
    private final HttpServer server;
    private final String authorization;
    private volatile Integer failWith;
    private volatile boolean onlyChangesFail;
    private volatile String failBody;
    private int lastComment = 10_000;

    record Status(String id, String name, String category) {
        Map<String, Object> asJson() {
            return Map.of("id", id, "name", name, "statusCategory", Map.of("key", category));
        }
    }

    /** @param fields what the move's screen asks for, by the field's id */
    record Move(String id, Status to, Map<String, Object> fields) {}

    static final class Issue {
        String key;
        Status status = TO_DO;
        final Map<String, Object> fields = new HashMap<>();
        final List<Map<String, Object>> comments = new CopyOnWriteArrayList<>();
        final List<Object> changes = new CopyOnWriteArrayList<>();
    }

    FakeJira(String token) throws IOException {
        authorization =
                "Basic " + Base64.getEncoder().encodeToString((EMAIL + ":" + token).getBytes(StandardCharsets.UTF_8));
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    Issue add(String summary) {
        var issue = new Issue();
        issue.key = "CKA-" + (issues.size() + 1);
        issue.fields.put("summary", summary);
        issue.fields.put("description", null);
        issue.fields.put("issuetype", Map.of("name", "Task"));
        issues.put(issue.key, issue);
        return issue;
    }

    /** With the entry Jira writes in the issue's history. */
    void move(Issue issue, Status to) {
        change(issue, "status", issue.status.id(), issue.status.name(), to.id());
        issue.status = to;
    }

    /** The value before and after, either of which may be {@code null}. */
    void change(Issue issue, String field, String from, String fromString, String to) {
        var item = new HashMap<String, Object>(Map.of("field", field, "fieldtype", "jira"));
        item.put("from", from);
        item.put("fromString", fromString);
        item.put("to", to);
        issue.changes.add(Map.of("id", "1", "items", List.of(item)));
    }

    /** Every request from now on gets this answer. */
    void failWith(int status, String body) {
        failWith = status;
        failBody = body;
    }

    void failChangesWith(int status, String body) {
        onlyChangesFail = true;
        failWith(status, body);
    }

    /** Searching and asking for comments by id are POSTs that change nothing. */
    static boolean isChange(String request) {
        return request.matches("(?s)POST /issue/.*");
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var uri = exchange.getRequestURI().toString();
            var request = exchange.getRequestMethod() + " " + uri.replace(API, "");
            requests.add((request + " " + body).strip());
            if (failWith != null && (isChange(request) || !onlyChangesFail)) {
                respond(exchange, failWith, failBody);
            } else if (!uri.startsWith(API)
                    || !authorization.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{\"message\":\"Unauthorized\"}");
            } else {
                answer(exchange, request, body.isEmpty() ? null : json.readTree(body));
            }
        }
    }

    private void answer(HttpExchange exchange, String request, JsonNode body) throws IOException {
        if (request.equals("POST /search/jql")) {
            search(exchange, body);
        } else if (request.startsWith("POST /comment/list")) {
            var ids = new ArrayList<String>();
            // Documented as numbers, though a comment gives its id as a string.
            body.path("ids").forEach(id -> ids.add(id.isNumber() ? id.asString() : "refused"));
            if (ids.contains("refused") || ids.size() > 1000) {
                respond(exchange, 400, "{\"errorMessages\":[\"A thousand numbers at most\"]}");
                return;
            }
            var found = issues.values().stream()
                    .flatMap(issue -> issue.comments.stream())
                    .filter(comment -> ids.contains(comment.get("id")) && !hidesComments)
                    .map(comment -> request.endsWith("?expand=properties") ? comment : without(comment, "properties"))
                    .toList();
            respond(exchange, 200, Map.of("values", found, "total", found.size(), "isLast", true));
        } else if (request.equals("GET /project/CKA/statuses")) {
            var all = Stream.of(TO_DO, DONE, WONT_DO).map(Status::asJson).toList();
            respond(exchange, 200, List.of(Map.of("name", "Task", "statuses", all)));
        } else if (request.equals("GET /project/CKA")) {
            respond(exchange, 200, Map.of("key", "CKA", "projectTypeKey", projectType));
        } else if (request.matches("\\w+ /issue/CKA-\\d+\\b.*")) {
            var issue = issues.get(request.replaceAll("\\w+ /issue/(CKA-\\d+).*", "$1"));
            if (issue == null) {
                respond(exchange, 404, "{\"errorMessages\":[\"Issue does not exist or you do not have permission\"]}");
            } else {
                answer(exchange, request.replaceFirst("/issue/CKA-\\d+", ""), body, issue);
            }
        } else {
            respond(exchange, 404, "{\"errorMessages\":[\"No such thing\"]}");
        }
    }

    private void answer(HttpExchange exchange, String request, JsonNode body, Issue issue) throws IOException {
        if (request.startsWith("GET ?fields=")) {
            respond(
                    exchange,
                    200,
                    only(issue, List.of(request.replace("GET ?fields=", "").split(","))));
        } else if (request.startsWith("GET /comment?")) {
            respondWithPage(
                    exchange,
                    "comments",
                    issue.comments.stream()
                            .map(comment -> without(comment, "properties"))
                            .toList());
        } else if (request.startsWith("GET /changelog?")) {
            respondWithPage(exchange, "values", issue.changes);
        } else if (request.startsWith("GET /transitions")) {
            var found = moves.stream()
                    .map(move -> {
                        var asJson = new HashMap<String, Object>(Map.of(
                                "id", move.id(), "name", "Move", "to", move.to().asJson()));
                        if (request.endsWith("?expand=transitions.fields")) {
                            asJson.put("fields", move.fields());
                        }
                        return asJson;
                    })
                    .toList();
            respond(exchange, 200, Map.of("transitions", found));
        } else if (request.equals("POST /comment")) {
            var comment = new HashMap<String, Object>(json.convertValue(body, Map.class));
            synchronized (this) {
                comment.put("id", String.valueOf(++lastComment));
            }
            issue.comments.add(comment);
            changed(exchange, 201);
        } else if (request.equals("POST /transitions")) {
            var id = body.path("transition").path("id").asString("");
            var move = moves.stream().filter(one -> one.id().equals(id)).findFirst();
            if (move.isEmpty() || !move.get().fields().isEmpty()) {
                respond(exchange, 400, "{\"errorMessages\":[\"It is not possible to make this move\"]}");
            } else {
                move(issue, move.get().to());
                changed(exchange, 204);
            }
        } else {
            respond(exchange, 404, "{\"errorMessages\":[\"No such thing\"]}");
        }
    }

    private void search(HttpExchange exchange, JsonNode body) throws IOException {
        if (!body.path("jql").asString("").startsWith("project = \"CKA\"")) {
            respond(exchange, 400, "{\"errorMessages\":[\"Unbounded JQL queries are not allowed here\"]}");
            return;
        }
        var wanted = new ArrayList<String>();
        body.path("fields").forEach(field -> wanted.add(field.asString()));
        var from = Integer.parseInt(body.path("nextPageToken").asString("0"));
        var all = List.copyOf(issues.values());
        var to = Math.min(from + PAGE_SIZE, all.size());
        var answer = new HashMap<String, Object>(Map.of(
                "issues",
                all.subList(from, to).stream()
                        .map(issue -> wanted.isEmpty() ? Map.of("id", "1") : only(issue, wanted))
                        .toList(),
                "isLast",
                to == all.size()));
        if (to < all.size()) {
            answer.put("nextPageToken", String.valueOf(to));
        }
        respond(exchange, 200, answer);
    }

    private Map<String, Object> only(Issue issue, List<String> wanted) {
        var fields = new HashMap<>(issue.fields);
        fields.put("status", issue.status.asJson());
        fields.put("project", projectType.isEmpty() ? null : Map.of("key", "CKA", "projectTypeKey", projectType));
        fields.keySet().retainAll(wanted);
        return Map.of("id", "1", "key", issue.key, "fields", fields);
    }

    private static Map<String, Object> without(Map<String, Object> all, String name) {
        var rest = new HashMap<>(all);
        rest.remove(name);
        return rest;
    }

    private void respondWithPage(HttpExchange exchange, String name, List<?> all) throws IOException {
        var from = Math.min(
                Integer.parseInt(exchange.getRequestURI().getQuery().replaceAll(".*startAt=", "")), all.size());
        var to = hidesPages ? from : Math.min(from + PAGE_SIZE, all.size());
        respond(
                exchange,
                200,
                Map.of("startAt", from, "maxResults", PAGE_SIZE, "total", all.size(), name, all.subList(from, to)));
    }

    /** Whatever was asked for has been done by now. */
    private void changed(HttpExchange exchange, int status) throws IOException {
        if (loseAnswers) {
            return;
        }
        if (status == 204) {
            exchange.sendResponseHeaders(204, -1);
        } else {
            respond(exchange, status, "{}");
        }
    }

    private void respond(HttpExchange exchange, int status, Object body) throws IOException {
        var bytes =
                (body instanceof String text ? text : json.writeValueAsString(body)).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
