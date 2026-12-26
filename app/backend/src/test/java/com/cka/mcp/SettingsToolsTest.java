package com.cka.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cka.testsupport.Browser;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.http.HttpRequest;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** With a real assistant's client on one side and a signed-in person's browser on the other. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.capture=none",
            "cka.provider.llm=none",
            "cka.provider.decision=none",
            "cka.provider.workitem=none",
            "cka.llm.api-key=",
            "cka.workitem.github.token=made-up-github-token",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END,
            "cka.mcp.assistant-key=" + SettingsToolsTest.KEY
        })
@DisplayName("An assistant proposes settings, and only a person can approve them (T25)")
class SettingsToolsTest {

    static final String KEY = "made-up-for-this-test-0123456789";

    private static final String PHRASE = "cka.decision.trigger-phrase";
    private static final String PROPOSALS = "/api/configuration/proposals";
    private static final JsonMapper JSON = new JsonMapper();

    @TempDir
    private static Path directory;

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcOperations jdbc;

    private McpSyncClient assistant;
    private Browser person;

    @DynamicPropertySource
    static void scratchData(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
        registry.add("cka.vault.path", () -> directory.resolve("vault").toString());
    }

    @BeforeEach
    void connect() {
        jdbc.update("DELETE FROM configuration_proposal");
        assistant = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                        .requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + KEY))
                        .build())
                .build();
        assistant.initialize();
        person = new Browser(port).signInAsLocal("made-up-for-this-test");
    }

    @AfterEach
    void disconnect() {
        assistant.close();
    }

    private McpSchema.CallToolResult call(String tool, Map<String, Object> arguments) {
        return assistant.callTool(
                McpSchema.CallToolRequest.builder(tool).arguments(arguments).build());
    }

    private JsonNode json(String tool, Map<String, Object> arguments) {
        var answer = call(tool, arguments);
        assertThat(answer.isError()).as(answer.content().toString()).isNotEqualTo(true);
        return JSON.valueToTree(answer.structuredContent());
    }

    private String refusal(String tool, Map<String, Object> arguments) {
        var answer = call(tool, arguments);
        assertThat(answer.isError()).as(tool + arguments).isTrue();
        return answer.content().toString();
    }

    private JsonNode propose(String setting, String value) {
        return json("propose_settings", Map.of("changes", Map.of(setting, value)));
    }

    private JsonNode state(long id) {
        return json("get_proposal", Map.of("proposalId", id));
    }

    private JsonNode setting(String name) {
        return json("get_settings", Map.of())
                .path("settings")
                .valueStream()
                .filter(setting -> setting.path("name").asString().equals(name))
                .findFirst()
                .orElseThrow();
    }

    @Test
    @DisplayName("It proposes, the person approves on the page it was given, and it sees that CKA went over")
    void byAsking() {
        var before = setting(PHRASE).path("quotedValue").asString();
        var proposed = propose(PHRASE, "for the duck " + System.nanoTime());
        var id = proposed.path("proposalId").asLong();

        assertThat(proposed.path("state").asString()).isEqualTo("PROPOSED");
        assertThat(proposed.path("page").asString()).isEqualTo(Browser.FRONT_END + "/settings");
        assertThat(proposed.at("/changes/0/quotedFrom").asString()).isEqualTo(before);
        assertThat(setting(PHRASE).path("quotedValue").asString())
                .as("nothing changed")
                .isEqualTo(before);
        assertThat(JSON.readTree(person.get(PROPOSALS + "/" + id).body())
                        .path("proposedBy")
                        .asString())
                .isEqualTo("an assistant for local");

        assertThat(person.post(PROPOSALS + "/" + id + "/approve", "{}").statusCode())
                .isEqualTo(200);
        await().untilAsserted(
                        () -> assertThat(state(id).path("state").asString()).isEqualTo("SWITCHED"));
        assertThat(setting(PHRASE).path("quotedValue").asString()).startsWith("for the duck");
        assertThat(refusal("discard_proposal", Map.of("proposalId", id))).contains("approved already");
    }

    @Test
    @DisplayName("Its key does not open the page's own way to approve")
    void itCannotApprove() {
        var id = propose(PHRASE, "close it").path("proposalId").asLong();

        var answer = new Browser(port)
                .send(new Browser(port)
                        .to(PROPOSALS + "/" + id + "/approve")
                        .header("Authorization", "Bearer " + KEY)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}")));

        assertThat(answer.statusCode()).isIn(401, 403);
        assertThat(state(id).path("state").asString()).isEqualTo("PROPOSED");
    }

    @Test
    @DisplayName("It learns which keys are not set by name only, and can propose neither a key nor an address")
    void keys() {
        var settings = json("get_settings", Map.of());

        assertThat(settings.toString()).doesNotContain("made-up-github-token", "github.token", "vault", "http");
        assertThat(settings.path("keysNotSet").valueStream().map(JsonNode::asString))
                .contains("cka.llm.api-key");
        assertThat(setting("cka.provider.workitem").path("choices").toString()).isEqualTo("[\"none\",\"github\"]");
        assertThat(setting("cka.workitem.github.repository").path("expects").asString())
                .isEqualTo("owner/name");
        for (var name : new String[] {"cka.llm.api-key", "cka.jev.url", "cka.llm.model"}) {
            assertThat(refusal("propose_settings", Map.of("changes", Map.of(name, "sk-ant-made-up-key-0123456789"))))
                    .doesNotContain("sk-ant");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM configuration_proposal", Integer.class))
                .isZero();
    }

    @Test
    @DisplayName("A person is told which file lacks a key, and an assistant is not")
    void aRefusalNamesNoFile() {
        var changes = Map.of("cka.provider.llm", "langchain4j");

        assertThat(person.post(PROPOSALS, JSON.writeValueAsString(Map.of("changes", changes)))
                        .body())
                .contains("app/data/secrets");
        assertThat(refusal("propose_settings", Map.of("changes", changes)))
                .contains("a key is not set")
                .doesNotContain("app/");
    }

    @Test
    @DisplayName("It cannot bury a person under proposals, and withdrawing one makes room")
    void notTooMany() {
        long last = 0;
        for (var i = 0; i < 5; i++) {
            last = propose(PHRASE, "phrase " + i).path("proposalId").asLong();
        }
        assertThat(refusal("propose_settings", Map.of("changes", Map.of(PHRASE, "one more"))))
                .contains("5 proposals");
        assertThat(person.post(PROPOSALS, "{\"changes\":{\"" + PHRASE + "\":\"mine\"}}")
                        .statusCode())
                .isEqualTo(200);

        assertThat(json("discard_proposal", Map.of("proposalId", last))
                        .path("state")
                        .asString())
                .isEqualTo("DISCARDED");
        propose(PHRASE, "one more");
    }

    @Test
    @DisplayName("It cannot withdraw what a person proposed, and is told where a person can")
    void notMine() {
        var theirs = JSON.readTree(person.post(PROPOSALS, "{\"changes\":{\"" + PHRASE + "\":\"mine\"}}")
                        .body())
                .path("id")
                .asLong();

        assertThat(refusal("discard_proposal", Map.of("proposalId", theirs)))
                .contains("Only a person", Browser.FRONT_END + "/settings");
        assertThat(state(theirs).path("state").asString()).isEqualTo("PROPOSED");
    }
}
