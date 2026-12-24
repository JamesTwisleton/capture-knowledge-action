package com.cka.load;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.json.JsonMapper;

/** Jev over real HTTP: a ticket is discussed when the passage says its number. It costs nothing and is as slow as it is told. */
class StandInJev implements AutoCloseable {

    private static final JsonMapper JSON = new JsonMapper();

    final AtomicInteger requests = new AtomicInteger();
    final AtomicLong bytes = new AtomicLong();
    volatile Duration delay = Duration.ZERO;

    private final HttpServer server;

    StandInJev() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            try (exchange) {
                var body = exchange.getRequestBody().readAllBytes();
                requests.incrementAndGet();
                bytes.addAndGet(body.length);
                Thread.sleep(delay);
                var answer = answer(body).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, answer.length);
                exchange.getResponseBody().write(answer);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
    }

    private static String answer(byte[] body) {
        var asked = JSON.readTree(body);
        var passage = asked.get("state").asString();
        var answers = new LinkedHashMap<String, Object>();
        asked.get("questions").properties().forEach(question -> {
            var text = question.getValue().get("instructions").asString();
            var number = text.replaceFirst("(?s).*?\"number\":\"(\\d+)\".*", "$1");
            var discussed = !text.contains("not in the list below") && passage.contains("#" + number + " ");
            answers.put(question.getKey(), Map.of("type", "noul", "noul", discussed ? 0.97 : 0.01));
        });
        return JSON.writeValueAsString(Map.of(
                "model",
                "stand-in",
                "usage",
                Map.of("input_tokens", body.length / 4, "output_tokens", answers.size()),
                "answers",
                answers));
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
