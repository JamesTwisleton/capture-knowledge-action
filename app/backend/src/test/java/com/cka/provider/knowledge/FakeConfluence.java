package com.cka.provider.knowledge;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * As much of Confluence's REST API v2 as CKA uses, over real HTTP, as its OpenAPI description has it. It
 * refuses what the real one is documented to refuse, as far as CKA could get it wrong: a title used twice in a
 * space or over 255 characters, and a body that is not XML. It gives a page's body only when asked.
 * The rules for titles, and that breaking one is a 400, are assumed: the description does not have them.
 */
class FakeConfluence implements AutoCloseable {

    static final String CLOUD_ID = "11111111-2222-3333-4444-555555555555";
    private static final String API = "/ex/confluence/" + CLOUD_ID + "/wiki/api/v2";
    private static final Map<String, String> SPACES = Map.of("CKA", "101", "OPS", "102");

    private volatile String leftOut;

    /** By ID. What a test changes here is what a person did in Confluence. */
    final Map<String, Map<String, Object>> pages = new ConcurrentSkipListMap<>();

    /** Each request as "METHOD address", in order. */
    final List<String> requests = new CopyOnWriteArrayList<>();

    final List<String> authorizations = new CopyOnWriteArrayList<>();

    private final JsonMapper json = new JsonMapper();
    private final HttpServer server;
    private Integer failWith;
    private String failBody;

    FakeConfluence() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** Every request from now on gets this answer. */
    void failWith(int status, String body) {
        failWith = status;
        failBody = body;
    }

    String bodyOf(String id) {
        return (String) pages.get(id).get("storage");
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var uri = exchange.getRequestURI();
            requests.add(exchange.getRequestMethod() + " " + uri);
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            var query = uri.getQuery() == null
                    ? Map.<String, String>of()
                    : Arrays.stream(uri.getQuery().split("&"))
                            .map(pair -> pair.split("=", 2))
                            .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
            if (failWith != null) {
                respond(exchange, failWith, failBody);
            } else if (uri.getPath().equals(API + "/spaces")) {
                var key = query.get("keys").toUpperCase();
                respond(
                        exchange,
                        200,
                        results(
                                SPACES.containsKey(key)
                                        ? List.of(Map.of("id", SPACES.get(key), "key", key))
                                        : List.of()));
            } else if (uri.getPath().equals(API + "/pages")
                    && exchange.getRequestMethod().equals("POST")) {
                create(exchange, json.readValue(body, Map.class));
            } else if (uri.getPath().equals(API + "/pages")) {
                var ids = List.of(query.get("id").split(","));
                respond(
                        exchange,
                        ids.size() > 250 ? 400 : 200,
                        results(ids.stream()
                                .filter(pages::containsKey)
                                .map(pages::get)
                                .filter(page -> page.get("status").equals(query.get("status")))
                                .limit(Integer.parseInt(query.getOrDefault("limit", "25")))
                                .toList()));
            } else {
                var page = pages.get(uri.getPath().substring((API + "/pages/").length()));
                respond(
                        exchange,
                        page == null ? 404 : 200,
                        page == null ? "{}" : shown(page, "storage".equals(query.get("body-format"))));
            }
        }
    }

    private void create(HttpExchange exchange, Map<?, ?> asked) throws IOException {
        var title = (String) asked.get("title");
        var storage = (String) ((Map<?, ?>) asked.get("body")).get("value");
        var isTaken = pages.values().stream()
                .anyMatch(page -> page.get("status").equals("current")
                        && page.get("spaceId").equals(asked.get("spaceId"))
                        && title.equalsIgnoreCase((String) page.get("title")));
        var isPublished = "current".equals(asked.get("status"))
                && "storage".equals(((Map<?, ?>) asked.get("body")).get("representation"));
        if (!isPublished || isTaken || title.isBlank() || title.length() > 255 || !isXml(storage)) {
            respond(exchange, 400, "{\"errors\":[{\"status\":400,\"title\":\"Not this page\"}]}");
            return;
        }
        var id = String.valueOf(7000 + pages.size());
        var page = new HashMap<String, Object>(Map.of(
                "id",
                id,
                "status",
                "current",
                "title",
                title,
                "spaceId",
                asked.get("spaceId"),
                "storage",
                storage,
                "_links",
                Map.of("base", "https://acme.atlassian.net/wiki", "webui", "/spaces/CKA/pages/" + id + "/Retro")));
        pages.put(id, page);
        respond(exchange, 200, shown(page, false));
    }

    /** From now on, from every answer about one page. */
    void leavesOut(String field) {
        leftOut = field;
    }

    /** With its body only if that was asked for. */
    private String shown(Map<String, Object> page, boolean withBody) {
        var answer = new HashMap<>(page);
        var storage = answer.remove("storage");
        answer.put(
                "body", withBody ? Map.of("storage", Map.of("representation", "storage", "value", storage)) : Map.of());
        answer.remove(leftOut);
        return json.writeValueAsString(answer);
    }

    private static boolean isXml(String storage) {
        try {
            DocumentBuilderFactory.newInstance()
                    .newDocumentBuilder()
                    .parse(new InputSource(new StringReader("<page xmlns:ac=\"ac\">" + storage + "</page>")));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String results(List<?> results) {
        return json.writeValueAsString(Map.of("results", results));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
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
