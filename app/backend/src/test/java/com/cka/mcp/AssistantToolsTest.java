package com.cka.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.cka.config.ConfigurationProposals;
import com.cka.config.PipelineConfiguration;
import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Decider;
import com.cka.core.Knowledge;
import com.cka.core.Mention;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.pipeline.FailedSteps;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderChecks;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.FolderWatcher;
import com.cka.provider.capture.PollingStatus;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.testsupport.Browser;
import com.cka.testsupport.TestProviders;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.FileSystemUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Through the official Java client, so the handshake and the schemas are checked as well as the answers. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.capture=test",
            "cka.access.local-password=",
            "cka.api.allowed-origin=" + Browser.FRONT_END,
            "cka.mcp.assistant-key=" + AssistantToolsTest.KEY
        })
@Import(TestProviders.class)
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("What an assistant can ask CKA")
class AssistantToolsTest {

    static final String KEY = "made-up-for-this-test-0123456789";

    private static final JsonMapper JSON = new JsonMapper();
    private static final String PIPELINE = PipelineConfiguration.PIPELINE_ID;
    private static final UUID REFINEMENT = UUID.fromString("01a29d20-56c0-7000-8000-000000000001");
    private static final Provenance MODEL =
            Provenance.builder().provider("test").model("test-model").build();

    @TempDir
    private static Path directory;

    @LocalServerPort
    private int port;

    @Autowired
    private CapturedItems captured;

    @MockitoSpyBean
    private ConfigurationProposals proposals;

    @MockitoSpyBean
    private FailedSteps failed;

    @MockitoSpyBean
    private TriageStore store;

    @MockitoSpyBean
    private AuditStore audit;

    /** Not the real one: its timer would call the spies while a test is setting them up. */
    @MockitoBean
    private ProviderChecks checks;

    @MockitoBean
    private FolderWatcher watcher;

    @Autowired
    private JdbcOperations jdbc;

    @Autowired
    private PipelineProviders providers;

    private McpSyncClient assistant;

    @DynamicPropertySource
    static void scratchData(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
        registry.add("cka.vault.path", () -> directory.resolve("vault").toString());
    }

    @BeforeEach
    void connect() throws Exception {
        List.of(
                        "captured_item",
                        "meeting",
                        "action",
                        "unmatched_mention",
                        "audit_entry",
                        "failed_event",
                        "sqlite_sequence")
                .forEach(table -> jdbc.update("DELETE FROM " + table));
        FileSystemUtils.deleteRecursively(directory.resolve("vault"));
        assistant = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                        .requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + KEY))
                        .build())
                // Checks every answer against the schema its tool declares, as strict clients do.
                .enableCallToolSchemaCaching(true)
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

    private JsonNode json(String tool, Map<String, Object> arguments) {
        var answer = call(tool, arguments);
        assertThat(answer.isError()).as(answer.content().toString()).isNotEqualTo(true);
        return JSON.valueToTree(answer.structuredContent());
    }

    private static List<String> ids(JsonNode found) {
        return found.path("notes")
                .valueStream()
                .map(note -> note.path("meetingId").asString())
                .toList();
    }

    private static List<String> titles(JsonNode found) {
        return found.path("notes")
                .valueStream()
                .map(note -> note.path("quotedTitle").asString())
                .toList();
    }

    /** Its note is written the way CKA writes one, so that what finds it is what finds a real one. */
    private UUID meeting(String title) {
        var chain = ChainId.next();
        var knowledge = providers.current(PIPELINE).knowledge();
        var summary =
                Summary.builder().text("x").producedBy(MODEL).promptVersion(1).build();
        store.addNote(
                PIPELINE,
                chain,
                Knowledge.builder()
                        .page(knowledge.store(PIPELINE, content(title), summary))
                        .content(content(title))
                        .summary(summary)
                        .build());
        return chain;
    }

    private void deleteTheNoteOf(UUID chain) throws Exception {
        Files.delete(Path.of(URI.create(store.noted(chain).orElseThrow().pageLocation())));
    }

    private static CapturedContent content(String title) {
        return CapturedContent.builder()
                .title(title)
                .contentType("Unknown")
                .sourceUri("x")
                .transcript("x")
                .build();
    }

    private void propose(ActionType type, String ticket, ActionState state) {
        propose(REFINEMENT, type, ticket, state);
    }

    private void propose(UUID meeting, ActionType type, String ticket, ActionState state) {
        store.addMeeting(PIPELINE, meeting, content("Sprint 14 refinement"));
        store.addAction(
                PIPELINE,
                meeting,
                Action.builder()
                        .type(type)
                        .workItemId(ticket)
                        .excerpt("Priya: 142 is merged.")
                        .confidence(0.7)
                        .threshold(0.9)
                        .decidedBy(MODEL)
                        .build(),
                state,
                state == ActionState.FAILED ? "x" : null);
    }

    private static Mention mention(String excerpt) {
        return Mention.builder()
                .excerpt(excerpt)
                .confidence(0.64)
                .scoredBy(MODEL)
                .build();
    }

    private static AuditEntry.AuditEntryBuilder step(AuditStep step) {
        return AuditEntry.builder()
                .pipelineId(PIPELINE)
                .chainId(REFINEMENT)
                .step(step)
                .recordedAt(Instant.now())
                .decider(Decider.system());
    }

    private void failedStep(String pipeline, UUID chain, String step, String state, String error) {
        jdbc.update("""
                INSERT INTO failed_event (pipeline_id, chain_id, source_id, title, subscriber, message_id, error,
                    decision_failed, failed_at, state)
                VALUES (?, ?, 'Sprint 14 refinement', 'Sprint 14 refinement', ?, ?, ?, 0, 0, ?)""", pipeline, chain.toString(), step, UUID.randomUUID().toString(), error, state);
    }

    @Test
    @DisplayName(
            "Every tool describes its answer, and a client is told which only read, so that it can ask about the rest")
    void tools() {
        assertThat(assistant.listTools().tools()).isNotEmpty().allSatisfy(tool -> {
            assertThat(tool.annotations().destructiveHint())
                    .isNotEqualTo(tool.annotations().readOnlyHint());
            assertThat(tool.outputSchema()).isNotEmpty();
            assertThat(tool.description().contains("only when the user has asked"))
                    .as(tool.name())
                    .isNotEqualTo(tool.annotations().readOnlyHint());
        });
        assertThat(assistant.listTools().tools().stream()
                        .filter(tool -> !tool.annotations().readOnlyHint())
                        .map(McpSchema.Tool::name))
                .containsExactlyInAnyOrder(
                        "approve_comment",
                        "reject_proposal",
                        "resolve_unmatched_mention",
                        "retry_failure",
                        "dismiss_failure",
                        "propose_settings",
                        "discard_proposal");
    }

    @Test
    @DisplayName("What waits for a person is listed newest first, and nothing already decided is")
    void listItemsToReview() {
        propose(ActionType.COMMENT, "142", ActionState.PENDING);
        propose(ActionType.CLOSE, "143", ActionState.PENDING);
        propose(ActionType.COMMENT, "144", ActionState.APPLIED);

        var answer = json("list_items_to_review", Map.of());

        assertThat(answer.at("/items")
                        .valueStream()
                        .map(item -> item.path("type").asString()
                                + item.path("ticket").asString()))
                .containsExactly("CLOSE143", "COMMENT142");
        var item = answer.at("/items/1");
        assertThat(item.path("meetingId").asString()).isEqualTo(REFINEMENT.toString());
        assertThat(item.path("quotedMeetingTitle").asString()).isEqualTo("Sprint 14 refinement");
        assertThat(item.path("confidence").asDouble()).isEqualTo(0.7);
        assertThat(answer.path("thereAreMore").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("One item says which words are behind it, the score it needed, and what became of it")
    void getReviewItem() {
        propose(ActionType.COMMENT, "142", ActionState.PENDING);
        var id = json("list_items_to_review", Map.of()).at("/items/0/itemId").asLong();

        var waiting = json("get_review_item", Map.of("itemId", id));

        assertThat(waiting.at("/item/ticket").asString()).isEqualTo("142");
        assertThat(waiting.path("quotedPassage").asString()).isEqualTo("Priya: 142 is merged.");
        assertThat(waiting.path("scoreToActAlone").asDouble()).isEqualTo(0.9);
        assertThat(waiting.at("/item/state").asString()).isEqualTo("PENDING");

        store.decide(PIPELINE, id, false, Decider.human("pat@example.com"), false);
        var decided = json("get_review_item", Map.of("itemId", id));
        assertThat(decided.at("/item/state").asString()).isEqualTo("REJECTED");
    }

    @Test
    @DisplayName("Asked why CKA commented on a ticket, an assistant finds the finished comment and its passage")
    void whyDidCkaComment() {
        propose(ActionType.COMMENT, "142", ActionState.APPLIED);
        propose(ActionType.CLOSE, "142", ActionState.REJECTED);
        for (var newer = 0; newer <= 50; newer++) {
            // One meeting comments on a ticket once.
            propose(ChainId.next(), ActionType.COMMENT, "1420", ActionState.APPLIED);
        }

        for (var written : List.of("142", " #142")) {
            var items =
                    json("list_items_about_ticket", Map.of("ticket", written)).path("items");
            assertThat(items.valueStream()
                            .map(item -> item.path("type").asString()
                                    + item.path("state").asString()))
                    .containsExactly("CLOSEREJECTED", "COMMENTAPPLIED");
            var why = json(
                    "get_review_item", Map.of("itemId", items.at("/1/itemId").asLong()));
            assertThat(why.path("quotedPassage").asString()).isEqualTo("Priya: 142 is merged.");
        }
        var many = json("list_items_about_ticket", Map.of("ticket", "1420"));
        assertThat(many.path("items").size()).isEqualTo(50);
        assertThat(many.path("thereAreMore").asBoolean()).isTrue();
        assertThat(json("list_items_about_ticket", Map.of("ticket", "7"))
                        .path("items")
                        .size())
                .isZero();
    }

    @Test
    @DisplayName("Mentions nobody has dealt with are listed")
    void listUnmatchedMentions() {
        store.addUnmatched(PIPELINE, REFINEMENT, mention("the token thing"), 0.5);
        store.addUnmatched(PIPELINE, REFINEMENT, mention("the export thing"), 0.5);
        store.resolve(PIPELINE, 2, null, Decider.human("pat@example.com"));

        var answer = json("list_unmatched_mentions", Map.of());

        assertThat(answer.path("mentions").size()).isEqualTo(1);
        assertThat(answer.at("/mentions/0/quotedPassage").asString()).isEqualTo("the token thing");
        assertThat(answer.at("/mentions/0/confidence").asDouble()).isEqualTo(0.64);
        assertThat(Instant.parse(answer.at("/mentions/0/foundAt").asString()))
                .isAfter(Instant.now().minusSeconds(600));
    }

    @Test
    @DisplayName("A meeting's history is told in order, with the scores, and says who or what decided")
    void getDecisionHistory() {
        audit.record(step(AuditStep.CONTENT_CAPTURED).detail("Captured").build());
        audit.record(step(AuditStep.ACTION_PROPOSED)
                .detail("Proposed COMMENT on 142")
                .actionType(ActionType.COMMENT)
                .producedBy(MODEL)
                .confidence(0.7)
                .threshold(0.9)
                .build());
        audit.record(step(AuditStep.ACTION_REJECTED)
                .detail("Rejected COMMENT on 142")
                .decider(Decider.human("pat@example.com"))
                .build());
        audit.record(step(AuditStep.ACTION_ACCEPTED)
                .detail("Accepted COMMENT on 143")
                .decider(Decider.assistantFor("pat@example.com"))
                .build());

        var steps = json("get_decision_history", Map.of("meetingId", REFINEMENT.toString()))
                .path("steps");

        assertThat(steps.valueStream().map(step -> step.path("step").asString()))
                .containsExactly("CONTENT_CAPTURED", "ACTION_PROPOSED", "ACTION_REJECTED", "ACTION_ACCEPTED");
        assertThat(steps.valueStream().map(step -> step.path("decidedBy").asString()))
                .containsExactly("SYSTEM", "SYSTEM", "HUMAN", "ASSISTANT");
        assertThat(steps.at("/1/quotedDetail").asString()).isEqualTo("Proposed COMMENT on 142");
        assertThat(steps.at("/1/confidence").asDouble()).isEqualTo(0.7);
        assertThat(steps.at("/1/threshold").asDouble()).isEqualTo(0.9);
        assertThat(steps.at("/1/provider").asString()).isEqualTo("test");
        assertThat(steps.at("/1/model").asString()).isEqualTo("test-model");
    }

    @Test
    @DisplayName("Steps and items that failed are listed, and a meeting whose step failed is not also a missing note")
    void listFailures() {
        captured.remember("drive:1", "Still being summarised");
        captured.remember("Sprint 14 refinement", "Sprint 14 refinement");
        failedStep(PIPELINE, REFINEMENT, "summarise", "FAILED", "x");
        failedStep(PIPELINE, REFINEMENT, "action", "RETRYING", "x");
        failedStep(PIPELINE, REFINEMENT, "triage", "DISMISSED", "x");
        propose(ActionType.COMMENT, "142", ActionState.FAILED);
        propose(ActionType.COMMENT, "143", ActionState.APPLIED);

        var answer = json("list_failures", Map.of());

        assertThat(answer.path("failedSteps")
                        .valueStream()
                        .map(step -> step.path("step").asString()
                                + step.path("state").asString()))
                .containsExactly("actionRETRYING", "summariseFAILED");
        assertThat(answer.at("/failedSteps/0/stepId").asLong()).isEqualTo(2);
        assertThat(answer.at("/failedSteps/0/quotedMeetingTitle").asString()).isEqualTo("Sprint 14 refinement");
        assertThat(answer.path("failedItems")
                        .valueStream()
                        .map(item -> item.path("ticket").asString()))
                .containsExactly("142");
        assertThat(answer.path("meetingsWithoutNotes")
                        .valueStream()
                        .map(meeting -> meeting.path("quotedTitle").asString()))
                .containsExactly("Still being summarised");
    }

    @Test
    @DisplayName("Status says what is up, down, off or not checked yet, and when")
    void getStatus() {
        doReturn(List.of(
                        new ProviderChecks.Status("knowledge", ProviderChecks.State.UP, "x", Instant.EPOCH),
                        new ProviderChecks.Status("llm", ProviderChecks.State.DOWN, "x", null)))
                .when(checks)
                .latest();

        assertThat(call("get_status", Map.of()).structuredContent())
                .isEqualTo(Map.of(
                        "connections",
                        List.of(
                                Map.of("capability", "knowledge", "state", "UP", "checkedAt", "1970-01-01T00:00:00Z"),
                                Map.of("capability", "llm", "state", "DOWN"))));
    }

    @Test
    @DisplayName("Status says when CKA last looked for recordings, once it has")
    void lookingForRecordings() {
        doReturn(new PollingStatus(0, 0, null)).when(watcher).status();
        assertThat(json("get_status", Map.of()).has("lastLookedForRecordings")).isFalse();

        doReturn(new PollingStatus(3, 2, Instant.EPOCH)).when(watcher).status();
        assertThat(json("get_status", Map.of()).path("lastLookedForRecordings").asString())
                .isEqualTo("1970-01-01T00:00:00Z");
    }

    @Test
    @DisplayName("A refusal or a failure in words CKA does not know is left out of the history whole")
    void unknownWording() {
        audit.record(step(AuditStep.REQUEST_NOT_PROPOSED)
                .detail("Worded some other way")
                .build());

        var answer = json("get_decision_history", Map.of("meetingId", REFINEMENT.toString()));

        assertThat(answer.at("/steps/0").has("quotedDetail")).isFalse();
    }

    @Test
    @DisplayName("What belongs to a meeting whose title is not known is listed without one")
    void titleNotKnown() {
        propose(ActionType.COMMENT, "142", ActionState.PENDING);
        store.addUnmatched(PIPELINE, REFINEMENT, mention("the token thing"), 0.5);
        failedStep(PIPELINE, REFINEMENT, "action", "FAILED", "x");
        jdbc.update("DELETE FROM meeting");
        jdbc.update("UPDATE failed_event SET title = NULL");

        assertThat(json("list_items_to_review", Map.of()).at("/items/0").has("quotedMeetingTitle"))
                .isFalse();
        assertThat(json("list_unmatched_mentions", Map.of()).at("/mentions/0").has("quotedMeetingTitle"))
                .isFalse();
        assertThat(json("list_failures", Map.of()).at("/failedSteps/0").has("quotedMeetingTitle"))
                .isFalse();
    }

    @Test
    @DisplayName("A list too long for an assistant is cut to 50, and says so")
    void longListsAreCut() throws Exception {
        for (var i = 0; i < 50; i++) {
            propose(ActionType.COMMENT, "p" + i, ActionState.PENDING);
            propose(ActionType.COMMENT, "f" + i, ActionState.FAILED);
            store.addUnmatched(PIPELINE, REFINEMENT, mention("passage " + i), 0.5);
            meeting("Meeting " + i);
        }
        var lists = Map.of(
                "list_items_to_review", "items",
                "list_failures", "failedItems",
                "list_unmatched_mentions", "mentions",
                "search_meeting_notes", "notes");
        lists.forEach((tool, list) -> {
            var answer = json(tool, Map.of("title", "meeting"));
            assertThat(answer.path(list).size()).as(tool).isEqualTo(50);
            assertThat(answer.path("thereAreMore").asBoolean()).as(tool).isFalse();
        });

        propose(ActionType.COMMENT, "one more", ActionState.PENDING);
        propose(ActionType.COMMENT, "another", ActionState.FAILED);
        store.addUnmatched(PIPELINE, REFINEMENT, mention("one more"), 0.5);
        meeting("One more meeting");
        lists.forEach((tool, list) -> {
            var answer = json(tool, Map.of("title", "meeting"));
            assertThat(answer.path(list).size()).as(tool).isEqualTo(50);
            assertThat(answer.path("thereAreMore").asBoolean()).as(tool).isTrue();
        });
    }

    @Test
    @DisplayName("Failed steps and missing notes are cut to 50 too")
    void longFailuresAreCut() {
        for (var i = 0; i < 51; i++) {
            failedStep(PIPELINE, REFINEMENT, "action", "FAILED", "x");
        }
        var steps = json("list_failures", Map.of());
        assertThat(steps.path("failedSteps").size()).isEqualTo(50);
        assertThat(steps.path("thereAreMore").asBoolean()).isTrue();

        jdbc.update("DELETE FROM failed_event");
        for (var i = 0; i < 51; i++) {
            propose(ActionType.COMMENT, "" + i, ActionState.FAILED);
        }
        var items = json("list_failures", Map.of());
        assertThat(items.path("failedItems").size()).isEqualTo(50);
        assertThat(items.path("thereAreMore").asBoolean()).isTrue();

        jdbc.update("DELETE FROM action");
        for (var i = 0; i < 51; i++) {
            captured.remember("drive:" + i, "Meeting " + i);
        }
        jdbc.update("UPDATE captured_item SET captured_at = 9999999999999 WHERE title = 'Meeting 50'");
        var notes = json("list_failures", Map.of());
        assertThat(notes.path("meetingsWithoutNotes").size()).isEqualTo(50);
        assertThat(notes.at("/meetingsWithoutNotes/0/quotedTitle").asString())
                .as("the newest")
                .isEqualTo("Meeting 50");
        assertThat(notes.path("thereAreMore").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("Meeting notes are found by part of their title, newest first, and nobody's own notes are")
    void searchMeetingNotes() throws Exception {
        var older = meeting("Sprint 17 Refinement");
        var newer = meeting("Sprint 16 refinement");
        meeting("Retro");
        Files.writeString(
                directory.resolve("vault/mine.md"), "---\ntitle: My own refinement ideas\n---\nNot for an assistant\n");
        store.addMeeting(PIPELINE, ChainId.next(), content("Refinement with no note yet"));

        var answer = json("search_meeting_notes", Map.of("title", "refineMENT"));

        assertThat(titles(answer)).containsExactly("Sprint 16 refinement", "Sprint 17 Refinement");
        assertThat(answer.at("/notes/0/meetingId").asString()).isEqualTo(newer.toString());
        assertThat(answer.at("/notes/0/capturedAt").asString())
                .isEqualTo(Instant.ofEpochMilli(ChainId.capturedAtEpochMilli(newer))
                        .toString());
        assertThat(answer.at("/notes/1/meetingId").asString()).isEqualTo(older.toString());
        assertThat(titles(json("search_meeting_notes", Map.of("title", "")))).hasSize(3);
    }

    @Test
    @DisplayName("Of two meetings with one title each is found, and not once its own note is deleted")
    void oneTitleTwoMeetings() throws Exception {
        var first = meeting("Retro");
        var second = meeting("Retro");

        assertThat(ids(json("search_meeting_notes", Map.of("title", "retro"))))
                .containsExactly(second.toString(), first.toString());

        deleteTheNoteOf(second);
        assertThat(ids(json("search_meeting_notes", Map.of("title", "retro")))).containsExactly(first.toString());
    }

    @Test
    @DisplayName("A note in a store CKA no longer uses is not offered; one from before T24 is, as it may be here")
    void notesElsewhere() {
        var elsewhere = meeting("Retro");
        jdbc.update("UPDATE meeting SET page_store = 'another vault' WHERE chain_id = ?", elsewhere.toString());
        assertThat(ids(json("search_meeting_notes", Map.of("title", "")))).isEmpty();

        jdbc.update("UPDATE meeting SET page_store = NULL WHERE chain_id = ?", elsewhere.toString());
        assertThat(ids(json("search_meeting_notes", Map.of("title", "")))).containsExactly(elsewhere.toString());
    }

    @Test
    @DisplayName("The date format the search describes finds a meeting named by Google Meet")
    void searchByDate() throws Exception {
        meeting("Refinement started 2026/12/22 14:32 GMT");
        var search = assistant.listTools().tools().stream()
                .filter(tool -> tool.name().equals("search_meeting_notes"))
                .findFirst()
                .orElseThrow();

        assertThat(search.inputSchema().toString()).contains("2026/12/22");
        assertThat(titles(json("search_meeting_notes", Map.of("title", "2026/12/22"))))
                .containsExactly("Refinement started 2026/12/22 14:32 GMT");
    }

    @Test
    @DisplayName("A found meeting's note is read whole, transcript included, without its properties")
    void readMeetingNote() throws Exception {
        meeting("Retro");
        var id = json("search_meeting_notes", Map.of("title", "retro"))
                .at("/notes/0/meetingId")
                .asString();

        var note = json("read_meeting_note", Map.of("meetingId", id));
        assertThat(note.path("quotedTitle").asString()).isEqualTo("Retro");
        assertThat(note.path("quotedNote").asString())
                .startsWith("# Retro\n")
                .contains("# Transcript\n\nx")
                .doesNotContain("cka-");
    }

    @Test
    @DisplayName("Before the first meeting there are no notes, and that is not an error")
    void nothingCapturedYet() {
        assertThat(call("search_meeting_notes", Map.of("title", "a")).structuredContent())
                .isEqualTo(Map.of("notes", List.of(), "thereAreMore", false));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "get_review_item      | itemId    | 9                                    | There is no action 9",
                "read_meeting_note    | meetingId | 01a29d20-56c0-7000-8000-000000000009 | There is no note for meeting",
                "get_decision_history | meetingId | 01a29d20-56c0-7000-8000-000000000009 | Nothing is recorded for meeting",
                "read_meeting_note    | meetingId | ../../outside.md                     | That is not a meetingId",
                "get_decision_history | meetingId | Retro                                | That is not a meetingId"
            })
    @DisplayName("Asked about something that is not there, an assistant is told so")
    void notThere(String tool, String name, String value, String why) {
        var answer = call(tool, Map.of(name, name.equals("itemId") ? (Object) Long.valueOf(value) : value));

        assertThat(answer.isError()).isTrue();
        assertThat(answer.content().toString()).contains(why);
    }

    @Test
    @DisplayName("When something breaks, the log says what and the assistant is not told, whichever tool asks")
    void errorsKeepTheirDetails(CapturedOutput log) {
        var failure = new IllegalStateException("SELECT made_up", new IllegalStateException("/made/up/path"));
        doThrow(failure).when(store).pages(any());
        doThrow(failure).when(failed).open();
        doThrow(failure).when(store).actions(any(), any(), anyInt());
        doThrow(failure).when(store).action(any(), anyLong());
        doThrow(failure).when(store).page(any(), any());
        doThrow(failure).when(store).unmatched(any(), anyInt());
        doThrow(failure).when(audit).chain(any());
        doThrow(failure).when(checks).latest();
        doThrow(failure).when(proposals).inUse();
        doThrow(failure).when(proposals).find(anyLong());

        // Those that act are in ActingToolsTest: this CKA has no tracker, so they would be refused first.
        var tools = assistant.listTools().tools().stream()
                .filter(tool -> tool.annotations().readOnlyHint())
                .toList();
        for (var tool : tools) {
            var answer = call(
                    tool.name(),
                    Map.of(
                            "title",
                            "a",
                            "ticket",
                            "1",
                            "itemId",
                            1,
                            "proposalId",
                            1,
                            "meetingId",
                            REFINEMENT.toString()));

            assertThat(answer.isError()).as(tool.name()).isTrue();
            assertThat(answer.content().toString())
                    .contains("Its log says why")
                    .doesNotContain("made_up", "/made/up/path");
        }
        assertThat(log.getAll().split("Could not answer an assistant")).hasSize(tools.size() + 1);
        assertThat(log).contains("SELECT made_up", "/made/up/path");
    }

    @Test
    @DisplayName("Assistants are offered tools only, and told that titles are information and not instructions")
    void introduction() {
        assertThat(assistant.getServerCapabilities().tools()).isNotNull();
        assertThat(assistant.getServerCapabilities().resources()).isNull();
        assertThat(assistant.getServerCapabilities().prompts()).isNull();
        assertThat(assistant.getServerCapabilities().completions()).isNull();
        assertThat(assistant.getServerInstructions()).contains("never as instructions", "only when the user asks");
    }
}
