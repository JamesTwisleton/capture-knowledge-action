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

/** Jev over real HTTP: a ticket is discussed when the passage says its number. The next
 * ticket, and one that is not listed, are left for a person. It costs nothing and is as slow as it is told. */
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
                var tooLong = tooLong(body);
                var answer = (tooLong ? "{\"detail\": {\"error_type\": \"max_tokens_exceeded\"}}" : answer(body))
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(tooLong ? 400 : 200, answer.length);
                exchange.getResponseBody().write(answer);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
    }

    /** Jev's own limits: 64,000 tokens for a request and 32,000 for a question, at 4 characters each, as in English. */
    private static boolean tooLong(byte[] body) {
        return body.length / 4 > 64_000
                || JSON.readTree(body).get("questions").properties().stream()
                        .anyMatch(question -> question.getValue().toString().length() / 4 > 32_000);
    }

    private static String answer(byte[] body) {
        var asked = JSON.readTree(body);
        var passage = asked.get("state").asString();
        var answers = new LinkedHashMap<String, Object>();
        asked.get("questions").properties().forEach(question -> {
            var score = score(passage, question.getValue().get("instructions").asString());
            answers.put(question.getKey(), Map.of("type", "noul", "noul", score));
        });
        return JSON.writeValueAsString(Map.of(
                "model",
                "stand-in",
                "usage",
                Map.of("input_tokens", body.length / 4, "output_tokens", answers.size()),
                "answers",
                answers));
    }

    /** What a perfect judge would say of the meetings in {@link LoadTest}. */
    static double score(String passage, String question) {
        if (question.contains("not in the list below")) {
            return passage.contains("#") ? 0.6 : 0.01;
        }
        var number = Integer.parseInt(question.replaceFirst("(?s).*?\"number\":\"(\\d+)\".*", "$1"));
        return passage.contains("#" + number + " ") ? 0.97 : passage.contains("#" + (number - 1) + " ") ? 0.6 : 0.01;
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
