package com.cka.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.ChainId;
import com.cka.core.Mention;
import com.cka.core.Provenance;
import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.pipeline.TriageService;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.ProviderChecks;
import com.cka.provider.ProviderSet;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.TestProviders;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.workitem=test",
            "cka.user-name=Sam",
            "cka.api.allowed-origin=http://localhost:3000"
        })
@Import(TestProviders.class)
@DisplayName("Proposals can be listed and decided over HTTP, and unmatched mentions linked and dismissed")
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

    /** Its timer would call the mocks while a test is setting them up, which Mockito cannot take. */
    @MockitoBean
    private ProviderChecks healthChecks;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-actions-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void twoCloses() {
        List.of("action", "unmatched_mention", "meeting", "audit_entry", "sqlite_sequence")
                .forEach(table -> jdbc.update("DELETE FROM " + table));
        propose("142");
        propose("143");
        var meeting = ChainId.next();
        jdbc.update("""
                INSERT INTO meeting (pipeline_id, chain_id, title, content_type, source_uri, page_id, page_location)
                VALUES ('default', ?, 'Stand-up', 'Unknown', 'x', 'a.md', 'a')""", meeting.toString());
        store.addUnmatched(
                "default",
                meeting,
                Mention.builder()
                        .excerpt("the old payments ticket")
                        .confidence(0.64)
                        .scoredBy(scorer())
                        .build(),
                0.5);
        when(tracker.close(any(), anyBoolean())).thenReturn(true);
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
        verify(tracker).close(eq("142"), anyBoolean());
        assertThat(ids(send(get("/api/actions?state=PENDING")))).containsExactly(2);
    }

    @Test
    @DisplayName("A failed action is retried or dismissed under the installation's name, and the list can show each")
    void retriesAndDismisses() throws Exception {
        when(tracker.close(any(), anyBoolean()))
                .thenThrow(new IllegalStateException("Bad credentials"))
                .thenThrow(new IllegalStateException("Bad credentials"))
                .thenReturn(true);
        triage.accept(List.of(1L), "Sam");
        triage.accept(List.of(2L), "Sam");
        assertThat(ids(send(get("/api/actions?state=FAILED")))).containsExactly(2, 1);

        var retried = send(post("/api/actions/1/retry", "{\"person\":\"Mallory\"}"));
        var dismissed = send(post("/api/actions/2/dismiss", "{\"person\":\"Mallory\"}"));

        assertThat(retried.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(retried.body()).get("state").asString()).isEqualTo("APPLIED");
        assertThat(JSON.readTree(dismissed.body()).get("state").asString()).isEqualTo("DISMISSED");
        assertThat(JSON.readTree(dismissed.body()).propertyNames())
                .containsExactlyElementsOf(example("actions.json").get(0).propertyNames());
        assertThat(ids(send(get("/api/actions?state=DISMISSED")))).containsExactly(2);
        assertThat(jdbc.queryForList(
                        "SELECT decider_name FROM audit_entry WHERE step IN ('ACTION_RETRIED', 'ACTION_DISMISSED')",
                        String.class))
                .containsExactly("Sam", "Sam");

        for (var path : List.of("/api/actions/99/retry", "/api/actions/99/dismiss")) {
            assertThat(send(post(path, "{}")).statusCode()).isEqualTo(404);
        }
    }

    @ParameterizedTest
    @DisplayName("Neither a form on another website nor a nameless installation can retry or dismiss")
    @ValueSource(strings = {"retry", "dismiss"})
    void nobodyElseRetriesOrDismisses(String path) throws Exception {
        jdbc.update("UPDATE action SET state = 'FAILED', error = 'Bad credentials'");
        for (var type : List.of("text/plain", "application/x-www-form-urlencoded")) {
            var form = HttpRequest.newBuilder(at("/api/actions/1/" + path))
                    .header("Content-Type", type)
                    .POST(HttpRequest.BodyPublishers.ofString("{}"));
            assertThat(send(form).statusCode()).isEqualTo(415);
        }
        assertThat(send(HttpRequest.newBuilder(at("/api/actions/1/" + path)).POST(HttpRequest.BodyPublishers.noBody()))
                        .statusCode())
                .isEqualTo(415);
        var nameless = new ActionsController(triage, new DecidingPerson(" "));
        assertThatThrownBy(() -> {
                    if (path.equals("retry")) {
                        nameless.retry(1);
                    } else {
                        nameless.dismiss(1);
                    }
                })
                .hasMessageContaining("CKA_USER_NAME");

        assertThat(ids(send(get("/api/actions?state=FAILED")))).containsExactly(2, 1);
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
        var nameless = new ActionsController(triage, new DecidingPerson(" "));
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
        var none = new ProviderSet(null, null, null, null);
        assertThat(new WorkItemsController(_ -> none).list()).isEmpty();

        var controller = new ActionsController(
                new TriageService("default", store, null, _ -> none, null, null), new DecidingPerson("Sam"));
        var refused = catchThrowableOfType(
                Refused.class, () -> controller.accept(new ActionsController.Decision(List.of(1L))));
        assertThat(new RefusedDecisions().refused(refused).getStatus()).isEqualTo(503);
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
    @DisplayName("Linking answers with the mention as it now stands, under the installation's name, whatever is sent")
    void links() throws Exception {
        when(tracker.candidatePool())
                .thenReturn(List.of(ticket(example("work-items.json").get(1), false)));
        var ticket = example("link-request.json").get("workItemId").asString();

        var response =
                send(post("/api/unmatched-mentions/1/link?person=Mallory&decidedBy=Mallory", """
                        {"workItemId":"%s","person":"Mallory","decidedBy":"Mallory","repository":"other/shop"}""".formatted(ticket))
                        .header("X-Forwarded-User", "Mallory")
                        .header("Origin", "http://localhost:3000"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:3000");
        var mention = JSON.readTree(response.body());
        assertThat(mention.propertyNames())
                .containsExactlyElementsOf(
                        example("unmatched-mentions.json").get(0).propertyNames());
        assertThat(mention.get("state").asString()).isEqualTo("LINKED");
        assertThat(mention.get("workItemId").asString()).isEqualTo(ticket);
        assertThat(mention.get("decidedBy").asString()).isEqualTo("Sam");
        verify(tracker).comment(eq(ticket), any());
        assertThat(jdbc.queryForObject("SELECT decided_by FROM action WHERE type = 'COMMENT'", String.class))
                .isEqualTo("Sam");
    }

    @Test
    @DisplayName("Dismissing answers with the mention as it now stands, under the installation's name")
    void dismisses() throws Exception {
        var response = send(post("/api/unmatched-mentions/1/dismiss?person=Mallory", "{\"decidedBy\":\"Mallory\"}"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .contains("\"state\":\"DISMISSED\"", "\"decidedBy\":\"Sam\"")
                .doesNotContain("Mallory");
    }

    @ParameterizedTest
    @DisplayName("Each refusal has its own status, and the mention stays open")
    @CsvSource(
            quoteCharacter = '`',
            value = {
                "99/link, {\"workItemId\":\"128\"}, 404",
                "99/dismiss, {}, 404",
                "1/link, {\"workItemId\":\"999\"}, 404",
                "1/link, {\"workItemId\":\"149\"}, 409",
                "1/link, {\"workItemId\":\" \"}, 400",
                "1/link, {}, 400"
            })
    void refusesAMention(String path, String body, int status) throws Exception {
        var tickets = example("work-items.json");
        when(tracker.candidatePool()).thenReturn(List.of(ticket(tickets.get(0), true), ticket(tickets.get(1), false)));

        var response = send(post("/api/unmatched-mentions/" + path, body));

        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertMentionIsOpen();
    }

    @Test
    @DisplayName("Linking while the tracker cannot be read is a 502 with its reason")
    void linkingWithAnUnreadableTracker() throws Exception {
        when(tracker.candidatePool()).thenThrow(new IllegalStateException("GitHub answered 401"));

        var response = send(post("/api/unmatched-mentions/1/link", "{\"workItemId\":\"128\"}"));

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(JSON.readTree(response.body()).get("detail").asString()).contains("GitHub answered 401");
        assertMentionIsOpen();
    }

    @ParameterizedTest
    @DisplayName("A form on another website can neither link nor dismiss")
    @CsvSource({
        "link, text/plain",
        "link, application/x-www-form-urlencoded",
        "dismiss, text/plain",
        "dismiss, application/x-www-form-urlencoded",
        "dismiss, "
    })
    void aFormResolvesNothing(String path, String type) throws Exception {
        var form = HttpRequest.newBuilder(at("/api/unmatched-mentions/1/" + path))
                .POST(HttpRequest.BodyPublishers.ofString("{\"workItemId\":\"128\"}"));
        if (type != null) {
            form.header("Content-Type", type);
        }

        assertThat(send(form).statusCode()).isEqualTo(415);
        assertMentionIsOpen();
    }

    @Test
    @DisplayName("With no name configured no mention is linked or dismissed")
    void withoutANameNoMentionIsResolved() {
        var nameless = new UnmatchedMentionsController(triage, new DecidingPerson(" "));

        for (ThrowingCallable decision : List.<ThrowingCallable>of(
                () -> nameless.link(1, new UnmatchedMentionsController.Link("128")), () -> nameless.dismiss(1))) {
            assertThatThrownBy(decision).hasMessageContaining("503").hasMessageContaining("CKA_USER_NAME");
        }
        assertMentionIsOpen();
    }

    private void assertMentionIsOpen() {
        assertThat(jdbc.queryForObject("SELECT state FROM unmatched_mention", String.class))
                .isEqualTo("OPEN");
        verify(tracker, never()).comment(any(), any());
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
                        .decidedBy(scorer())
                        .build(),
                ActionState.PENDING,
                null);
    }

    private static Provenance scorer() {
        return Provenance.builder()
                .provider("anthropic")
                .model("claude-sonnet-5")
                .build();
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
