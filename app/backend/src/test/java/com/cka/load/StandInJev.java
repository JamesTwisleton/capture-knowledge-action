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
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/** Jev over real HTTP: a ticket is discussed when the passage says its number. The next
 * ticket scores too little to act on, so it is left for a person. It costs nothing and is as slow as it is told. */
class StandInJev implements AutoCloseable {

    private static final JsonMapper JSON = new JsonMapper();
    private static final Pattern SAID = Pattern.compile("#(\\d+)");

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

    /**
     * Jev's limits: 64,000 tokens for a request, and 32,000 for the text with any one question. At 2 bytes a token,
     * which is what CKA allows for; English takes about 4.
     */
    private static boolean tooLong(byte[] body) {
        var asked = JSON.readTree(body);
        var text = asked.get("state").toString().length();
        return body.length / 2 > 64_000
                || asked.get("questions").properties().stream()
                        .anyMatch(question ->
                                (text + question.getValue().toString().length()) / 2 > 32_000);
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
        var said = SAID.matcher(passage).results().map(found -> found.group(1)).toList();
        if (question.contains("not in the list below")) {
            return said.stream().allMatch(number -> question.contains("\"number\":\"" + number + "\"")) ? 0.01 : 0.97;
        }
        var number = Integer.parseInt(question.replaceFirst("(?s).*?\"number\":\"(\\d+)\".*", "$1"));
        return said.contains("" + number) ? 0.97 : said.contains("" + (number - 1)) ? 0.6 : 0.01;
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
