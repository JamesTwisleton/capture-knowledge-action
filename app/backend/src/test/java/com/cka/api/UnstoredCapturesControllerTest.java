package com.cka.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.PageReference;
import com.cka.core.event.ContentCaptured;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.FolderWatcher;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.testsupport.Browser;
import com.cka.testsupport.TestProviders;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each test uses its own title, because the class shares one database file as it shares one
 * Spring context.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.capture=test",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END
        })
@Import(TestProviders.class)
@DisplayName("Meetings captured and never stored can be listed and retried over HTTP")
class UnstoredCapturesControllerTest {

    private static final Path DATABASE = temporaryDatabasePath();

    @LocalServerPort
    private int port;

    @Autowired
    private CapturedItems captured;

    @Autowired
    private FailedEvents failed;

    @MockitoBean
    private FolderWatcher watcher;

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
        when(watcher.has(any())).thenReturn(true);
    }

    private HttpResponse<String> retry(String sourceId) {
        return browser.post("/api/captures/unstored/retry", "{\"sourceId\":\"" + sourceId + "\"}");
    }

    @Test
    @DisplayName("An unstored meeting is listed with when it was captured")
    void anUnstoredMeetingIsListed() {
        captured.remember("drive:review", "Sprint Review 2026-11-08");

        var response = browser.get("/api/captures/unstored");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"sourceId\":\"drive:review\",\"title\":\"Sprint Review 2026-11-08\"");
        // An ISO instant, not epoch milliseconds: the front end shows it to a person.
        assertThat(response.body()).containsPattern("\"capturedAt\":\"\\d{4}-\\d{2}-\\d{2}T");
        assertThat(response.body()).doesNotContain("pipeline");
    }

    @Test
    @DisplayName("Retrying an unstored meeting forgets it and not another with its title, so it is captured again")
    void retryingForgetsTheMeeting() {
        captured.remember("drive:a/Design Crit / Mobile", "Design Crit / Mobile");
        captured.remember("drive:b/Design Crit / Mobile", "Design Crit / Mobile");

        var response = retry("drive:a/Design Crit / Mobile");

        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(captured.alreadyCaptured("drive:a/Design Crit / Mobile")).isFalse();
        assertThat(captured.alreadyCaptured("drive:b/Design Crit / Mobile")).isTrue();
    }

    @Test
    @DisplayName("Retrying a meeting that is not unstored is a 404, and its note is not written twice")
    void retryingAStoredMeetingIsNotFound() {
        captured.remember("Stored 2026-11-08", "Stored");
        captured.confirmStored(
                "Stored 2026-11-08",
                PageReference.builder().store("vault").id("1").location("x").build());

        assertThat(retry("Stored 2026-11-08").statusCode()).isEqualTo(404);
        assertThat(retry("Never captured 2026-11-08").statusCode()).isEqualTo(404);
        assertThat(captured.alreadyCaptured("Stored 2026-11-08")).isTrue();
    }

    @Test
    @DisplayName(
            "One whose recording is not in the folder CKA watches now is kept, because nothing would find it (T25)")
    void oneFromAnotherFolder() {
        captured.remember("drive:left", "Left behind");
        when(watcher.has("drive:left")).thenReturn(false);
        assertThat(retry("drive:left").statusCode()).isEqualTo(409);
        when(watcher.has("drive:left")).thenThrow(new IllegalStateException("Drive is down"));

        var response = retry("drive:left");

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(response.body()).contains("cannot find this meeting's recording");
        assertThat(captured.alreadyCaptured("drive:left")).isTrue();
    }

    /** The {@code triage} step is what records that a note was written, so a failed one may have a note. */
    @ParameterizedTest
    @ValueSource(strings = {"summarise", "triage"})
    @DisplayName("One whose step failed is left to the failed steps, so nobody pays for it twice, until dismissed")
    void aFailedOneIsNotOfferedTwice(String step) {
        var title = "Failed " + step;
        var id = "drive:failed/" + step;
        captured.remember(id, title);
        var properties = new MessageProperties();
        properties.setHeader("__TypeId__", "ContentCaptured");
        var event = ContentCaptured.builder()
                .pipelineId("default")
                .chainId(ChainId.next())
                .content(CapturedContent.builder()
                        .sourceId(id)
                        .title(title)
                        .contentType("Unknown")
                        .sourceUri("x")
                        .transcript("Tom: hello.")
                        .build())
                .build();
        failed.add(
                step,
                new Message(new JsonMapper().writeValueAsBytes(event), properties),
                new IllegalStateException("The LLM is down"));

        assertThat(browser.get("/api/captures/unstored").body()).doesNotContain(title);
        assertThat(retry(id).statusCode()).isEqualTo(404);
        assertThat(captured.alreadyCaptured(id)).isTrue();

        failed.dismiss(failed.open("default").getFirst().id());
        assertThat(browser.get("/api/captures/unstored").body()).contains(title);
        assertThat(retry(id).statusCode()).isEqualTo(204);
    }
}
