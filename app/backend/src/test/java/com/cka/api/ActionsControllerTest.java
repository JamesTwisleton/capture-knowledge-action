package com.cka.api;

import static com.cka.testsupport.SignedInAsPat.PAT;
import static org.assertj.core.api.Assertions.assertThat;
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
import com.cka.testsupport.Browser;
import com.cka.testsupport.SignedInAsPat;
import com.cka.testsupport.TestProviders;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END
        })
@Import({TestProviders.class, SignedInAsPat.class})
@DisplayName("Proposals can be listed and decided over HTTP, and unmatched mentions linked and dismissed")
class ActionsControllerTest {

    private static final JsonMapper JSON = new JsonMapper();

    @LocalServerPort
    private int port;

    private Browser browser;

    @BeforeEach
    void signIn() {
        browser = new Browser(port).signInAsLocal("made-up-for-this-test");
    }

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
                INSERT INTO meeting (pipeline_id, chain_id, source_id, title, content_type, source_uri, page_id, page_location)
                VALUES ('default', ?, 'stand-up', 'Stand-up', 'Unknown', 'x', 'a.md', 'a')""", meeting.toString());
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
        var all = browser.get("/api/actions");

        assertThat(all.statusCode()).isEqualTo(200);
        assertThat(ids(all)).containsExactly(2, 1);
        assertThat(JSON.readTree(all.body()).get(0).propertyNames())
                .containsExactlyElementsOf(example("actions.json").get(0).propertyNames());
        assertThat(ids(browser.get("/api/actions?limit=1"))).containsExactly(2);
        assertThat(ids(browser.get("/api/actions?state=APPLIED"))).isEmpty();
    }

    @Test
    @DisplayName("Accepting answers with the action as it now stands, under the name of whoever is signed in")
    void accepts() throws Exception {
        var response = browser.post(
                "/api/actions/accept", example("decide-request.json").toString());

        assertThat(response.statusCode()).isEqualTo(200);
        var action = JSON.readTree(response.body()).get(0);
        assertThat(action.get("state").asString()).isEqualTo("APPLIED");
        assertThat(action.get("decidedBy").asString()).isEqualTo(PAT);
        verify(tracker).close(eq("142"), anyBoolean());
        assertThat(ids(browser.get("/api/actions?state=PENDING"))).containsExactly(2);
    }

    @Test
    @DisplayName(
            "A failed action is retried or dismissed under the name of whoever is signed in, and the list can show each")
    void retriesAndDismisses() throws Exception {
        when(tracker.close(any(), anyBoolean()))
                .thenThrow(new IllegalStateException("Bad credentials"))
                .thenThrow(new IllegalStateException("Bad credentials"))
                .thenReturn(true);
        triage.accept(List.of(1L), "Sam");
        triage.accept(List.of(2L), "Sam");
        assertThat(ids(browser.get("/api/actions?state=FAILED"))).containsExactly(2, 1);

        var retried = browser.post("/api/actions/1/retry", "{\"person\":\"Mallory\"}");
        var dismissed = browser.post("/api/actions/2/dismiss", "{\"person\":\"Mallory\"}");

        assertThat(retried.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(retried.body()).get("state").asString()).isEqualTo("APPLIED");
        assertThat(JSON.readTree(dismissed.body()).get("state").asString()).isEqualTo("DISMISSED");
        assertThat(JSON.readTree(dismissed.body()).propertyNames())
                .containsExactlyElementsOf(example("actions.json").get(0).propertyNames());
        assertThat(ids(browser.get("/api/actions?state=DISMISSED"))).containsExactly(2);
        assertThat(jdbc.queryForList(
                        "SELECT decider_name FROM audit_entry WHERE step IN ('ACTION_RETRIED', 'ACTION_DISMISSED')",
                        String.class))
                .containsExactly(PAT, PAT);

        for (var path : List.of("/api/actions/99/retry", "/api/actions/99/dismiss")) {
            assertThat(browser.post(path, "{}").statusCode()).isEqualTo(404);
        }
    }

    @ParameterizedTest
    @DisplayName("A form on another website cannot retry or dismiss")
    @ValueSource(strings = {"retry", "dismiss"})
    void aFormRetriesAndDismissesNothing(String path) throws Exception {
        jdbc.update("UPDATE action SET state = 'FAILED', error = 'Bad credentials'");
        for (var type : List.of("text/plain", "application/x-www-form-urlencoded")) {
            assertThat(browser.postForm("/api/actions/1/" + path, type, "{}").statusCode())
                    .isEqualTo(415);
        }
        assertThat(browser.postForm("/api/actions/1/" + path, null, "").statusCode())
                .isEqualTo(415);

        assertThat(ids(browser.get("/api/actions?state=FAILED"))).containsExactly(2, 1);
    }

    @Test
    @DisplayName("A request cannot supply the name that goes on a decision")
    void theNameIsNeverTheRequests() throws Exception {
        var response = browser.post(
                "/api/actions/reject?person=Mallory&decidedBy=Mallory&userName=Mallory",
                """
                        {"ids":[1],"person":"Mallory","decidedBy":"Mallory","userName":"Mallory"}""",
                "X-Forwarded-User",
                "Mallory");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"decidedBy\":\"" + PAT + "\"").doesNotContain("Mallory");
        assertThat(jdbc.queryForObject("SELECT decider_name FROM audit_entry ORDER BY id DESC LIMIT 1", String.class))
                .isEqualTo(PAT);
    }

    @Test
    @DisplayName("Without a tracker there are no tickets to list, and accepting is a 503")
    void withoutATracker() {
        var none = new ProviderSet(null, null, null, null);
        assertThat(new WorkItemsController(_ -> none).list()).isEmpty();

        var controller =
                new ActionsController(new TriageService("default", store, null, _ -> none, null, null, null, null));
        var refused = catchThrowableOfType(
                Refused.class, () -> controller.accept(new ActionsController.Decision(List.of(1L)), () -> PAT));
        assertThat(new RefusedDecisions().refused(refused).getStatus()).isEqualTo(503);
    }

    @Test
    @DisplayName("An unknown number is the agreed 404, and nothing is decided")
    void anUnknownNumberIsNotFound() throws Exception {
        var response = browser.post("/api/actions/accept", "{\"ids\":[99]}");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(JSON.readTree(response.body())).isEqualTo(example("not-found.json"));
    }

    @ParameterizedTest
    @DisplayName("Naming nothing is never read as everything, and a close is not accepted along with another")
    @ValueSource(strings = {"{}", "{\"ids\":[]}", "{\"ids\":[null]}", "{\"ids\":\"all\"}", "{\"ids\":[1,2]}", ""})
    void aRequestMustNameWhatItMeans(String body) throws Exception {
        assertThat(browser.post("/api/actions/accept", body).statusCode()).isEqualTo(400);

        verifyNoInteractions(tracker);
        assertThat(ids(browser.get("/api/actions?state=PENDING"))).containsExactly(2, 1);
    }

    @ParameterizedTest
    @DisplayName("A form on another website cannot decide anything")
    @ValueSource(strings = {"text/plain", "application/x-www-form-urlencoded"})
    void aFormIsRefused(String type) throws Exception {
        assertThat(browser.postForm("/api/actions/accept", type, "{\"ids\":[1]}")
                        .statusCode())
                .isEqualTo(415);
        verifyNoInteractions(tracker);
    }

    @Test
    @DisplayName("A limit below one is refused, because SQLite reads it as no limit")
    void aLimitIsPositive() throws Exception {
        assertThat(browser.get("/api/actions?limit=-1").statusCode()).isEqualTo(400);
    }

    @Test
    @DisplayName(
            "Linking answers with the mention as it now stands, under the name of whoever is signed in, whatever is sent")
    void links() throws Exception {
        when(tracker.candidatePool())
                .thenReturn(List.of(ticket(example("work-items.json").get(1), false)));
        var ticket = example("link-request.json").get("workItemId").asString();

        var response = browser.post(
                "/api/unmatched-mentions/1/link?person=Mallory&decidedBy=Mallory",
                """
                        {"workItemId":"%s","person":"Mallory","decidedBy":"Mallory","repository":"other/shop"}""".formatted(ticket),
                "X-Forwarded-User",
                "Mallory");

        assertThat(response.statusCode()).isEqualTo(200);
        var mention = JSON.readTree(response.body());
        assertThat(mention.propertyNames())
                .containsExactlyElementsOf(
                        example("unmatched-mentions.json").get(0).propertyNames());
        assertThat(mention.get("state").asString()).isEqualTo("LINKED");
        assertThat(mention.get("workItemId").asString()).isEqualTo(ticket);
        assertThat(mention.get("decidedBy").asString()).isEqualTo(PAT);
        verify(tracker).comment(eq(ticket), any());
        assertThat(jdbc.queryForObject("SELECT decided_by FROM action WHERE type = 'COMMENT'", String.class))
                .isEqualTo(PAT);
    }

    @Test
    @DisplayName("Dismissing answers with the mention as it now stands, under the name of whoever is signed in")
    void dismisses() throws Exception {
        var response = browser.post("/api/unmatched-mentions/1/dismiss?person=Mallory", "{\"decidedBy\":\"Mallory\"}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .contains("\"state\":\"DISMISSED\"", "\"decidedBy\":\"" + PAT + "\"")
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

        var response = browser.post("/api/unmatched-mentions/" + path, body);

        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertMentionIsOpen();
    }

    @Test
    @DisplayName("Linking while the tracker cannot be read is a 502 with its reason")
    void linkingWithAnUnreadableTracker() throws Exception {
        when(tracker.candidatePool()).thenThrow(new IllegalStateException("GitHub answered 401"));

        var response = browser.post("/api/unmatched-mentions/1/link", "{\"workItemId\":\"128\"}");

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
        assertThat(browser.postForm("/api/unmatched-mentions/1/" + path, type, "{\"workItemId\":\"128\"}")
                        .statusCode())
                .isEqualTo(415);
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

        var response = browser.get("/api/work-items");

        assertThat(JSON.readTree(response.body())).isEqualTo(expected);
    }

    @Test
    @DisplayName("A tracker that cannot be read is a 502 with its reason")
    void anUnreadableTrackerSaysWhy() throws Exception {
        when(tracker.candidatePool()).thenThrow(new IllegalStateException("GitHub answered 401"));

        var response = browser.get("/api/work-items");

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
}
