package com.cka.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.provider.capture.CapturedItems;
import com.cka.testsupport.Browser;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Through the official Java client, so the handshake and the schemas are checked as well as the answers. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.access.local-password=",
            "cka.api.allowed-origin=" + Browser.FRONT_END,
            "cka.mcp.key=" + AssistantToolsTest.KEY
        })
@DisplayName("What an assistant can ask CKA")
class AssistantToolsTest {

    static final String KEY = "made-up-for-this-test-0123456789";

    @TempDir
    private static Path directory;

    @LocalServerPort
    private int port;

    @Autowired
    private CapturedItems captured;

    private McpSyncClient assistant;

    @DynamicPropertySource
    static void scratchData(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
        registry.add("cka.vault.path", () -> directory.resolve("vault").toString());
    }

    @BeforeEach
    void connect() {
        assistant = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                        .requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + KEY))
                        .build())
                .build();
        assistant.initialize();
    }

    @AfterEach
    void disconnect() {
        assistant.close();
    }

    private McpSchema.CallToolResult call(String tool, Map<String, Object> arguments) {
        return assistant.callTool(
                McpSchema.CallToolRequest.builder(tool).arguments(arguments).build());
    }

    private static void note(String file, String title) throws Exception {
        var vault = Files.createDirectories(directory.resolve("vault"));
        Files.writeString(vault.resolve(file), "---\ntitle: \"" + title + "\"\n---\nWhat was said\n");
    }

    @Test
    @DisplayName("There are two tools, and both say they only read")
    void tools() {
        // Exact, so that a tool which can change something is added here on purpose.
        assertThat(assistant.listTools().tools())
                .allSatisfy(tool -> {
                    assertThat(tool.annotations().readOnlyHint()).isTrue();
                    assertThat(tool.outputSchema()).isNotEmpty();
                })
                .extracting(McpSchema.Tool::name)
                .containsExactlyInAnyOrder("list_failures", "search_meeting_notes");
    }

    @Test
    @DisplayName("A meeting with no note is listed with when it was captured")
    void listFailures() {
        captured.remember("Sprint 14 refinement");
        var capturedAt = captured.unstored().getFirst().capturedAt();

        assertThat(call("list_failures", Map.of()).structuredContent())
                .isEqualTo(Map.of(
                        "meetingsWithoutNotes",
                        List.of(Map.of("title", "Sprint 14 refinement", "capturedAt", capturedAt.toString()))));
    }

    @Test
    @DisplayName("Notes are found by part of their title, whatever the case, and nothing else is returned")
    void searchMeetingNotes() throws Exception {
        note("a.md", "Sprint 14 Refinement");
        note("b.md", "Retro");

        assertThat(call("search_meeting_notes", Map.of("title", "refineMENT")).structuredContent())
                .isEqualTo(Map.of("titles", List.of("Sprint 14 Refinement"), "everyNoteWasRead", true));
    }

    @Test
    @DisplayName("A note that cannot be read is admitted to, so a missing meeting is not taken for proof")
    void unreadableNote() throws Exception {
        note("broken.md", "an \" unclosed quote");

        assertThat(call("search_meeting_notes", Map.of("title", "unclosed")).structuredContent())
                .isEqualTo(Map.of("titles", List.of(), "everyNoteWasRead", false));

        Files.delete(directory.resolve("vault/broken.md"));
    }
}
