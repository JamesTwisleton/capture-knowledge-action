package com.cka.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.testsupport.Browser;
import java.net.http.HttpRequest;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END,
            "cka.mcp.assistant-key=" + AssistantKeyTest.KEY,
            // Tomcat is left out: at TRACE it prints every header of every request.
            "logging.level.com.cka=TRACE",
            "logging.level.org.springframework.security=TRACE",
            "logging.level.org.springframework.web=TRACE",
            "logging.level.org.springframework.ai=TRACE",
            "logging.level.org.springaicommunity=TRACE",
            "logging.level.io.modelcontextprotocol=TRACE"
        })
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("An assistant needs CKA's key, and the key opens nothing else")
class AssistantKeyTest {

    static final String KEY = "made-up-for-this-test-0123456789";

    @TempDir
    private static Path directory;

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
    }

    private static HttpRequest.Builder listTools(Browser caller) {
        return caller.to("/mcp")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"));
    }

    private int status(HttpRequest.Builder request) {
        return new Browser(port).send(request).statusCode();
    }

    private HttpRequest.Builder listTools() {
        return listTools(new Browser(port));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer ", "bearer "})
    @DisplayName("The right key is let in")
    void rightKey(String scheme) {
        assertThat(status(listTools().header("Authorization", scheme + KEY))).isEqualTo(200);
    }

    @Test
    @DisplayName("No key is refused")
    void noKey() {
        assertThat(status(listTools())).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Bearer another-key-of-the-same-shape-0123456789",
                "Bearer " + KEY + "x",
                "Bearer " + KEY + ".more",
                "Bearer " + KEY + ".",
                "Bearer .",
                "Bearer assistant." + KEY,
                "Bearer",
                "Bearer ",
                "Basic " + KEY,
                KEY
            })
    @DisplayName("A wrong or badly formed key is refused, and never crashes")
    void wrongKey(String header) {
        assertThat(status(listTools().header("Authorization", header))).isEqualTo(401);
    }

    @Test
    @DisplayName("Two keys are refused even when one is right")
    void twoKeys() {
        assertThat(status(listTools()
                        .header("Authorization", "Bearer " + KEY)
                        .header("Authorization", "Bearer another-key-of-the-same-shape-0123456789")))
                .isEqualTo(401);
    }

    @Test
    @DisplayName("A key anywhere but the header is refused, because addresses end up in logs")
    void keyInTheAddress() {
        assertThat(status(new Browser(port)
                        .to("/mcp?key=" + KEY + "&access_token=" + KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))))
                .isEqualTo(401);
    }

    @Test
    @DisplayName("Being signed in, even as an administrator, does not replace the key")
    void signedInIsNotEnough() {
        var administrator = new Browser(port).signInAsLocal("made-up-for-this-test");

        assertThat(administrator.get("/api/me").statusCode()).isEqualTo(200);
        assertThat(administrator.send(listTools(administrator)).statusCode()).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/me", "/api/captures/unstored", "/actuator/flyway", "/mcp/", "/mcp/message", "/sse"})
    @DisplayName("The key opens nothing but /mcp")
    void keyOpensNothingElse(String path) {
        assertThat(status(new Browser(port).to(path).header("Authorization", "Bearer " + KEY)))
                .isEqualTo(401);
    }

    @Test
    @DisplayName("The key cannot approve settings (T25)")
    void keyApprovesNothing() {
        // With a forged-request token, so that what refuses it is the missing sign-in.
        var approval = new Browser(port)
                .openSignInPage()
                .change("POST", "/api/configuration/proposals/1/approve", "{}", "Authorization", "Bearer " + KEY);

        assertThat(approval.statusCode()).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://evil.example", "null", "http://localhost:PORT"})
    @DisplayName("Another website is refused even with the key, and so is one posing as CKA's own address")
    void otherWebsites(String origin) {
        // Spring's cross-origin rule refuses the first two. The last is what CKA sees when a website
        // points its own name at this computer, and only mcp-security's Origin check refuses it.
        assertThat(status(listTools()
                        .header("Authorization", "Bearer " + KEY)
                        .header("Origin", origin.replace("PORT", String.valueOf(port)))))
                .isEqualTo(403);
    }

    @Test
    @DisplayName(
            "CKA, Spring and the MCP libraries never log the key, whether it is right, badly formed or used on the wrong path")
    void neverLogged(CapturedOutput log) {
        status(listTools().header("Authorization", "Bearer " + KEY));
        status(listTools().header("Authorization", "Bearer " + KEY + ".more"));
        status(new Browser(port).to("/api/me").header("Authorization", "Bearer " + KEY));

        assertThat(log.getAll()).contains("Securing POST /mcp").doesNotContain(KEY);
    }
}
