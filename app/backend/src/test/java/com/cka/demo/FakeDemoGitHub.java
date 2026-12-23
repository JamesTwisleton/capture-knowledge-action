package com.cka.demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import tools.jackson.databind.json.JsonMapper;

/**
 * One GitHub repository over real HTTP that remembers what is written to it. It numbers issues
 * itself, as GitHub does, and never uses a number twice. Starts as a demo repository that passes
 * every check and is empty.
 */
class FakeDemoGitHub implements AutoCloseable {

    static final String REPOSITORY = "acme/cka-demo";

    private static final String ROOT = "/repos/" + REPOSITORY;
    private static final int PAGE_SIZE = 15;

    final Map<String, Object> repository =
            new HashMap<>(Map.of("private", true, "topics", List.of("other", "cka-demo-resettable")));
    final Map<Integer, Map<String, Object>> issues = new TreeMap<>();
    final Map<Integer, String> comments = new TreeMap<>();
    int nextNumber = 1;

    /** Every request that is not a GET, as "METHOD path". Holds those that were refused too. */
    final List<String> writes = new CopyOnWriteArrayList<>();

    final List<String> reads = new CopyOnWriteArrayList<>();

    /** The write to fail, counting from 1, and whether it is carried out before the answer is lost. */
    int failingWrite;

    boolean failingWriteArrives;

    /** GitHub does this, without an error, to a token that may not set labels. */
    boolean dropsLabels;

    private final JsonMapper json = new JsonMapper();
    private final HttpServer server;

    FakeDemoGitHub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** One line for each issue, so that two states can be compared and a difference read. */
    synchronized List<String> state() {
        return issues.values().stream()
                .map(issue -> issue.get("number") + " | " + issue.get("title") + " | " + issue.get("body") + " | "
                        + names(issue.get("labels")) + " | " + issue.get("state"))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static List<String> names(Object labels) {
        return ((List<Map<String, String>>) labels)
                .stream().map(label -> label.get("name")).sorted().toList();
    }

    synchronized int addIssue(Map<String, Object> fields) {
        var issue = new HashMap<String, Object>(Map.of("number", nextNumber, "state", "open", "labels", List.of()));
        issue.putAll(fields);
        issues.put(nextNumber, issue);
        return nextNumber++;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var method = exchange.getRequestMethod();
            var path = exchange.getRequestURI().getPath();
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (method.equals("GET")) {
                reads.add(path);
                read(exchange, path);
                return;
            }
            writes.add(method + " " + path);
            var fails = writes.size() == failingWrite;
            if (fails && !failingWriteArrives) {
                respond(exchange, 403, Map.of("message", "You have exceeded a secondary rate limit"));
                return;
            }
            var answer = write(method, path, body);
            if (!fails) {
                respond(exchange, method.equals("DELETE") ? 204 : 200, answer);
            }
        }
    }

    private void read(HttpExchange exchange, String path) throws IOException {
        switch (path) {
            case ROOT -> respond(exchange, 200, repository);
            case ROOT + "/issues" -> {
                // As GitHub does: newest first, and closed issues left out unless asked for.
                var all = exchange.getRequestURI().getQuery().contains("state=all");
                respondWithPage(
                        exchange,
                        new TreeMap<>(issues)
                                .descendingMap().values().stream()
                                        .filter(issue ->
                                                all || issue.get("state").equals("open"))
                                        .toList());
            }
            case ROOT + "/issues/comments" ->
                respondWithPage(
                        exchange,
                        comments.entrySet().stream()
                                .map(FakeDemoGitHub::idAndBody)
                                .toList());
            default -> respond(exchange, 404, Map.of("message", "Not Found"));
        }
    }

    /** Not {@code Map.of}, because a body can be null. */
    private static Map<String, Object> idAndBody(Map.Entry<Integer, String> comment) {
        var fields = new HashMap<String, Object>(Map.of("id", comment.getKey()));
        fields.put("body", comment.getValue());
        return fields;
    }

    @SuppressWarnings("unchecked")
    private synchronized Object write(String method, String path, String body) {
        if (method.equals("POST") && path.equals(ROOT + "/issues")) {
            return issues.get(addIssue(asGitHubHolds(json.readValue(body, Map.class))));
        }
        var id = Integer.parseInt(path.replaceAll(".*/", ""));
        if (method.equals("DELETE") && path.equals(ROOT + "/issues/comments/" + id)) {
            comments.remove(id);
            return null;
        }
        if (method.equals("PATCH") && path.equals(ROOT + "/issues/" + id)) {
            issues.get(id).putAll(asGitHubHolds(json.readValue(body, Map.class)));
            return issues.get(id);
        }
        throw new IllegalStateException("No such request: " + method + " " + path);
    }

    /** Labels are sent as names and come back as objects. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> asGitHubHolds(Map<String, Object> sent) {
        sent.computeIfPresent(
                "labels",
                (key, names) -> ((List<String>) names)
                        .stream()
                                .map(name -> Map.of("name", name, "color", "ededed"))
                                .collect(Collectors.toList()));
        if (dropsLabels) {
            sent.remove("labels");
        }
        return sent;
    }

    private void respondWithPage(HttpExchange exchange, List<? extends Map<String, ?>> all) throws IOException {
        var query = exchange.getRequestURI().getQuery();
        var page = query.contains("&page=") ? Integer.parseInt(query.replaceAll(".*&page=", "")) : 1;
        var from = (page - 1) * PAGE_SIZE;
        var to = Math.min(from + PAGE_SIZE, all.size());
        if (to < all.size()) {
            var next = url() + exchange.getRequestURI().toString().replaceAll("&page=.*", "") + "&page=" + (page + 1);
            exchange.getResponseHeaders().add("Link", "<" + next + ">; rel=\"next\"");
        }
        respond(exchange, 200, all.subList(from, to));
    }

    private void respond(HttpExchange exchange, int status, Object answer) throws IOException {
        var bytes = answer == null ? new byte[0] : json.writeValueAsBytes(answer);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
