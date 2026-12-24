package com.cka.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.core.ChainId;
import com.cka.core.Thresholds;
import com.cka.pipeline.CalibrationService;
import com.cka.provider.decision.SqlThresholds;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"cka.provider.eventbus=none", "cka.user-name=Sam", "cka.api.allowed-origin=http://localhost:3000"
        })
@DisplayName("Suggestions can be read and a line moved over HTTP (T23)")
class CalibrationControllerTest {

    private static final JsonMapper JSON = new JsonMapper();

    @LocalServerPort
    private int port;

    @Autowired
    private CalibrationService calibration;

    @Autowired
    private SqlThresholds thresholds;

    @Autowired
    private JdbcOperations jdbc;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-calibration-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void evidenceForTheExample() {
        jdbc.update("DELETE FROM action");
        jdbc.update("DELETE FROM unmatched_mention");
        jdbc.update("DELETE FROM audit_entry");
        jdbc.update("UPDATE action_threshold SET mention = 0.9, mention_floor = 0.5, mention_moved_at = NULL,"
                + " mention_floor_moved_at = NULL");
        var now = System.currentTimeMillis();
        for (var i = 0; i < 36; i++) {
            jdbc.update("""
                    INSERT INTO action (pipeline_id, chain_id, type, work_item_id, excerpt, confidence, threshold,
                        provider, model, created_at, state, decided_by, decided_at, decided_in_bulk)
                    VALUES ('default', ?, 'COMMENT', '149', 'x', 0.72, 0.9, 'anthropic', 'm', 1, 'APPLIED', 'Sam', ?, 0)""", ChainId.next().toString(), now);
        }
        for (var i = 0; i < 11; i++) {
            jdbc.update("""
                    INSERT INTO unmatched_mention (pipeline_id, chain_id, excerpt, confidence, threshold, provider,
                        model, found_at, state, decided_by, decided_at)
                    VALUES ('default', ?, 'x', 0.64, 0.5, 'anthropic', 'm', 1, ?, 'Sam', ?)""", ChainId.next().toString(), i == 0 ? "DISMISSED" : "LINKED", now);
        }
    }

    @Test
    @DisplayName("Suggestions are the agreed JSON, cautions included, and reading them moves nothing")
    void suggestions() throws Exception {
        var response = send(get("/api/suggestions"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(response.body())).isEqualTo(example("suggestions.json"));
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:3000");
        assertThat(JSON.readTree(send(get("/api/thresholds")).body())).isEqualTo(example("thresholds.json"));
    }

    @Test
    @DisplayName("35 decisions are too few unless CKA_CALIBRATION_MINIMUM_DECISIONS says otherwise")
    void theMinimumIs36AndASetting() throws Exception {
        jdbc.update("DELETE FROM action WHERE id = (SELECT max(id) FROM action)");

        assertThat(JSON.readTree(send(get("/api/suggestions")).body()).findValuesAsString("kind"))
                .containsExactly("CHANGE_MODEL");
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("CKA_CALIBRATION_MINIMUM_DECISIONS=20")
                .run(app -> assertThat(app.getEnvironment().getProperty("cka.calibration.minimum-decisions"))
                        .isEqualTo("20"));
    }

    @Test
    @DisplayName("Moving a line answers with all of them, and is recorded under the installation's name")
    void moves() throws Exception {
        var request = example("thresholds-request.json").toString();

        var response =
                send(put("?person=Mallory", request.replace("}", ",\"person\":\"Mallory\",\"decidedBy\":\"Mallory\"}"))
                        .header("X-Forwarded-User", "Mallory"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:3000");
        assertThat(JSON.readTree(response.body()))
                .isEqualTo(JSON.readTree("{\"mention\":0.7,\"mentionFloor\":0.5,\"close\":0.9}"));
        assertThat(JSON.readTree(send(get("/api/thresholds")).body())).isEqualTo(JSON.readTree(response.body()));
        assertThat(jdbc.queryForObject("SELECT decider_name FROM audit_entry", String.class))
                .isEqualTo("Sam");
    }

    @Test
    @DisplayName("The floor can be moved as well")
    void movesTheFloor() throws Exception {
        assertThat(send(put("", "{\"mentionFloor\":0.6,\"from\":0.5}")).statusCode())
                .isEqualTo(200);

        assertThat(thresholds.current("default").mentionFloor()).isEqualTo(0.6);
    }

    @ParameterizedTest
    @DisplayName("A request that is not one possible move is refused with a reason, and nothing moves")
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            value = {
                "{}                                              | 400",
                "{\"mention\":0.7}                               | 400",
                "{\"mention\":0.7,\"mentionFloor\":0.6,\"from\":0.9} | 400",
                "{\"close\":0.7,\"from\":0.9}                    | 400",
                "{\"mention\":0.7,\"close\":0.7,\"from\":0.9}      | 400",
                "{\"mention\":1.5,\"from\":0.9}                  | 400",
                "{\"mention\":-0.1,\"from\":0.9}                 | 400",
                "{\"mention\":\"NaN\",\"from\":0.9}              | 400",
                "{\"mention\":\"low\",\"from\":0.9}              | 400",
                "{\"mention\":0.4,\"from\":0.9}                  | 409",
                "{\"mention\":0.7,\"from\":0.8}                  | 409",
                "{\"mentionFloor\":0.95,\"from\":0.5}            | 409"
            })
    void refuses(String body, int status) throws Exception {
        var response = send(put("", body));

        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(JSON.readTree(response.body()).get("detail").asString()).isNotBlank();
        assertNothingMoved();
    }

    @ParameterizedTest
    @DisplayName("A form on another website cannot move a line")
    @ValueSource(strings = {"text/plain", "application/x-www-form-urlencoded"})
    void aFormIsRefused(String type) throws Exception {
        var request = put("", example("thresholds-request.json").toString()).setHeader("Content-Type", type);

        assertThat(send(request).statusCode()).isEqualTo(415);
        assertNothingMoved();
    }

    @Test
    @DisplayName("With no name configured no line moves, and the refusal says what to set")
    void withoutANameNothingMoves() {
        var nameless = new CalibrationController(calibration, new DecidingPerson(" "));

        assertThatThrownBy(() -> nameless.move(new CalibrationController.Move(0.7, null, 0.9, null)))
                .hasMessageContaining("503")
                .hasMessageContaining("CKA_USER_NAME");
        assertThatThrownBy(() -> nameless.move(new CalibrationController.Move(null, 0.6, 0.5, null)))
                .hasMessageContaining("CKA_USER_NAME");
        assertNothingMoved();
    }

    private void assertNothingMoved() {
        assertThat(thresholds.current("default"))
                .isEqualTo(Thresholds.builder()
                        .mention(0.9)
                        .mentionFloor(0.5)
                        .close(0.9)
                        .build());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_entry", Integer.class))
                .isZero();
    }

    private static JsonNode example(String name) throws IOException {
        try (var file = new ClassPathResource("api/" + name).getInputStream()) {
            return JSON.readTree(file.readAllBytes());
        }
    }

    private HttpRequest.Builder get(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Origin", "http://localhost:3000");
    }

    private HttpRequest.Builder put(String query, String body) {
        return get("/api/thresholds" + query)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
