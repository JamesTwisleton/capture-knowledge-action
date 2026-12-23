package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * Raw sockets, because an HTTP client writes a correct {@code Host} by itself. Forwarded headers are
 * believed here, as they are behind the production proxy, since that is where one could get past.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.allowed-hosts=cka.example.com, other.example.com",
            "server.forward-headers-strategy=native"
        })
@DisplayName("Only requests addressed to CKA by name are answered")
class AllowedHostsTest {

    @LocalServerPort
    private int port;

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "localhost",
                "localhost:8080",
                "LocalHost",
                "127.0.0.1:8080",
                "[::1]",
                "[::1]:8080",
                "cka.example.com",
                "CKA.Example.com:443",
                "other.example.com"
            })
    @DisplayName("CKA's own names are answered, in any case and with any port")
    void ownName(String host) throws IOException {
        assertThat(get("/actuator/health", "Host: " + host))
                .startsWith("HTTP/1.1 200")
                .contains("\"UP\"");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "evil.example",
                "evil.example:8080",
                "localhost.evil.example",
                "evil.localhost",
                "sub.cka.example.com",
                "localhost.",
                "0.0.0.0",
                "127.1",
                "[::]",
                "backend",
                "none",
                ""
            })
    @DisplayName("any other name is refused")
    void otherName(String host) throws IOException {
        assertThat(get("/actuator/health", "Host: " + host))
                .startsWith("HTTP/1.1 404")
                .doesNotContain("UP");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"/", "/actuator", "/actuator/flyway", "/api/anything", "/error"})
    @DisplayName("every path refuses another name, before the application sees the request")
    void everyPath(String path) throws IOException {
        // Tomcat's own refusal has no body. The application's 404 is a page or JSON.
        assertThat(get(path, "Host: evil.example")).startsWith("HTTP/1.1 404").endsWith("\r\n\r\n");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "X-Forwarded-Host: localhost",
                "Forwarded: host=localhost",
                "X-Forwarded-For: 127.0.0.1\r\nX-Forwarded-Host: localhost\r\nX-Forwarded-Proto: https",
                "X-Forwarded-Server: localhost"
            })
    @DisplayName("a made-up forwarded name does not help")
    void forwardedName(String headers) throws IOException {
        assertThat(get("/actuator/health", "Host: evil.example\r\n" + headers)).startsWith("HTTP/1.1 404");
    }

    @Test
    @DisplayName("no Host, two Hosts, or an address line that disagrees with it are refused")
    void malformed() throws IOException {
        assertThat(get("/actuator/health", "Accept: */*")).startsWith("HTTP/1.1 400");
        assertThat(get("/actuator/health", "Host: localhost\r\nHost: evil.example"))
                .startsWith("HTTP/1.1 400");
        assertThat(get("http://localhost/actuator/health", "Host: evil.example"))
                .startsWith("HTTP/1.1 400");
        assertThat(send("GET /actuator/health HTTP/1.0\r\n\r\n")).startsWith("HTTP/1.1 404");
    }

    private String get(String target, String headers) throws IOException {
        return send("GET " + target + " HTTP/1.1\r\n" + headers + "\r\nConnection: close\r\n\r\n");
    }

    private String send(String request) throws IOException {
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
