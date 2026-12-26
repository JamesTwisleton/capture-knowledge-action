package com.cka.provider.decision.questions;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A model's API on localhost: it returns the queued responses in order and keeps every request, so
 * a test sees the bytes that would have left the building.
 */
class FakeModelServer implements AutoCloseable {

    record Request(String path, Headers headers, JsonNode body) {}

    private record Response(int status, String body) {}

    private final HttpServer server;
    private final Queue<Response> responses = new ArrayDeque<>();
    volatile Duration delay = Duration.ZERO;
    final List<Request> requests = new CopyOnWriteArrayList<>();

    FakeModelServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            var body = new JsonMapper().readTree(exchange.getRequestBody().readAllBytes());
            requests.add(new Request(exchange.getRequestURI().getPath(), exchange.getRequestHeaders(), body));
            LockSupport.parkNanos(delay.toNanos());
            var response = responses.isEmpty() ? new Response(500, "nothing queued") : responses.remove();
            var bytes = response.body().getBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    void willReturn(int status, String body) {
        responses.add(new Response(status, body));
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
