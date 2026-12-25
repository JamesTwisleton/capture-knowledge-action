package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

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
import com.cka.core.event.ActionApplied;
import com.cka.core.event.ActionFailed;
import com.cka.core.event.ActionProposed;
import com.cka.core.event.ContentCaptured;
import com.cka.core.event.ContentSummarised;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.PipelineProviders;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.DeletedMeeting;
import com.cka.provider.triage.DeletedMeetings;
import com.cka.provider.triage.TriageStore;
import com.cka.testsupport.InMemoryEventBus;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.FileSystemUtils;
import tools.jackson.databind.json.JsonMapper;

/** On a real database file and vault. {@code PipelineRestartTest} has the real broker. */
@SpringBootTest(properties = {"cka.provider.eventbus=none", "cka.provider.knowledge=markdown-vault"})
@DisplayName("An administrator deletes one meeting from every place CKA controls")
class MeetingDeletionTest {

    private static final String TITLE = "Zanzibar \"review\"";
    /** Each is somewhere else in the meeting, and none is in CKA itself. */
    private static final List<String> WORDS =
            List.of("Zanzibar", "xylophone", "quokka", "marzipan", "wombat", "tangerine", "narwhal", "pangolin");

    private static final Decider SAM = Decider.human("sam@example.com");
    private static final String PERSON = "ada@example.com";
    private static final Provenance MODEL =
            Provenance.builder().provider("test").model("test").build();

    @TempDir
    private static Path data;

    @Autowired
    private MeetingDeletion deletion;

    @Autowired
    private DeletedMeetings deleted;

    @Autowired
    private JdbcOperations jdbc;

    @Autowired
    private AuditStore audit;

    @Autowired
    private TriageStore triage;

    @Autowired
    private FailedEvents failed;

    @Autowired
    private CapturedItems captured;

    @Autowired
    private PipelineProviders providers;

    @Autowired
    private TransactionOperations transaction;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + data.resolve("cka.db"));
        registry.add("cka.vault.path", () -> data.resolve("vault").toString());
        registry.add("cka.deleted-meetings.file", () -> file().toString());
    }

    private static Path file() {
        return data.resolve("deleted/meetings.tsv");
    }

    @BeforeEach
    void nothingYet() throws IOException {
        List.of(
                        "failed_event",
                        "meeting",
                        "action",
                        "unmatched_mention",
                        "captured_item",
                        "audit_entry",
                        "deleted_meeting")
                .forEach(table -> jdbc.update("DELETE FROM " + table));
        FileSystemUtils.deleteRecursively(data.resolve("vault"));
        FileSystemUtils.deleteRecursively(file().getParent());
        Files.createDirectories(data.resolve("vault"));
    }

    @Test
    @DisplayName("None of its words is left in any file: not the notes, the database, or the space SQLite freed")
    void noneOfItsWordsIsLeft() throws IOException {
        var first = aMeetingWithEverything(TITLE);
        var again = aMeetingWithEverything(TITLE);
        assertThat(filesHolding(WORDS)).as("before").isNotEmpty();

        var result = deletion.delete(TITLE, true, PERSON);

        assertThat(filesHolding(WORDS)).isEmpty();
        assertThat(result.chainIds()).containsExactlyInAnyOrder(first, again);
        assertThat(result.ticketsCommentedOn()).containsExactly("142", "143");
        assertThat(result.toCheck()).isEmpty();
        assertThat(result.notDeleted()).isEqualTo(MeetingDeletion.NOT_DELETED);
    }

    @Test
    @DisplayName("Text the database gains later has to be looked at here: does it hold what people said?")
    void everyTextIsKnown() {
        assertThat(jdbc.queryForList("""
                        SELECT t.name || ': ' || group_concat(c.name, ' ') FROM sqlite_master t, pragma_table_info(t.name) c
                        WHERE t.type = 'table' AND t.name NOT LIKE 'sqlite%' AND c.type NOT IN ('INTEGER', 'REAL')
                            AND t.name <> 'flyway_schema_history'
                        GROUP BY t.name""", String.class))
                .containsExactlyInAnyOrder(
                        // Emptied of the meeting, and in the test above.
                        "action: pipeline_id chain_id work_item_id type excerpt provider model state error decided_by",
                        "audit_entry: chain_id step detail action_type provider model decider_kind decider_name"
                                + " pipeline_id",
                        "captured_item: pipeline_id title",
                        "failed_event: pipeline_id chain_id title subscriber message_id type body unsent_type"
                                + " unsent_body error state",
                        "meeting: chain_id pipeline_id title content_type source_uri page_id page_location",
                        "unmatched_mention: pipeline_id chain_id excerpt provider model state work_item_id decided_by",
                        // Never hold a meeting's words.
                        "action_threshold: pipeline_id",
                        "deleted_meeting: chain_id pipeline_id fingerprint deleted_by",
                        "pipeline_configuration: pipeline_id made_by settings",
                        "prompt: content_type instructions",
                        "started_event: subscriber message_id");
    }

    @Test
    @DisplayName(
            "Every table with a meeting's ID is emptied of a deleted one, so a new table has to be deleted from too")
    void everyTableWithItsIdIsEmptied() {
        var chain = aMeetingWithEverything(TITLE);
        var tables = jdbc.queryForList("""
                SELECT t.name FROM sqlite_master t, pragma_table_info(t.name) c
                WHERE t.type = 'table' AND c.name = 'chain_id' AND t.name NOT IN ('audit_entry', 'deleted_meeting')""", String.class);
        // A new table fails here until the meeting above has a row in it.
        assertThat(tables)
                .isNotEmpty()
                .allSatisfy(table -> assertThat(rowsOf(chain, table)).isPositive());

        deletion.delete(TITLE, true, PERSON);

        assertThat(tables).allSatisfy(table -> assertThat(rowsOf(chain, table)).isZero());
    }

    private int rowsOf(UUID chain, String table) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE chain_id = ?", Integer.class, chain.toString());
    }

    @Test
    @DisplayName("Every audit step stays, with its order, time, person and score, and says who deleted the meeting")
    void theChainStays() {
        var chain = aMeetingWithEverything(TITLE);
        var before = audit.chain(chain);

        deletion.delete(TITLE, true, PERSON);

        var after = audit.chain(chain);
        assertThat(after.subList(0, before.size()))
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields("detail")
                .containsExactlyElementsOf(before);
        assertThat(after.getLast().step()).isEqualTo(AuditStep.MEETING_DELETED);
        assertThat(after.getLast().decider().name()).isEqualTo(PERSON);
        assertThat(after.subList(0, before.size()))
                .extracting(AuditEntry::detail)
                .containsExactly(
                        "Captured a meeting",
                        "Summarised by test/test",
                        "Stored its note",
                        "Applied COMMENT on 142",
                        "Failed COMMENT on 143: removed",
                        "Proposed CLOSE on 144",
                        "Accepted CLOSE on 144",
                        "Applied CLOSE on 144: removed",
                        "Dismissed COMMENT on 143, which had failed: removed",
                        "May refer to a ticket that is not listed: removed",
                        "Linked to 142: removed",
                        "Dismissed as no ticket: removed",
                        "Could not judge the meeting: removed",
                        "A request about 145 was not proposed: removed",
                        "Gave up judging the meeting, which had failed: removed");
    }

    @Test
    @DisplayName("Another meeting, and a person's own note with the same title, are left as they were")
    void nothingElseGoes() throws IOException {
        aMeetingWithEverything(TITLE);
        var other = aMeetingWithEverything("Planning");
        var own = Files.writeString(data.resolve("vault/mine.md"), "---\ntitle: 'Zanzibar \"review\"'\n---\nMine\n");
        jdbc.update(
                "UPDATE failed_event SET body = ? WHERE chain_id IS NULL AND instr(CAST(body AS TEXT), 'Planning')",
                "{\"title\":\"Planning\",\"contentType\":\"Zanzibar \\\"review\\\"\"}"
                        .getBytes(StandardCharsets.UTF_8));
        var history = audit.chain(other);

        var answer = deletion.delete(TITLE, true, PERSON);

        assertThat(own).exists();
        assertThat(answer.toCheck()).singleElement().asString().contains("did not delete mine.md");
        assertThat(deletion.all()).extracting(DeletedMeeting::cameBackAs).containsOnlyNulls();
        assertThat(audit.chain(other)).isEqualTo(history);
        assertThat(triage.meetings("default", 10))
                .extracting(meeting -> meeting.title())
                .containsExactly("Planning");
        assertThat(triage.actions("default", null, 10)).hasSize(3);
        assertThat(triage.unmatched("default", 10)).hasSize(1);
        assertThat(failed.open("default")).extracting(step -> step.title()).containsExactly("Planning");
        assertThat(jdbc.queryForList("SELECT 1 FROM failed_event WHERE chain_id IS NULL"))
                .hasSize(1);
        assertThat(captured.allTitles()).containsExactly("Planning");
        assertThat(providers
                        .current("default")
                        .knowledge()
                        .storedTitles("default")
                        .titles())
                .containsExactlyInAnyOrder("Planning", TITLE);
    }

    @Test
    @DisplayName("Without the confirmation, or with a title that is not exact, nothing is deleted")
    void aMistakeDeletesNothing() throws IOException {
        aMeetingWithEverything(TITLE);
        var before = filesHolding(WORDS);

        assertRefused(TITLE, false, Refused.Why.INVALID, "cannot be undone");
        // Before it is done, and not only after.
        MeetingDeletion.NOT_DELETED.forEach(stays -> assertRefused(TITLE, false, Refused.Why.INVALID, stays));
        assertRefused(null, true, Refused.Why.INVALID, "exact title");
        assertRefused("Zanzibar", true, Refused.Why.UNKNOWN, "no meeting with exactly this title");

        assertThat(filesHolding(WORDS)).isEqualTo(before);
        assertThat(deletion.all()).isEmpty();
    }

    @Test
    @DisplayName("A meeting CKA is working on is not deleted: a step, a retry or an accepted action")
    void notWhileItIsWorkedOn() {
        var chain = aMeetingWithEverything(TITLE);
        var busy = "CKA is working on this meeting now";
        var bus = new InMemoryEventBus();
        var said = new ArrayList<String>();
        deletion.guarding(bus).subscribe("summarise", ContentCaptured.class, _ -> {
            assertRefused(TITLE, true, Refused.Why.CONFLICT, busy);
            said.add("refused");
        });
        // Another capture of the same meeting, so only its title says that it is the same.
        bus.publish(captured(ChainId.next(), TITLE));
        assertThat(said).containsExactly("refused");

        jdbc.update("UPDATE failed_event SET state = 'RETRYING' WHERE chain_id = ?", chain.toString());
        assertRefused(TITLE, true, Refused.Why.CONFLICT, busy);
        jdbc.update("UPDATE failed_event SET state = 'FAILED'");
        jdbc.update("UPDATE action SET state = 'ACCEPTED' WHERE chain_id = ?", chain.toString());
        assertRefused(TITLE, true, Refused.Why.CONFLICT, busy);
        jdbc.update("UPDATE action SET state = 'APPLIED'");

        assertThat(deletion.delete(TITLE, true, PERSON).chainIds()).containsExactly(chain);
    }

    @Test
    @DisplayName("Its files in the source folder do not bring it back, even when they were being read meanwhile")
    void theSourceFolderDoesNotBringItBack() {
        aMeetingWithEverything(TITLE);
        deletion.delete(TITLE, true, PERSON);

        assertThat(captured.alreadyCaptured(TITLE)).isTrue();
        assertThat(captured.remember(TITLE)).isFalse();
        assertThat(captured.retry(TITLE)).isFalse();
        assertThat(captured.allTitles()).isEmpty();
        assertThat(captured.remember("Planning")).isTrue();
    }

    @Test
    @DisplayName("No step is given an event still on its way, and one set aside is not listed")
    void whatIsOnItsWayIsThrownAway() {
        var chain = aMeetingWithEverything(TITLE);
        deletion.delete(TITLE, true, PERSON);
        var bus = new InMemoryEventBus();
        var handled = new ArrayList<PipelineEvent>();
        deletion.guarding(bus).subscribe("audit", PipelineEvent.class, handled::add);

        var comment = new ActionProposed("default", chain, action("142", ActionType.COMMENT));
        bus.publish(comment);
        var other = captured(ChainId.next(), "Planning");
        bus.publish(other);
        // One that CKA had not heard of, so only the title tells.
        bus.publish(captured(ChainId.next(), TITLE));
        fail(captured(ChainId.next(), TITLE));
        fail(comment);

        assertThat(handled).containsExactly(other);
        assertThat(failed.open("default")).isEmpty();
    }

    @Test
    @DisplayName("A restored backup brings it back: nobody can act on it, and CKA says so until it is deleted again")
    void aRestoredBackupIsNoticed() throws IOException {
        var chain = aMeetingWithEverything(TITLE);
        deletion.delete(TITLE, true, PERSON);
        assertThat(deletion.all())
                .extracting(DeletedMeeting::chainId, DeletedMeeting::deletedBy, DeletedMeeting::cameBackAs)
                .containsExactly(tuple(chain, PERSON, null));

        // What a restored database is like: the meeting, and nothing about its deletion.
        jdbc.update("DELETE FROM deleted_meeting");
        jdbc.update("DELETE FROM audit_entry");
        everythingAbout(chain, TITLE);
        deletion.start();

        assertThat(triage.actions("default", null, 10)).isEmpty();
        assertThat(triage.unmatched("default", 10)).isEmpty();
        assertThat(jdbc.queryForList("SELECT 1 FROM failed_event WHERE chain_id IS NOT NULL"))
                .isEmpty();
        assertThat(deletion.all())
                .extracting(DeletedMeeting::chainId, DeletedMeeting::cameBackAs)
                .containsExactly(tuple(chain, TITLE));
        assertThat(deletion.delete(TITLE, true, "grace@example.com").ticketsCommentedOn())
                .containsExactly("142", "143");
        assertThat(deletion.all()).extracting(DeletedMeeting::cameBackAs).containsOnlyNulls();
        assertThat(filesHolding(WORDS)).isEmpty();
        assertThat(audit.chain(chain).getLast().decider().name()).isEqualTo("grace@example.com");
        assertThat(Files.readString(file()).strip().lines()).hasSize(1);
    }

    @Test
    @DisplayName("One that came back only in the audit chain is noticed too")
    void oneThatCameBackInTheChainIsNoticed() {
        var chain = aMeetingWithEverything(TITLE);
        deletion.delete(TITLE, true, PERSON);
        jdbc.update("DELETE FROM audit_entry");
        var bus = new InMemoryEventBus();
        new AuditTrail(audit, bus, Clock.systemUTC()).start();
        bus.publish(captured(chain, TITLE));

        assertThat(deletion.all()).extracting(DeletedMeeting::cameBackAs).containsExactly(TITLE);
    }

    @Test
    @DisplayName("A note that comes back by itself, as from another computer's copy, is noticed too")
    void aNoteThatComesBackIsNoticed() {
        aMeetingWithEverything(TITLE);
        deletion.delete(TITLE, true, PERSON);
        store(TITLE);

        assertThat(deletion.all()).extracting(DeletedMeeting::cameBackAs).containsExactly(TITLE);
    }

    @Test
    @DisplayName(
            "If the deletion cannot also be recorded outside the database, the answer says so, and a start repairs it")
    void theRecordOutsideTheDatabase() throws IOException {
        aMeetingWithEverything(TITLE);
        Files.writeString(file().getParent(), "a file where the folder should be");

        assertThat(deletion.delete(TITLE, true, PERSON).toCheck())
                .singleElement()
                .asString()
                .contains("could not record this outside the database");

        Files.delete(file().getParent());
        deletion.start();
        assertThat(Files.readString(file())).contains(DeletedMeetings.fingerprint("default", TITLE), PERSON);
    }

    @Test
    @DisplayName("A damaged record does not stop CKA, and the lines that can be read still count")
    void aDamagedRecord() throws IOException {
        var chain = aMeetingWithEverything(TITLE);
        deletion.delete(TITLE, true, PERSON);
        var line = Files.readString(file()).strip();
        jdbc.update("DELETE FROM deleted_meeting");

        // The second is a deletion of something else, cut off inside its time.
        Files.writeString(
                file(),
                "nonsense\n"
                        + line.replace(chain.toString(), ChainId.next().toString())
                                .substring(0, line.length() - 3) + "\n" + line);
        deletion.start();
        assertThat(deletion.all()).extracting(DeletedMeeting::chainId).containsExactly(chain);

        jdbc.update("DELETE FROM deleted_meeting");
        Files.write(file(), new byte[] {(byte) 0xff, '\n'});
        Files.writeString(file(), line, StandardOpenOption.APPEND);
        deletion.start();
        assertThat(deletion.all()).extracting(DeletedMeeting::chainId).containsExactly(chain);
    }

    @Test
    @DisplayName("A meeting older than the list of meetings is only in the audit chain, and its words go from there")
    void onlyInTheChain() {
        var chain = aMeetingWithEverything(TITLE);
        List.of("meeting", "failed_event", "captured_item").forEach(table -> jdbc.update("DELETE FROM " + table));

        assertThat(deletion.delete(TITLE, true, PERSON).chainIds()).containsExactly(chain);
        assertThat(audit.chain(chain)).extracting(AuditEntry::detail).noneMatch(detail -> detail.contains("Zanzibar"));
    }

    @Test
    @DisplayName("Deleting it twice changes nothing, and is recorded once")
    void twiceIsOnce() {
        var chain = aMeetingWithEverything(TITLE);
        deletion.delete(TITLE, true, PERSON);
        deletion.delete(TITLE, true, "grace@example.com");

        assertThat(audit.chain(chain))
                .filteredOn(entry -> entry.step() == AuditStep.MEETING_DELETED)
                .extracting(entry -> entry.decider().name())
                .containsExactly(PERSON);
    }

    @Test
    @DisplayName(
            "A meeting of which CKA has only the title, or only the note, can be deleted, and the chain says by whom")
    void hardlyAnythingIsKnown() {
        captured.remember("Only captured");
        store("Only a note");

        for (var title : List.of("Only captured", "Only a note")) {
            var chain = deletion.delete(title, true, PERSON).chainIds().getFirst();

            assertThat(audit.chain(chain)).extracting(AuditEntry::step).containsExactly(AuditStep.MEETING_DELETED);
            assertThat(captured.remember(title)).isFalse();
        }
        assertThat(providers
                        .current("default")
                        .knowledge()
                        .storedTitles("default")
                        .titles())
                .isEmpty();
    }

    @Test
    @DisplayName(
            "If its note cannot be deleted, the answer says so, the meeting stays out, and trying again finishes it")
    void aNoteThatCannotBeDeleted() throws IOException {
        aMeetingWithEverything(TITLE);
        var folder = data.resolve("vault/Archive/2026");
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"));
        try {
            assertThat(deletion.delete(TITLE, true, PERSON).toCheck())
                    .singleElement()
                    .asString()
                    .contains("could not look for the meeting's note, or delete it", "Send this again");
        } finally {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        }

        assertThat(captured.remember(TITLE))
                .as("captured, and sent to the model, again")
                .isFalse();
        assertThat(deletion.delete(TITLE, true, PERSON).ticketsCommentedOn()).containsExactly("142", "143");
        assertThat(filesHolding(WORDS)).isEmpty();
    }

    @Test
    @DisplayName("Whatever may be left is in the answer: no note found, no vault, or a database file not written again")
    void whatMayBeLeft() throws IOException {
        captured.remember("Renamed since");
        assertThat(deletion.delete("Renamed since", true, PERSON).toCheck())
                .singleElement()
                .asString()
                .contains("found no note with this title");

        FileSystemUtils.deleteRecursively(data.resolve("vault"));
        captured.remember("Unmounted");
        assertThat(deletion.delete("Unmounted", true, PERSON).toCheck())
                .singleElement()
                .asString()
                .contains("could not look for the meeting's note, or delete it");

        captured.remember("Not written again");
        var cannotCompact = new DeletedMeetings(jdbc, Clock.systemUTC(), file().toString(), "") {
            @Override
            public void compact() {
                throw new DataAccessResourceFailureException("the disk is full");
            }
        };
        assertThat(deletionWith(cannotCompact, transaction)
                        .delete("Not written again", true, PERSON)
                        .toCheck())
                .anyMatch(left -> left.contains("unused parts of the database file"));
    }

    @Test
    @DisplayName("A refused deletion is not carried out by the next start either")
    void refusedIsRefusedForGood() {
        aMeetingWithEverything(TITLE);
        TransactionOperations cannotCommit = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return transaction.execute(status -> {
                    action.doInTransaction(status);
                    throw new DataAccessResourceFailureException("the database is locked");
                });
            }
        };
        assertThatThrownBy(() -> deletionWith(deleted, cannotCommit).delete(TITLE, true, PERSON))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("Nothing was deleted");

        deletion.start();

        assertThat(file()).as("a line here would delete it at the next start").doesNotExist();
        assertThat(deletion.all()).isEmpty();
        assertThat(captured.allTitles()).containsExactly(TITLE);
    }

    @Test
    @DisplayName("A step that begins during a deletion waits for it, and then does nothing")
    void aStepWaitsForADeletion() throws InterruptedException {
        var chain = aMeetingWithEverything(TITLE);
        var bus = new InMemoryEventBus();
        var handled = new ArrayList<PipelineEvent>();
        var step = new Thread(() -> bus.publish(captured(chain, TITLE)));
        TransactionOperations slow = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                step.start();
                await().until(() -> step.getState() == Thread.State.BLOCKED || !step.isAlive());
                return transaction.execute(action);
            }
        };
        var deleting = deletionWith(deleted, slow);
        deleting.guarding(bus).subscribe("summarise", ContentCaptured.class, handled::add);

        deleting.delete(TITLE, true, PERSON);
        step.join();

        assertThat(handled).isEmpty();
    }

    @Test
    @DisplayName("The demo keeps no file, because its reset brings its meetings back on purpose")
    void theDemoKeepsNoFile() {
        captured.remember(TITLE);
        deletionWith(new DeletedMeetings(jdbc, Clock.systemUTC(), file().toString(), "true"), transaction)
                .delete(TITLE, true, PERSON);

        assertThat(file()).doesNotExist();
    }

    private MeetingDeletion deletionWith(DeletedMeetings store, TransactionOperations transactions) {
        return new MeetingDeletion(
                "default", store, providers, new AuditTrail(audit, null, Clock.systemUTC()), transactions);
    }

    @Test
    @DisplayName("A passage quoted in the words an older version used goes too")
    void theOlderWords() {
        var chain = aMeetingWithEverything(TITLE);
        jdbc.update("UPDATE audit_entry SET detail = 'No candidate matched \"narwhal: soon\"'"
                + " WHERE step = 'MENTION_UNMATCHED'");

        deletion.delete(TITLE, true, PERSON);

        assertThat(audit.chain(chain)).extracting(AuditEntry::detail).noneMatch(detail -> detail.contains("narwhal"));
    }

    private void assertRefused(String title, boolean confirmed, Refused.Why why, String says) {
        assertThatThrownBy(() -> deletion.delete(title, confirmed, PERSON))
                .isInstanceOfSatisfying(
                        Refused.class, refused -> assertThat(refused.why()).isEqualTo(why))
                .hasMessageContaining(says);
    }

    private UUID aMeetingWithEverything(String title) {
        var chain = ChainId.next();
        everythingAbout(chain, title);
        return chain;
    }

    /** As the pipeline would leave it: every table, every step that quotes somebody, and notes in odd places. */
    private void everythingAbout(UUID chain, String title) {
        captured.remember(title);
        captured.confirmStored(title);
        var page = store(title);
        fileAway(title);
        var stored = new KnowledgeStored("default", chain, new Knowledge(page, content(title), summary()));
        var bus = new InMemoryEventBus();
        var trail = new AuditTrail(audit, bus, Clock.systemUTC());
        trail.start();
        new TriageRecorder(triage, bus).start();
        bus.publish(captured(chain, title));
        bus.publish(new ContentSummarised("default", chain, content(title), summary()));
        bus.publish(stored);
        bus.publish(new ActionApplied("default", chain, action("142", ActionType.COMMENT)));
        bus.publish(new ActionFailed("default", chain, action("143", ActionType.COMMENT), "GitHub said: tangerine"));
        var close = new ActionProposed("default", chain, action("144", ActionType.CLOSE));
        bus.publish(close);
        trail.accepted(close, SAM);
        trail.applied(close, "tangerine");
        trail.dismissed(new ActionProposed("default", chain, action("143", ActionType.COMMENT)), "a\ntangerine", SAM);
        var mention = new Mention("narwhal", null, 0.7, MODEL);
        trail.mentionUnmatched(stored, mention, 0.5);
        triage.addUnmatched("default", chain, mention, 0.5);
        var listed = triage.unmatched("default", 1).getFirst();
        trail.mentionLinked("default", listed, "142", SAM);
        trail.mentionDismissed("default", listed, SAM);
        trail.judgingFailed(stored, "tangerine");
        trail.requestNotProposed(stored, "145", "tangerine");
        fail(stored);
        trail.stepDismissed("default", failed.open("default").getFirst(), SAM);
        // One that an older version wrote, so CKA cannot read whose it is.
        jdbc.update(
                "INSERT INTO failed_event (subscriber, message_id, type, body, error, decision_failed, failed_at, state)"
                        + " VALUES ('action', ?, 'OldEvent', ?, 'x', 0, 0, 'DISMISSED')",
                UUID.randomUUID().toString(),
                new JsonMapper()
                        .writeValueAsBytes(Map.of("content", Map.of("title", title, "transcript", "pangolin"))));
        assertThat(jdbc.queryForList("SELECT state FROM action WHERE chain_id = ?", String.class, chain.toString()))
                .containsExactlyInAnyOrder(
                        ActionState.APPLIED.name(), ActionState.FAILED.name(), ActionState.PENDING.name());
    }

    private void fail(PipelineEvent event) {
        var properties = new MessageProperties();
        properties.setMessageId(UUID.randomUUID().toString());
        properties.setHeader("__TypeId__", event.getClass().getSimpleName());
        failed.add(
                "action",
                new Message(new JsonMapper().writeValueAsBytes(event), properties),
                new IllegalStateException("tangerine"));
    }

    private PageReference store(String title) {
        return providers.current("default").knowledge().store("default", content(title), summary());
    }

    /** One in a folder a person made, one Obsidian deleted, and one CKA was cut off while writing. */
    private void fileAway(String title) {
        try {
            for (var place : List.of("Archive/2026/a note.md", ".trash/a note.md", ".cka-writing-1.tmp")) {
                var page = data.resolve("vault").resolve(store(title).id());
                var to = data.resolve("vault").resolve(place);
                Files.createDirectories(to.getParent());
                if (Files.notExists(to)) {
                    Files.move(page, to);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ContentCaptured captured(UUID chain, String title) {
        return new ContentCaptured("default", chain, content(title));
    }

    private static CapturedContent content(String title) {
        return new CapturedContent("https://drive/" + "wombat", title, "General", "Tom: xylophone.", "quokka");
    }

    private static Summary summary() {
        return new Summary("marzipan", MODEL, 1);
    }

    private static Action action(String ticket, ActionType type) {
        return new Action(type, ticket, "xylophone", 0.95, 0.9, MODEL);
    }

    private static List<String> filesHolding(List<String> words) throws IOException {
        try (var files = Files.walk(data)) {
            return files.filter(Files::isRegularFile)
                    .filter(file -> words.stream().anyMatch(word -> holds(file, word)))
                    .map(Path::toString)
                    .sorted()
                    .toList();
        }
    }

    private static boolean holds(Path file, String word) {
        try {
            return file.toString().contains(word)
                    || new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1).contains(word);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
