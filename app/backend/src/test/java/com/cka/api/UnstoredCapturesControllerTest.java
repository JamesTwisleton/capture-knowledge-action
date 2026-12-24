package com.cka.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.event.ContentCaptured;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.testsupport.Browser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each test uses its own title, because the class shares one database file as it shares one
 * Spring context.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END
        })
@DisplayName("Meetings captured and never stored can be listed and retried over HTTP")
class UnstoredCapturesControllerTest {

    private static final Path DATABASE = temporaryDatabasePath();

    @LocalServerPort
    private int port;

    @Autowired
    private CapturedItems captured;

    @Autowired
    private FailedEvents failed;

    private Browser browser;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static Path temporaryDatabasePath() {
        try {
            return Files.createTempDirectory("cka-api-test").resolve("cka.db");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @BeforeEach
    void signIn() {
        browser = new Browser(port).signInAsLocal("made-up-for-this-test");
    }

    private HttpResponse<String> retry(String title) {
        return browser.post("/api/captures/unstored/retry", "{\"title\":\"" + title + "\"}");
    }

    @Test
    @DisplayName("An unstored meeting is listed with when it was captured")
    void anUnstoredMeetingIsListed() {
        captured.remember("Sprint Review 2026-11-08");

        var response = browser.get("/api/captures/unstored");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"title\":\"Sprint Review 2026-11-08\"");
        // An ISO instant, not epoch milliseconds: the front end shows it to a person.
        assertThat(response.body()).containsPattern("\"capturedAt\":\"\\d{4}-\\d{2}-\\d{2}T");
        assertThat(response.body()).doesNotContain("pipeline");
    }

    @Test
    @DisplayName("Retrying an unstored meeting forgets it, so the next poll captures it again")
    void retryingForgetsTheMeeting() {
        captured.remember("Design Crit / Mobile 2026-11-08");

        var response = retry("Design Crit / Mobile 2026-11-08");

        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(captured.alreadyCaptured("Design Crit / Mobile 2026-11-08")).isFalse();
    }

    @Test
    @DisplayName("Retrying a meeting that is not unstored is a 404, and its note is not written twice")
    void retryingAStoredMeetingIsNotFound() {
        captured.remember("Stored 2026-11-08");
        captured.confirmStored("Stored 2026-11-08");

        assertThat(retry("Stored 2026-11-08").statusCode()).isEqualTo(404);
        assertThat(retry("Never captured 2026-11-08").statusCode()).isEqualTo(404);
        assertThat(captured.alreadyCaptured("Stored 2026-11-08")).isTrue();
    }

    @Test
    @DisplayName("One whose summary failed is left to the failed steps, so nobody pays for it twice, until dismissed")
    void aFailedOneIsNotOfferedTwice() throws Exception {
        var title = "Failed 2026-11-08";
        captured.remember(title);
        var properties = new MessageProperties();
        properties.setHeader("__TypeId__", "ContentCaptured");
        var event = ContentCaptured.builder()
                .pipelineId("default")
                .chainId(ChainId.next())
                .content(CapturedContent.builder()
                        .title(title)
                        .contentType("Unknown")
                        .sourceUri("x")
                        .transcript("Tom: hello.")
                        .build())
                .build();
        failed.add(
                "summarise",
                new Message(new JsonMapper().writeValueAsBytes(event), properties),
                new IllegalStateException("The LLM is down"));

        assertThat(browser.get("/api/captures/unstored").body()).doesNotContain(title);
        assertThat(retry(title).statusCode()).isEqualTo(404);
        assertThat(captured.alreadyCaptured(title)).isTrue();

        failed.dismiss(failed.open("default").getFirst().id());
        assertThat(browser.get("/api/captures/unstored").body()).contains(title);
        assertThat(retry(title).statusCode()).isEqualTo(204);
    }
}
