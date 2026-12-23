package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.InMemoryEventBus;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionOperations;

/** A person's clicks, on a real database and a tracker that does as it is told. */
@SpringBootTest(properties = "cka.provider.eventbus=none")
@DisplayName("What a person accepts is done once, and the list says how it went (T15)")
class TriageServiceTest {

    @Autowired
    private JdbcOperations jdbc;

    @Autowired
    private AuditStore entries;

    @Autowired
    private TransactionOperations transaction;

    private final WorkItemProvider tracker = mock(WorkItemProvider.class);
    private final UUID chain = ChainId.next();
    private TriageStore store;
    private TriageService triage;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-triage-service-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void aMeetingWithNothingProposed() {
        List.of("meeting", "action", "audit_entry", "sqlite_sequence")
                .forEach(table -> jdbc.update("DELETE FROM " + table));
        store = new TriageStore(jdbc, Clock.systemUTC());
        store.addNote("default", chain, notes());
        triage = service(entries, tracker);
        when(tracker.close(any())).thenReturn(true);
    }

    @Test
    @DisplayName("An accepted comment says what an automatic one would, and the chain says who agreed")
    void anAcceptedCommentIsPosted() {
        propose(ActionType.COMMENT, "149");

        assertThat(triage.accept(List.of(1L), "Sam"))
                .extracting(TriagedAction::state, TriagedAction::decidedBy, TriagedAction::error)
                .containsExactly(tuple(ActionState.APPLIED, "Sam", null));

        verify(tracker).comment("149", new CommentPolicy(true).comment(chain, notes(), "about 149"));
        assertThat(entries.chain(chain))
                .extracting(AuditEntry::step, entry -> entry.decider().name(), AuditEntry::detail)
                .containsExactly(
                        tuple(AuditStep.ACTION_ACCEPTED, "Sam", "Accepted COMMENT on 149"),
                        tuple(AuditStep.ACTION_APPLIED, null, "Applied COMMENT on 149"));
        assertThat(entries.chain(chain)).allSatisfy(entry -> {
            assertThat(entry.confidence()).isEqualTo(0.7);
            assertThat(entry.producedBy()).isEqualTo(scorer());
        });
    }

    @Test
    @DisplayName("A rejected proposal is never carried out, and neither is accepting it afterwards")
    void aRejectionIsFinal() {
        propose(ActionType.CLOSE, "142");

        triage.reject(List.of(1L), "Sam");

        assertThat(triage.accept(List.of(1L), "Priya"))
                .extracting(TriagedAction::state, TriagedAction::decidedBy)
                .containsExactly(tuple(ActionState.REJECTED, "Sam"));
        verifyNoInteractions(tracker);
        assertThat(steps()).containsExactly(AuditStep.ACTION_REJECTED);
    }

    @Test
    @Timeout(20)
    @DisplayName("Two clicks at once post once: the second is told it is under way")
    void twoClicksPostOnce() throws Exception {
        propose(ActionType.COMMENT, "149");
        var posting = new CountDownLatch(1);
        var secondAnswered = new CountDownLatch(1);
        doAnswer(_ -> {
                    posting.countDown();
                    secondAnswered.await();
                    return null;
                })
                .when(tracker)
                .comment(any(), any());

        try (var clicks = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = clicks.submit(() -> triage.accept(List.of(1L), "Sam"));
            posting.await();
            try {
                // Also proves the database is not held while the tracker is slow: there is one connection.
                assertThat(triage.accept(List.of(1L), "Sam"))
                        .extracting(TriagedAction::state)
                        .containsExactly(ActionState.ACCEPTED);
            } finally {
                secondAnswered.countDown();
            }
            assertThat(first.get()).extracting(TriagedAction::state).containsExactly(ActionState.APPLIED);
        }

        verify(tracker, times(1)).comment(any(), any());
        assertThat(steps()).containsExactly(AuditStep.ACTION_ACCEPTED, AuditStep.ACTION_APPLIED);
    }

    @Test
    @DisplayName("Many clicks racing decide once")
    void aRaceDecidesOnce() throws Exception {
        propose(ActionType.CLOSE, "142");

        try (var clicks = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var click = 0; click < 20; click++) {
                var accepts = click % 2 == 0;
                clicks.submit(() -> accepts ? triage.accept(List.of(1L), "Sam") : triage.reject(List.of(1L), "Priya"));
            }
        }

        var accepted = triage.actions(null, 1).getFirst().state() == ActionState.APPLIED;
        verify(tracker, times(accepted ? 1 : 0)).close("142");
        assertThat(steps())
                .containsExactly(
                        accepted
                                ? new AuditStep[] {AuditStep.ACTION_ACCEPTED, AuditStep.ACTION_APPLIED}
                                : new AuditStep[] {AuditStep.ACTION_REJECTED});
    }

    @Test
    @DisplayName("CKA stopping halfway leaves one failure, claims nothing, repeats nothing, and the rest still wait")
    void aCrashIsNeitherRepeatedNorCalledDone() {
        propose(ActionType.COMMENT, "149");
        propose(ActionType.COMMENT, "150");
        // An Error is not caught, so nothing after it runs, as when the process is killed.
        doThrow(new Error("killed")).when(tracker).comment(any(), any());
        assertThatThrownBy(() -> triage.accept(List.of(1L, 2L), "Sam")).hasMessage("killed");
        assertThat(states()).containsExactly(ActionState.PENDING, ActionState.ACCEPTED);

        var restarted = service(entries, tracker);
        restarted.failInterrupted();
        restarted.failInterrupted();

        assertThat(restarted.accept(List.of(1L), "Sam"))
                .extracting(TriagedAction::state, TriagedAction::error)
                .containsExactly(tuple(
                        ActionState.FAILED,
                        "CKA stopped before this finished. It may have been done, so check the ticket"));
        assertThat(states()).containsExactly(ActionState.PENDING, ActionState.FAILED);
        verify(tracker, times(1)).comment(any(), any());
        assertThat(steps()).containsExactly(AuditStep.ACTION_ACCEPTED, AuditStep.ACTION_FAILED);
    }

    @Test
    @DisplayName("At startup, a failure that cannot be saved stops neither CKA nor the next one")
    void startupSurvivesAFailedSave() {
        propose(ActionType.COMMENT, "149");
        propose(ActionType.COMMENT, "150");
        jdbc.update("UPDATE action SET state = 'ACCEPTED', decided_by = 'Sam'");
        var failing = mock(AuditStore.class);
        doThrow(new IllegalStateException("disk full"))
                .doNothing()
                .when(failing)
                .record(any());

        service(failing, tracker).failInterrupted();
        assertThat(states()).containsExactlyInAnyOrder(ActionState.ACCEPTED, ActionState.FAILED);

        // With no audit store there is nowhere to write the entry, and the list still has to be true.
        service(null, tracker).failInterrupted();
        assertThat(states()).containsExactly(ActionState.FAILED, ActionState.FAILED);
    }

    @Test
    @DisplayName("Whatever arrived after the page loaded still waits")
    void onlyWhatWasNamedIsAccepted() {
        propose(ActionType.COMMENT, "149");
        propose(ActionType.COMMENT, "150");
        propose(ActionType.COMMENT, "151");

        triage.accept(List.of(1L, 2L), "Sam");

        assertThat(states()).containsExactly(ActionState.PENDING, ActionState.APPLIED, ActionState.APPLIED);
        verify(tracker, never()).comment(eq("151"), any());
        assertThat(jdbc.queryForList("SELECT decided_in_bulk FROM action ORDER BY id", Integer.class))
                .containsExactly(1, 1, null);
        triage.accept(List.of(3L), "Sam");
        assertThat(jdbc.queryForObject("SELECT decided_in_bulk FROM action WHERE id = 3", Integer.class))
                .isZero();
    }

    @Test
    @DisplayName("One ticket's failure is its own, and says why")
    void oneFailureCostsNoOther() {
        propose(ActionType.COMMENT, "149");
        propose(ActionType.COMMENT, "150");
        doThrow(new IllegalStateException("Could not comment on issue 149: it has been closed"))
                .when(tracker)
                .comment(eq("149"), any());

        // The same number twice is one request, not two.
        assertThat(triage.accept(List.of(1L, 2L, 1L), "Sam"))
                .extracting(TriagedAction::state, TriagedAction::error)
                .containsExactly(
                        tuple(ActionState.FAILED, "Could not comment on issue 149: it has been closed"),
                        tuple(ActionState.APPLIED, null));
        assertThat(entries.chain(chain))
                .extracting(AuditEntry::detail)
                .contains("Failed COMMENT on 149: Could not comment on issue 149: it has been closed");
    }

    @Test
    @DisplayName("A failure with no message is still a failure")
    void aFailureWithoutAMessageIsNotASuccess() {
        propose(ActionType.COMMENT, "149");
        doThrow(new NullPointerException()).when(tracker).comment(any(), any());

        assertThat(triage.accept(List.of(1L), "Sam"))
                .extracting(TriagedAction::state, TriagedAction::error)
                .containsExactly(tuple(ActionState.FAILED, "java.lang.NullPointerException"));
    }

    @Test
    @DisplayName("A ticket somebody had already closed counts as closed, and the chain says it was not CKA")
    void anAlreadyClosedTicketSaysSo() {
        propose(ActionType.CLOSE, "142");
        when(tracker.close("142")).thenReturn(false);

        assertThat(triage.accept(List.of(1L), "Sam"))
                .extracting(TriagedAction::state)
                .containsExactly(ActionState.APPLIED);
        assertThat(entries.chain(chain).getLast().detail()).isEqualTo("Applied CLOSE on 142: it was already closed");
    }

    @Test
    @DisplayName("A close is accepted by itself, never along with others")
    void aCloseIsNeverAcceptedInBulk() {
        propose(ActionType.COMMENT, "149");
        propose(ActionType.CLOSE, "142");

        assertThatThrownBy(() -> triage.accept(List.of(1L, 2L), "Sam"))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("Accept a close by itself");

        assertThat(states()).containsExactly(ActionState.PENDING, ActionState.PENDING);
        verifyNoInteractions(tracker);
        triage.reject(List.of(1L, 2L), "Sam");
        assertThat(states()).containsExactly(ActionState.REJECTED, ActionState.REJECTED);
    }

    @Test
    @DisplayName("One unknown number refuses the whole request")
    void anUnknownActionDecidesNothing() {
        propose(ActionType.COMMENT, "149");

        assertThatThrownBy(() -> triage.accept(List.of(1L, 99L), "Sam")).hasMessage("There is no action 99");

        // Another pipeline's action is as unknown as one that does not exist.
        jdbc.update("UPDATE action SET pipeline_id = 'team-b'");
        assertThatThrownBy(() -> triage.reject(List.of(1L), "Sam")).hasMessage("There is no action 1");
        jdbc.update("UPDATE action SET pipeline_id = 'default'");
        assertThat(states()).containsExactly(ActionState.PENDING);
        assertThat(entries.chain(chain)).isEmpty();
    }

    @Test
    @DisplayName("A decision that cannot be recorded is not made")
    void aDecisionAndItsEntryAreSavedTogether() {
        propose(ActionType.COMMENT, "149");
        var failing = mock(AuditStore.class);
        doThrow(new IllegalStateException("disk full")).when(failing).record(any());

        assertThatThrownBy(() -> service(failing, tracker).accept(List.of(1L), "Sam"))
                .hasMessage("disk full");

        assertThat(states()).containsExactly(ActionState.PENDING);
        verifyNoInteractions(tracker);
    }

    @Test
    @DisplayName("An outcome that cannot be saved is not claimed, and the others are still carried out")
    void anUnsavedOutcomeIsNotClaimed() {
        propose(ActionType.COMMENT, "149");
        propose(ActionType.COMMENT, "150");
        var failing = mock(AuditStore.class);
        doThrow(new IllegalStateException("disk full"))
                .when(failing)
                .record(argThat(entry -> entry != null && entry.detail().equals("Applied COMMENT on 149")));

        assertThat(service(failing, tracker).accept(List.of(1L, 2L), "Sam"))
                .extracting(TriagedAction::state)
                .containsExactly(ActionState.ACCEPTED, ActionState.APPLIED);
    }

    @Test
    @DisplayName("A comment about a meeting whose notes CKA cannot place fails, and says so")
    void aCommentNeedsItsMeeting() {
        propose(ActionType.COMMENT, "149");
        jdbc.update("DELETE FROM meeting");

        assertThat(triage.accept(List.of(1L), "Sam"))
                .extracting(TriagedAction::state, TriagedAction::error)
                .containsExactly(tuple(ActionState.FAILED, "CKA has no record of where this meeting's notes are"));
        verifyNoInteractions(tracker);
    }

    @Test
    @DisplayName("Without a tracker nothing is accepted, and without an audit store nothing is decided")
    void withoutAProviderTheProposalStillWaits() {
        propose(ActionType.COMMENT, "149");

        assertThatThrownBy(() -> service(entries, null).accept(List.of(1L), "Sam"))
                .hasMessageContaining("CKA_PROVIDER_WORKITEM");
        assertThatThrownBy(() -> service(null, tracker).reject(List.of(1L), "Sam"))
                .hasMessageContaining("CKA_PROVIDER_AUDIT");

        assertThat(states()).containsExactly(ActionState.PENDING);
        assertThat(service(entries, null).reject(List.of(1L), "Sam"))
                .extracting(TriagedAction::state)
                .containsExactly(ActionState.REJECTED);
    }

    private TriageService service(AuditStore audit, WorkItemProvider workItems) {
        return new TriageService(
                "default",
                store,
                audit == null ? null : new AuditTrail(audit, new InMemoryEventBus(), Clock.systemUTC()),
                workItems,
                new CommentPolicy(true),
                transaction);
    }

    private void propose(ActionType type, String ticket) {
        store.addAction(
                "default",
                chain,
                Action.builder()
                        .type(type)
                        .workItemId(ticket)
                        .excerpt("about " + ticket)
                        .confidence(0.7)
                        .threshold(0.9)
                        .decidedBy(scorer())
                        .build(),
                ActionState.PENDING,
                null);
    }

    /** Newest first. */
    private List<ActionState> states() {
        return triage.actions(null, 10).stream().map(TriagedAction::state).toList();
    }

    private List<AuditStep> steps() {
        return entries.chain(chain).stream().map(AuditEntry::step).toList();
    }

    private static Knowledge notes() {
        return Knowledge.builder()
                .page(PageReference.builder()
                        .id("refinement.md")
                        .location("file:///data/vault/refinement.md")
                        .build())
                .content(CapturedContent.builder()
                        .title("Sprint 14 refinement")
                        .contentType("Sprint Refinement")
                        .sourceUri("https://drive.example/refinement")
                        .transcript("Tom: hello.")
                        .build())
                .summary(Summary.builder()
                        .text("Hello.")
                        .producedBy(scorer())
                        .promptVersion(1)
                        .build())
                .build();
    }

    private static Provenance scorer() {
        return Provenance.builder()
                .provider("anthropic")
                .model("claude-sonnet-5")
                .build();
    }
}
