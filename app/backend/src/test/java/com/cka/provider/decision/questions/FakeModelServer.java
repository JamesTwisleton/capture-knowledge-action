package com.cka.provider.decision.questions;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.LockSupport;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A model's API on localhost: it returns the queued responses in order and keeps every request, so
 * a test sees the bytes that would have left the building.
 */
public class FakeModelServer implements AutoCloseable {

    public record Request(String path, Headers headers, JsonNode body) {}

    private record Response(int status, String body, Map<String, String> headers) {}

    private final HttpServer server;
    private final Queue<Response> responses = new ConcurrentLinkedQueue<>();
    public volatile Duration delay = Duration.ZERO;
    volatile Duration bodyDelay = Duration.ZERO;
    public final List<Request> requests = new CopyOnWriteArrayList<>();

    public FakeModelServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            var body = json(new String(exchange.getRequestBody().readAllBytes()));
            requests.add(new Request(exchange.getRequestURI().getPath(), exchange.getRequestHeaders(), body));
            LockSupport.parkNanos(delay.toNanos());
            var response = responses.isEmpty() ? new Response(500, "nothing queued", Map.of()) : responses.remove();
            var bytes = response.body().getBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            response.headers().forEach(exchange.getResponseHeaders()::add);
            exchange.sendResponseHeaders(response.status(), bytes.length);
            LockSupport.parkNanos(bodyDelay.toNanos());
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    public void willReturn(int status, String body) {
        willReturn(status, body, Map.of());
    }

    void willReturn(int status, String body, Map<String, String> headers) {
        responses.add(new Response(status, body, headers));
    }

    static JsonNode json(String text) {
        return new JsonMapper().readTree(text);
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
