package com.cka.api;

import static org.assertj.core.api.Assertions.assertThat;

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
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.testsupport.Browser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END
        })
@DisplayName("What CKA did with each meeting can be read over HTTP")
class MeetingsControllerTest {

    private static final UUID REFINEMENT = UUID.fromString("01a29d20-56c0-7000-8000-000000000001");
    private static final UUID STAND_UP = UUID.fromString("01a29d36-9610-7000-8000-000000000002");
    private static final String PIPELINE = PipelineConfiguration.PIPELINE_ID;
    private static final Path FOLDER = temporaryFolder();
    private static final String GONE = "The note cannot be opened. It was probably moved, renamed or deleted";
    private static final Path VAULT = FOLDER.resolve("vault");

    @LocalServerPort
    private int port;

    private Browser browser;

    @BeforeEach
    void signIn() {
        browser = new Browser(port).signInAsLocal("made-up-for-this-test");
    }

    @Autowired
    private TriageStore triage;

    @Autowired
    private AuditStore audit;

    @Autowired
    private JdbcOperations jdbc;

    @Autowired
    private JsonMapper json;

    @DynamicPropertySource
    static void ownFiles(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + FOLDER.resolve("cka.db"));
        registry.add("cka.vault.path", VAULT::toString);
    }

    private static Path temporaryFolder() {
        try {
            return Files.createTempDirectory("cka-meetings-test");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @BeforeEach
    void nothingYet() {
        List.of("meeting", "action", "unmatched_mention", "audit_entry").forEach(t -> jdbc.update("DELETE FROM " + t));
    }

    @Test
    @DisplayName("Meetings are listed exactly as the example JSON says")
    void meetingsAreListed() throws Exception {
        triage.addNote(
                PIPELINE, REFINEMENT, knowledge("Sprint 14 refinement", "Sprint Refinement", "refinement", "x.md"));
        triage.addMeeting(PIPELINE, STAND_UP, content("Stand-up", "Unknown", "stand-up"));
        act("1", ActionState.PENDING);
        act("2", ActionState.PENDING);
        act("3", ActionState.APPLIED);
        act("4", ActionState.APPLIED);
        act("5", ActionState.FAILED);
        act("6", ActionState.FAILED);
        act("7", ActionState.REJECTED);
        triage.addUnmatched(PIPELINE, REFINEMENT, mention("the token thing"), 0.9);

        var reply = browser.get("/api/meetings");

        assertThat(json.readTree(reply.body())).isEqualTo(example("meetings.json"));
        assertThat(reply.body()).doesNotContain("pipeline").doesNotContain(".md");
    }

    @Test
    @DisplayName("Two meetings with one title are both listed, while neither has its note yet")
    void oneTitleTwoMeetings() throws Exception {
        var monday = ChainId.next();
        var tuesday = ChainId.next();
        triage.addMeeting(PIPELINE, monday, meetingFrom("drive:monday"));
        triage.addMeeting(PIPELINE, tuesday, meetingFrom("drive:tuesday"));

        assertThat(chainIds("/api/meetings")).containsExactly(tuesday, monday);
    }

    private static CapturedContent meetingFrom(String sourceId) {
        return CapturedContent.builder()
                .sourceId(sourceId)
                .title("Stand-up")
                .contentType("Unknown")
                .sourceUri("x")
                .transcript("x")
                .build();
    }

    @Test
    @DisplayName("An attempt that never got its note is hidden once the meeting was captured again")
    void anAbandonedAttemptIsHidden() throws Exception {
        var first = ChainId.next();
        var second = ChainId.next();
        var other = ChainId.next();
        triage.addMeeting(PIPELINE, first, content("Retro", "Unknown", "a"));
        assertThat(chainIds("/api/meetings")).containsExactly(first);

        triage.addMeeting(PIPELINE, second, content("Retro", "Unknown", "a"));
        triage.addMeeting(PIPELINE, other, content("Planning", "Unknown", "b"));
        triage.addMeeting("team-b", ChainId.next(), content("Planning", "Unknown", "b"));
        assertThat(chainIds("/api/meetings")).containsExactly(other, second);

        // One that did get a note stays, because its proposals may still wait.
        triage.addNote(PIPELINE, first, knowledge("Retro", "Unknown", "a", "x.md"));
        assertThat(chainIds("/api/meetings")).containsExactly(other, second, first);
    }

    @Test
    @DisplayName("A list is cut to the limit asked for, and to 200 whatever is asked for")
    void listsAreLimited() throws Exception {
        for (var i = 0; i < 201; i++) {
            triage.addMeeting(PIPELINE, ChainId.next(), content("Meeting " + i, "Unknown", "a"));
            triage.addUnmatched(PIPELINE, REFINEMENT, mention("passage " + i), 0.9);
        }

        assertThat(chainIds("/api/meetings")).hasSize(50);
        assertThat(chainIds("/api/meetings?limit=2")).hasSize(2);
        assertThat(chainIds("/api/meetings?limit=1000")).hasSize(200);
        assertThat(chainIds("/api/meetings?limit=-1")).hasSize(1);
        assertThat(chainIds("/api/unmatched-mentions")).hasSize(200);

        jdbc.update("UPDATE unmatched_mention SET state = 'DISMISSED' WHERE excerpt <> 'passage 0'");
        assertThat(json.readTree(browser.get("/api/unmatched-mentions").body())
                        .at("/0/excerpt")
                        .asString())
                .as("the oldest, and the only one still open")
                .isEqualTo("passage 0");
    }

    @Test
    @DisplayName("A chain is told step by step, exactly as the example JSON says")
    void aChainIsTold() throws Exception {
        for (var step : example("chain.json")) {
            audit.record(entry(step));
        }

        audit.record(decision(ActionType.CLOSE, AuditStep.ACTION_ACCEPTED, 1)
                .pipelineId("team-b")
                .chainId(REFINEMENT)
                .build());

        var reply = browser.get("/api/meetings/" + REFINEMENT + "/chain");

        assertThat(json.readTree(reply.body())).isEqualTo(example("chain.json"));
        assertThat(reply.body()).doesNotContain("pipeline");
        assertNotFound(
                browser.get("/api/meetings/" + STAND_UP + "/chain"), "Nothing is recorded for meeting " + STAND_UP);
    }

    @Test
    @DisplayName("Unmatched mentions are listed exactly as the example JSON says")
    void unmatchedMentionsAreListed() throws Exception {
        var expected = example("unmatched-mentions.json");
        triage.addMeeting(PIPELINE, REFINEMENT, content("Sprint 14 refinement", "Sprint Refinement", "refinement"));
        triage.addUnmatched(
                PIPELINE, REFINEMENT, mention(expected.at("/0/excerpt").asString()), 0.9);
        jdbc.update(
                "UPDATE unmatched_mention SET id = ?, found_at = ?",
                expected.at("/0/id").asLong(),
                Instant.parse(expected.at("/0/foundAt").asString()).toEpochMilli());

        assertThat(json.readTree(browser.get("/api/unmatched-mentions").body())).isEqualTo(expected);
    }

    @Test
    @DisplayName("Trust counts what people decided about closing, in this pipeline, in the last 30 days")
    void trustCountsCloses() throws Exception {
        assertThat(browser.get("/api/trust").body())
                .isEqualTo("[{\"type\":\"CLOSE\",\"windowDays\":30,\"accepted\":0,\"rejected\":0}]");
        var expected = example("trust.json");
        for (var i = 0; i < expected.at("/0/accepted").asInt(); i++) {
            audit.record(
                    decision(ActionType.CLOSE, AuditStep.ACTION_ACCEPTED, 29).build());
        }
        for (var i = 0; i < expected.at("/0/rejected").asInt(); i++) {
            audit.record(
                    decision(ActionType.CLOSE, AuditStep.ACTION_REJECTED, 1).build());
        }
        audit.record(decision(ActionType.CLOSE, AuditStep.ACTION_ACCEPTED, 31).build());
        audit.record(decision(ActionType.COMMENT, AuditStep.ACTION_ACCEPTED, 1).build());
        audit.record(decision(ActionType.CLOSE, AuditStep.ACTION_ACCEPTED, 1)
                .pipelineId("team-b")
                .build());

        assertThat(json.readTree(browser.get("/api/trust").body())).isEqualTo(expected);

        audit.record(decision(ActionType.CLOSE, AuditStep.ACTION_REJECTED, 1).build());
        assertThat(json.readTree(browser.get("/api/trust").body())
                        .at("/0/rejected")
                        .asInt())
                .isEqualTo(expected.at("/0/rejected").asInt() + 1);
    }

    @Test
    @DisplayName("A note is sent as the example JSON says, without its properties")
    void aNoteIsRead() throws Exception {
        var expected = example("note.json");
        write(VAULT.resolve("a.md"), expected.path("markdown").asString());
        noteIsAt("a.md");

        var reply = browser.get("/api/meetings/" + REFINEMENT + "/note");

        assertThat(json.readTree(reply.body())).isEqualTo(expected);
        assertThat(reply.body()).doesNotContain("pipeline");
    }

    @Test
    @DisplayName("A note that was moved or deleted, or is not written yet, is a 404 that says so")
    void aMissingNoteIsNotFound() throws Exception {
        assertNotFound(note(), "There is no note for meeting " + REFINEMENT);
        triage.addMeeting(PIPELINE, REFINEMENT, content("Sprint 14 refinement", "Unknown", "a"));
        assertNotFound(note(), "There is no note for meeting " + REFINEMENT);

        var file = write(VAULT.resolve("b.md"), "Text\n");
        noteIsAt("b.md");
        assertThat(note().statusCode()).isEqualTo(200);

        Files.createDirectories(VAULT.resolve("Filed"));
        Files.move(file, VAULT.resolve("Filed/b.md"));
        assertNotFound(note(), GONE + ", or the settings for notes were changed");
        Files.delete(VAULT.resolve("Filed/b.md"));
        assertNotFound(note(), GONE + ", or the settings for notes were changed");

        Files.writeString(VAULT.resolve(".cka-vault-id"), "this-one");
        jdbc.update("UPDATE meeting SET page_store = 'markdown-vault:this-one'");
        assertNotFound(note(), GONE);
    }

    @Test
    @DisplayName(
            "A note CKA gave an ID is read wherever a person has moved it, and after its meeting's title is reused")
    void aMovedNoteIsRead() throws Exception {
        Files.createDirectories(VAULT.resolve("Filed"));
        Files.writeString(
                VAULT.resolve("Filed/renamed.md"),
                "---\ntitle: Edited by somebody\ncka-pipeline: default\ncka-id: note-1\n---\n\nText\n");
        noteIsAt("note-1");
        triage.addNote(PIPELINE, STAND_UP, knowledge("Sprint 14 refinement", "Unknown", "a", "note-2"));

        assertThat(json.readTree(note().body()).path("markdown").asString()).isEqualTo("Text\n");
    }

    @Test
    @DisplayName("After the notes settings changed, an older note is a 404 that says CKA no longer looks there")
    void aNoteInAnotherStoreSaysSo() throws Exception {
        noteIsAt("note-3");
        jdbc.update("UPDATE meeting SET page_store = 'markdown-vault:/elsewhere'");

        assertNotFound(
                note(), "The note is where CKA kept notes before its settings changed, and it no longer looks there");
    }

    @Test
    @DisplayName("A deleted note is a 404, though a later meeting with its title was given its file name")
    void aReusedFileNameIsNotTheOldNote() throws Exception {
        write(VAULT.resolve("c.md"), "The later meeting's text\n");
        noteIsAt("c.md");
        triage.addNote(
                PIPELINE, STAND_UP, knowledge("Sprint 14 refinement", "Sprint Refinement", "refinement", "c.md"));

        assertNotFound(note(), "There is no note for meeting " + REFINEMENT);
        assertThat(browser.get("/api/meetings/" + STAND_UP + "/note").body()).contains("The later meeting's text");
    }

    @Test
    @DisplayName("Another pipeline's note is not found")
    void anotherPipelinesNoteIsNotFound() throws Exception {
        write(VAULT.resolve("d.md"), "Text\n");
        triage.addNote("team-b", REFINEMENT, knowledge("Sprint 14 refinement", "Unknown", "a", "d.md"));

        assertNotFound(note(), "There is no note for meeting " + REFINEMENT);
    }

    @Test
    @DisplayName("While the notes cannot be reached a note is a 502, and not one that was deleted")
    void unreachableNotes() throws Exception {
        write(VAULT.resolve("c.md"), "Text\n");
        noteIsAt("c.md");
        var away = FOLDER.resolve("away");
        Files.move(VAULT, away);
        try {
            var reply = note();

            assertThat(reply.statusCode()).isEqualTo(502);
            assertThat(json.readTree(reply.body()).path("detail").asString())
                    .isEqualTo("CKA cannot reach its notes now. Try again later");
        } finally {
            Files.move(away, VAULT);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"../outside.md", "a/../../outside.md", "ABSOLUTE", "link.md", "linked/outside.md"})
    @DisplayName("A page ID that leads out of the vault is a 404, by path or by link, whatever the file holds")
    void nothingOutsideTheVaultIsRead(String pageId) throws Exception {
        // It has the right title, so only where it is can be the reason to refuse it.
        var outside = write(FOLDER.resolve("outside.md"), "Not for anybody's eyes\n");
        Files.createDirectories(VAULT.resolve("a"));
        linkIfMissing(VAULT.resolve("link.md"), outside);
        linkIfMissing(VAULT.resolve("linked"), FOLDER);
        noteIsAt(pageId.equals("ABSOLUTE") ? outside.toString() : pageId);

        assertNotFound(note(), GONE + ", or the settings for notes were changed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"..%2F..%2Foutside.md", "outside.md", "%2Fetc%2Fpasswd"})
    @DisplayName("A request that names a path instead of a meeting is refused")
    void aPathIsNotAMeeting(String path) throws Exception {
        write(FOLDER.resolve("outside.md"), "Not for anybody's eyes\n");

        assertThat(browser.get("/api/meetings/" + path + "/note").statusCode()).isEqualTo(400);
    }

    private HttpResponse<String> note() throws Exception {
        return browser.get("/api/meetings/" + REFINEMENT + "/note");
    }

    private void noteIsAt(String pageId) {
        triage.addNote(
                PIPELINE, REFINEMENT, knowledge("Sprint 14 refinement", "Sprint Refinement", "refinement", pageId));
    }

    private static Path write(Path file, String markdown) throws IOException {
        Files.createDirectories(file.getParent());
        return Files.writeString(
                file, "---\ntitle: \"Sprint 14 refinement\"\ncka-pipeline: default\n---\n\n" + markdown);
    }

    private static void linkIfMissing(Path link, Path target) throws IOException {
        if (!Files.exists(link)) {
            Files.createSymbolicLink(link, target);
        }
    }

    private void act(String ticket, ActionState state) {
        var action = Action.builder()
                .type(ActionType.COMMENT)
                .workItemId(ticket)
                .excerpt("a passage")
                .confidence(0.7)
                .threshold(0.9)
                .decidedBy(model())
                .build();
        triage.addAction(PIPELINE, REFINEMENT, action, state, null);
    }

    private static AuditEntry entry(JsonNode step) {
        return AuditEntry.builder()
                .pipelineId(PIPELINE)
                .chainId(REFINEMENT)
                .step(AuditStep.valueOf(step.path("step").asString()))
                .recordedAt(Instant.parse(step.path("recordedAt").asString()))
                .detail(step.path("detail").asString())
                .actionType(step.path("actionType").isNull() ? null : ActionType.COMMENT)
                .producedBy(step.path("provider").isNull() ? null : model())
                .confidence(
                        step.path("confidence").isNull()
                                ? null
                                : step.path("confidence").asDouble())
                .threshold(
                        step.path("threshold").isNull()
                                ? null
                                : step.path("threshold").asDouble())
                .decider(
                        step.path("decidedBy").isNull()
                                ? Decider.system()
                                : Decider.human(step.path("decidedBy").asString()))
                .promptVersion(
                        step.path("promptVersion").isNull()
                                ? null
                                : step.path("promptVersion").asInt())
                .build();
    }

    private static AuditEntry.AuditEntryBuilder decision(ActionType type, AuditStep step, int daysAgo) {
        return AuditEntry.builder()
                .pipelineId(PIPELINE)
                .chainId(ChainId.next())
                .step(step)
                .recordedAt(Instant.now().minus(Duration.ofDays(daysAgo)))
                .detail("Decided")
                .actionType(type)
                .decider(Decider.human("Sam"));
    }

    private static Mention mention(String excerpt) {
        return Mention.builder()
                .excerpt(excerpt)
                .confidence(0.64)
                .scoredBy(model())
                .build();
    }

    private static Knowledge knowledge(String title, String type, String source, String pageId) {
        return Knowledge.builder()
                .page(PageReference.builder()
                        .id(pageId)
                        .location("file:///x.md")
                        .build())
                .content(content(title, type, source))
                .summary(Summary.builder()
                        .text("Hello.")
                        .producedBy(model())
                        .promptVersion(1)
                        .build())
                .build();
    }

    private static CapturedContent content(String title, String type, String source) {
        return CapturedContent.builder()
                .title(title)
                .contentType(type)
                .sourceUri("https://drive.example/" + source)
                .transcript("Hello.")
                .build();
    }

    private static Provenance model() {
        return Provenance.builder()
                .provider("anthropic")
                .model("claude-sonnet-5")
                .build();
    }

    private List<UUID> chainIds(String path) throws Exception {
        return json.readTree(browser.get(path).body())
                .valueStream()
                .map(row -> UUID.fromString(row.path("chainId").asString()))
                .toList();
    }

    private void assertNotFound(HttpResponse<String> reply, String detail) {
        assertThat(reply.statusCode()).isEqualTo(404);
        assertThat(reply.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(json.readTree(reply.body()).path("detail").asString()).isEqualTo(detail);
    }

    private JsonNode example(String file) throws IOException {
        return json.readTree(new ClassPathResource("api/" + file).getInputStream());
    }
}
