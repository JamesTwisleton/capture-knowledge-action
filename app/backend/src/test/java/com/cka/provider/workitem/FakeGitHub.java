package com.cka.provider.workitem;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import tools.jackson.databind.json.JsonMapper;

/**
 * GitHub's issues API over real HTTP, holding issues and comments in memory. It serves two items
 * a page however many are asked for, so any test with three proves paging.
 */
public class FakeGitHub implements AutoCloseable {

    private static final int PAGE_SIZE = 2;
    private static final String ISSUES = "/repos/acme/shop/issues";

    /** Put among the comments, it is served as one with no body. */
    static final String NO_BODY = "no body";

    final List<Map<String, Object>> issues = new CopyOnWriteArrayList<>();
    public final Map<String, List<String>> comments = new TreeMap<>();

    /** What has happened to issue 1, oldest first. Every other issue has only been labelled. */
    final List<Map<String, Object>> events = new CopyOnWriteArrayList<>();

    /** Each request as "METHOD path body", in order. */
    final List<String> requests = new CopyOnWriteArrayList<>();

    final List<String> authorizations = new CopyOnWriteArrayList<>();
    final List<String> apiVersions = new CopyOnWriteArrayList<>();

    /** Makes each change it is asked for, and hangs up without answering. */
    volatile boolean loseAnswers;

    private final JsonMapper json = new JsonMapper();
    private final HttpServer server;
    private Integer failWith;
    private boolean onlyWritesFail;
    private String failBody;

    public FakeGitHub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    String issueUrl(int number) {
        return url() + ISSUES + "/" + number;
    }

    /** Every request from now on gets this answer. */
    void failWith(int status, String body) {
        failWith = status;
        failBody = body;
    }

    /** What a token that can only read gets: lists work, and every change is refused. */
    void failWritesWith(int status, String body) {
        onlyWritesFail = true;
        failWith(status, body);
    }

    public void addIssue(int number, String title) {
        issues.add(Map.of("number", number, "title", title));
    }

    /** Reopening is remembered for issue 1 only, on the second page and not the last thing that happened. */
    void setClosed(int number, boolean closed) {
        issues.replaceAll(issue -> {
            if (!issue.get("number").equals(number)) {
                return issue;
            }
            var changed = new HashMap<>(issue);
            changed.put("state", closed ? "closed" : "open");
            return changed;
        });
        if (number == 1 && !closed) {
            Stream.of("labeled", "closed", "reopened", "labeled").forEach(event -> events.add(Map.of("event", event)));
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var path = exchange.getRequestURI().getPath();
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add((exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + body).strip());
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            apiVersions.add(exchange.getRequestHeaders().getFirst("X-GitHub-Api-Version"));
            var isWrite = !exchange.getRequestMethod().equals("GET");
            if (failWith != null && (isWrite || !onlyWritesFail)) {
                respond(exchange, failWith, failBody);
                return;
            }
            var number = path.replaceAll("\\D", "");
            if (path.equals(ISSUES)) {
                respondWithPage(exchange, issues);
            } else if (issue(number) == null) {
                respond(exchange, 404, "{\"message\":\"Not Found\"}");
            } else if (path.equals(ISSUES + "/" + number) && !isWrite) {
                respond(exchange, 200, json.writeValueAsString(issue(number)));
            } else if (path.endsWith("/events")) {
                respondWithPage(exchange, number.equals("1") ? events : List.of(Map.of("event", "labeled")));
            } else if (exchange.getRequestMethod().equals("PATCH")) {
                setClosed(Integer.parseInt(number), body.contains("\"closed\""));
                if (!loseAnswers) {
                    respond(exchange, 200, "{}");
                }
            } else {
                respondToComments(exchange, number, body);
            }
        }
    }

    private Map<String, Object> issue(String number) {
        return issues.stream()
                .filter(issue -> number.equals(String.valueOf(issue.get("number"))))
                .findFirst()
                .orElse(null);
    }

    private void respondToComments(HttpExchange exchange, String number, String body) throws IOException {
        List<String> onIssue;
        synchronized (comments) {
            onIssue = comments.computeIfAbsent(number, key -> new CopyOnWriteArrayList<>());
        }
        if (exchange.getRequestMethod().equals("POST")) {
            onIssue.add((String) json.readValue(body, Map.class).get("body"));
            if (!loseAnswers) {
                respond(exchange, 201, "{}");
            }
        } else {
            respondWithPage(
                    exchange,
                    onIssue.stream()
                            .map(text ->
                                    text.equals(NO_BODY) ? Map.<String, Object>of() : Map.of("body", (Object) text))
                            .toList());
        }
    }

    private void respondWithPage(HttpExchange exchange, List<Map<String, Object>> all) throws IOException {
        var query = exchange.getRequestURI().getQuery();
        var page = query.contains("&page=") ? Integer.parseInt(query.replaceAll(".*&page=", "")) : 1;
        var from = Math.min((page - 1) * PAGE_SIZE, all.size());
        var to = Math.min(from + PAGE_SIZE, all.size());
        if (to < all.size()) {
            var base = url() + exchange.getRequestURI().getPath() + "?per_page=" + PAGE_SIZE + "&page=";
            // GitHub's own shape: several links in one header, "next" not first.
            exchange.getResponseHeaders()
                    .add("Link", "<" + base + 1 + ">; rel=\"first\", <" + base + (page + 1) + ">; rel=\"next\"");
        }
        respond(exchange, 200, json.writeValueAsString(new ArrayList<>(all.subList(from, to))));
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
