package com.cka.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.ChainId;
import com.cka.core.Provenance;
import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.pipeline.TriageService;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.WorkItemProvider;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"cka.provider.eventbus=none", "cka.user-name=Sam", "cka.api.allowed-origin=http://localhost:3000"
        })
@DisplayName("Proposals can be listed, accepted and rejected over HTTP")
class ActionsControllerTest {

    private static final JsonMapper JSON = new JsonMapper();

    @LocalServerPort
    private int port;

    @Autowired
    private TriageService triage;

    @Autowired
    private TriageStore store;

    @Autowired
    private JdbcOperations jdbc;

    @MockitoBean
    private WorkItemProvider tracker;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-actions-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void twoCloses() {
        List.of("action", "sqlite_sequence").forEach(table -> jdbc.update("DELETE FROM " + table));
        propose("142");
        propose("143");
        when(tracker.close(any())).thenReturn(true);
    }

    @Test
    @DisplayName("The list has the agreed fields, newest first, and can be narrowed")
    void lists() throws Exception {
        var all = send(get("/api/actions").header("Origin", "http://localhost:3000"));

        assertThat(all.statusCode()).isEqualTo(200);
        assertThat(all.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:3000");
        assertThat(ids(all)).containsExactly(2, 1);
        assertThat(JSON.readTree(all.body()).get(0).propertyNames())
                .containsExactlyElementsOf(example("actions.json").get(0).propertyNames());
        assertThat(ids(send(get("/api/actions?limit=1")))).containsExactly(2);
        assertThat(ids(send(get("/api/actions?state=APPLIED")))).isEmpty();
    }

    @Test
    @DisplayName("Accepting answers with the action as it now stands, under the installation's name")
    void accepts() throws Exception {
        var response =
                send(post("/api/actions/accept", example("decide-request.json").toString()));

        assertThat(response.statusCode()).isEqualTo(200);
        var action = JSON.readTree(response.body()).get(0);
        assertThat(action.get("state").asString()).isEqualTo("APPLIED");
        assertThat(action.get("decidedBy").asString()).isEqualTo("Sam");
        verify(tracker).close("142");
        assertThat(ids(send(get("/api/actions?state=PENDING")))).containsExactly(2);
    }

    @Test
    @DisplayName("A request cannot supply the name that goes on a decision")
    void theNameIsNeverTheRequests() throws Exception {
        var response = send(post("/api/actions/reject?person=Mallory&decidedBy=Mallory&userName=Mallory", """
                        {"ids":[1],"person":"Mallory","decidedBy":"Mallory","userName":"Mallory"}""")
                .header("X-Forwarded-User", "Mallory"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"decidedBy\":\"Sam\"").doesNotContain("Mallory");
        assertThat(jdbc.queryForObject("SELECT decider_name FROM audit_entry ORDER BY id DESC LIMIT 1", String.class))
                .isEqualTo("Sam");
    }

    @Test
    @DisplayName("With no name configured nothing can be decided, and the refusal says what to set")
    void withoutANameNothingIsDecided() {
        var nameless = new ActionsController(triage, " ");
        var one = new ActionsController.Decision(List.of(1L));

        for (ThrowingCallable decision :
                List.<ThrowingCallable>of(() -> nameless.accept(one), () -> nameless.reject(one))) {
            assertThatThrownBy(decision).hasMessageContaining("503").hasMessageContaining("CKA_USER_NAME");
        }
        assertThat(nameless.list(ActionState.PENDING, 10)).hasSize(2);
    }

    @Test
    @DisplayName("Nobody is named unless somebody sets the name")
    void nobodyIsNamedByDefault() {
        new ApplicationContextRunner()
                .withInitializer(
                        app -> app.getEnvironment().getPropertySources().remove("systemEnvironment"))
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .run(app -> assertThat(app.getEnvironment().getProperty("cka.user-name"))
                        .isEmpty());
    }

    @Test
    @DisplayName("Without a tracker there are no tickets to list, and accepting is a 503")
    void withoutATracker() {
        var none = new StaticListableBeanFactory().getBeanProvider(WorkItemProvider.class);
        assertThat(new WorkItemsController(none).list()).isEmpty();

        var controller = new ActionsController(new TriageService("default", store, null, null, null, null), "Sam");
        var refused = catchThrowableOfType(
                Refused.class, () -> controller.accept(new ActionsController.Decision(List.of(1L))));
        assertThat(controller.refused(refused).getStatus()).isEqualTo(503);
    }

    @Test
    @DisplayName("An unknown number is the agreed 404, and nothing is decided")
    void anUnknownNumberIsNotFound() throws Exception {
        var response = send(post("/api/actions/accept", "{\"ids\":[99]}"));

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(JSON.readTree(response.body())).isEqualTo(example("not-found.json"));
    }

    @ParameterizedTest
    @DisplayName("Naming nothing is never read as everything, and a close is not accepted along with another")
    @ValueSource(strings = {"{}", "{\"ids\":[]}", "{\"ids\":[null]}", "{\"ids\":\"all\"}", "{\"ids\":[1,2]}", ""})
    void aRequestMustNameWhatItMeans(String body) throws Exception {
        assertThat(send(post("/api/actions/accept", body)).statusCode()).isEqualTo(400);

        verifyNoInteractions(tracker);
        assertThat(ids(send(get("/api/actions?state=PENDING")))).containsExactly(2, 1);
    }

    @ParameterizedTest
    @DisplayName("A form on another website cannot decide anything")
    @ValueSource(strings = {"text/plain", "application/x-www-form-urlencoded"})
    void aFormIsRefused(String type) throws Exception {
        var form = HttpRequest.newBuilder(at("/api/actions/accept"))
                .header("Content-Type", type)
                .POST(HttpRequest.BodyPublishers.ofString("{\"ids\":[1]}"));

        assertThat(send(form).statusCode()).isEqualTo(415);
        verifyNoInteractions(tracker);
    }

    @Test
    @DisplayName("A limit below one is refused, because SQLite reads it as no limit")
    void aLimitIsPositive() throws Exception {
        assertThat(send(get("/api/actions?limit=-1")).statusCode()).isEqualTo(400);
    }

    @Test
    @DisplayName("Open tickets come with their title and address, and closed ones are left out")
    void listsTheOpenTickets() throws Exception {
        var expected = example("work-items.json");
        when(tracker.candidatePool())
                .thenReturn(List.of(
                        ticket(expected.get(0), false), ticket(expected.get(1), false), ticket(expected.get(1), true)));

        var response = send(get("/api/work-items").header("Origin", "http://localhost:3000"));

        assertThat(JSON.readTree(response.body())).isEqualTo(expected);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:3000");
    }

    @Test
    @DisplayName("A tracker that cannot be read is a 502 with its reason")
    void anUnreadableTrackerSaysWhy() throws Exception {
        when(tracker.candidatePool()).thenThrow(new IllegalStateException("GitHub answered 401"));

        var response = send(get("/api/work-items"));

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(JSON.readTree(response.body()).get("detail").asString()).isEqualTo("GitHub answered 401");
    }

    private void propose(String ticket) {
        store.addAction(
                "default",
                ChainId.next(),
                Action.builder()
                        .type(ActionType.CLOSE)
                        .workItemId(ticket)
                        .excerpt("close it")
                        .confidence(0.93)
                        .threshold(0.9)
                        .decidedBy(Provenance.builder()
                                .provider("anthropic")
                                .model("claude-sonnet-5")
                                .build())
                        .build(),
                ActionState.PENDING,
                null);
    }

    private static WorkItem ticket(JsonNode as, boolean closed) {
        return WorkItem.builder()
                .id(as.get("id").asString())
                .title(as.get("title").asString())
                .url(as.get("url").asString())
                .type(WorkItemType.OTHER)
                .providerTypeName("Issue")
                .closed(closed)
                .build();
    }

    private static List<Integer> ids(HttpResponse<String> response) {
        return JSON.readTree(response.body())
                .valueStream()
                .map(action -> action.get("id").asInt())
                .toList();
    }

    private static JsonNode example(String name) throws IOException {
        try (var file = new ClassPathResource("api/" + name).getInputStream()) {
            return JSON.readTree(file.readAllBytes());
        }
    }

    private URI at(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private HttpRequest.Builder get(String path) {
        return HttpRequest.newBuilder(at(path));
    }

    private HttpRequest.Builder post(String path, String body) {
        return HttpRequest.newBuilder(at(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
