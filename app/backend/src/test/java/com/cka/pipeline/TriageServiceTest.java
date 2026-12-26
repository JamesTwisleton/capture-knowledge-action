package com.cka.pipeline;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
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
import com.cka.core.Decider;
import com.cka.core.Knowledge;
import com.cka.core.Mention;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.PipelineSettings;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import com.cka.provider.triage.UnmatchedMention;
import com.cka.provider.workitem.CloseReason;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.InMemoryEventBus;
import com.cka.testsupport.TestSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionOperations;

/** A person's clicks, on a real database and a tracker that does as it is told. */
@SpringBootTest(properties = "cka.provider.eventbus=none")
@DisplayName("What a person accepts or links is done once, and the list says how it went (T15, T23)")
class TriageServiceTest {

    private static final String TIMED_OUT = "Timed out. It may have been done, so check the ticket";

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
    private BiPredicate<PipelineSettings, Instant> sameTracker = (_, _) -> true;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-triage-service-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void aMeetingWithNothingProposed() {
        List.of("meeting", "action", "unmatched_mention", "audit_entry", "sqlite_sequence")
                .forEach(table -> jdbc.update("DELETE FROM " + table));
        store = new TriageStore(jdbc, Clock.systemUTC());
        store.addNote("default", chain, notes());
        triage = service(entries, tracker);
        when(tracker.close(any(), anyBoolean())).thenReturn(true);
        when(tracker.candidatePool())
                .thenReturn(List.of(ticket("149", false), ticket("150", false), ticket("7", true)));
    }

    @Test
    @DisplayName("An accepted comment says what an automatic one would, and the chain says who agreed")
    void anAcceptedCommentIsPosted() {
        propose(ActionType.COMMENT, "149");

        assertThat(triage.accept(List.of(1L), "Sam"))
                .extracting(TriagedAction::state, TriagedAction::decidedBy, TriagedAction::error)
                .containsExactly(tuple(ActionState.APPLIED, "Sam", null));

        verify(tracker).comment("149", new CommentPolicy(true, false, false).comment(chain, notes(), "about 149"));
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
    @DisplayName("After the tracker changed, ticket 149 is another ticket: nothing is accepted or retried there (T25)")
    void nothingIsDoneInAnotherTracker() {
        propose(ActionType.COMMENT, "149");
        propose(ActionType.COMMENT, "150");
        store.addAction("default", chain, action(ActionType.CLOSE, "149"), ActionState.FAILED, "Timed out");
        // Only the first is from after the change.
        jdbc.update("UPDATE action SET created_at = 1000 WHERE id > 1");
        sameTracker = (_, at) -> at.toEpochMilli() > 1000;
        triage = service(entries, tracker);

        assertThatThrownBy(() -> triage.accept(List.of(1L, 2L), "Sam"))
                .isInstanceOfSatisfying(Refused.class, refused -> {
                    assertThat(refused.why()).isEqualTo(Refused.Why.CONFLICT);
                    // An assistant could edit the settings, or reject it for good.
                    assertThat(refused.forAssistants())
                            .contains("Tell the user")
                            .doesNotContain("Change them back", "reject");
                })
                .hasMessageContaining("before its settings changed. Change them back, or reject this");
        assertThatThrownBy(() -> triage.retry(3, "Sam")).hasMessageEndingWith("or dismiss this");

        assertThat(states()).containsExactly(ActionState.FAILED, ActionState.PENDING, ActionState.PENDING);
        assertThat(entries.chain(chain)).isEmpty();
        verifyNoInteractions(tracker);

        // The words of a mention are about the old tracker's tickets too.
        store.addUnmatched("default", chain, mentioned("the flaky one"), 0.5);
        jdbc.update("UPDATE unmatched_mention SET found_at = 1000");
        assertThatThrownBy(() -> triage.link(1, "150", "Sam"))
                .isInstanceOfSatisfying(Refused.class, refused -> {
                    assertThat(refused.why()).isEqualTo(Refused.Why.CONFLICT);
                    assertThat(refused.forAssistants())
                            .contains("Tell the user")
                            .doesNotContain("Change them back");
                })
                .hasMessageContaining("Change them back, or dismiss this");
        assertThat(store.mention("default", 1).orElseThrow().state()).isEqualTo(UnmatchedMention.OPEN);

        // What needs no tracker still works, and what is decided is shown as it stands.
        triage.reject(List.of(1L, 2L), "Sam");
        triage.dismissFailed(3, "Sam");
        assertThat(triage.accept(List.of(1L, 2L), "Sam"))
                .extracting(TriagedAction::state)
                .containsOnly(ActionState.REJECTED);
        assertThat(triage.retry(3, "Sam").state()).isEqualTo(ActionState.DISMISSED);
    }

    @Test
    @DisplayName("An action says which tracker it is about, which counts more than when it was recorded (T25)")
    void anActionSaysWhichTracker() {
        when(tracker.tracker()).thenReturn("github acme/shop");
        sameTracker = (_, _) -> {
            throw new AssertionError("asked by time");
        };
        triage = service(entries, tracker);
        store.addAction("default", chain, about("149", "github acme/shop"), ActionState.PENDING, null);
        store.addAction("default", chain, about("7", "github acme/other"), ActionState.PENDING, null);
        store.addUnmatched("default", chain, mentioned("the flaky one"), 0.5);

        assertThatThrownBy(() -> triage.accept(List.of(2L), "Sam")).hasMessageContaining("is in the tracker CKA used");
        assertThat(triage.accept(List.of(1L), "Sam").getFirst().state()).isEqualTo(ActionState.APPLIED);
        sameTracker = (_, _) -> true;
        service(entries, tracker).link(1, "150", "Sam");
        assertThat(store.tracker(3)).contains("github acme/shop");

        when(tracker.tracker()).thenThrow(new IllegalStateException("There is no such provider"));
        assertThatThrownBy(() -> triage.accept(List.of(2L), "Sam"))
                .isInstanceOf(Refused.class)
                .hasMessage("There is no such provider");
        sameTracker = (_, _) -> false;
        store.addUnmatched("default", chain, mentioned("another"), 0.5);
        assertThatThrownBy(() -> service(entries, tracker).link(2, "150", "Sam"))
                .hasMessage("There is no such provider");
    }

    @Test
    @DisplayName(
            "Judged again in another tracker, a meeting's new proposal replaces the one nobody can accept now (T25)")
    void aProposalInAnotherTracker() {
        store.addAction("default", chain, about("149", "github acme/shop"), ActionState.PENDING, null);
        store.addAction("default", chain, about("149", "github acme/other"), ActionState.PENDING, null);
        // A page that still shows the first must not accept the second, which nobody has read.
        assertThatThrownBy(() -> triage.accept(List.of(1L), "Sam")).hasMessage("There is no action 1");
        assertThat(store.tracker(2)).contains("github acme/other");

        store.addAction("default", chain, about("150", "github acme/shop"), ActionState.FAILED, "Timed out");
        store.addAction("default", chain, about("150", "github acme/other"), ActionState.PENDING, null);
        assertThat(store.tracker(4)).contains("github acme/other");

        store.decide("default", 2, false, Decider.human("Sam"), false);
        store.addAction("default", chain, about("149", "github acme/shop"), ActionState.PENDING, null);
        assertThat(states()).containsExactlyInAnyOrder(ActionState.REJECTED, ActionState.PENDING);

        // One that somebody accepted, and that then failed, is theirs to retry.
        jdbc.update("UPDATE action SET state = 'FAILED', decided_by = 'Sam' WHERE id = 4");
        store.addAction("default", chain, about("150", "github acme/shop"), ActionState.PENDING, null);
        assertThat(store.tracker(4)).contains("github acme/other");
    }

    private static Action about(String ticket, String tracker) {
        return Action.builder()
                .type(ActionType.COMMENT)
                .workItemId(ticket)
                .excerpt("about " + ticket)
                .confidence(0.7)
                .threshold(0.9)
                .decidedBy(new Provenance("test", "test"))
                .tracker(tracker)
                .build();
    }

    @Test
    @DisplayName("A mention is not linked to a number this meeting has a comment on in the tracker before (T25)")
    void aLinkIsNotTakenForAnOldComment() {
        store.addAction("default", chain, action(ActionType.COMMENT, "149"), ActionState.APPLIED, null);
        store.addUnmatched("default", chain, mentioned("the flaky one"), 0.5);
        // The meeting was judged again after the tracker changed. The mention was found again, the comment was not.
        jdbc.update("UPDATE action SET created_at = 1000");
        jdbc.update("UPDATE unmatched_mention SET found_at = 1000");
        store.addUnmatched("default", chain, mentioned("the flaky one"), 0.5);
        sameTracker = (_, at) -> at.toEpochMilli() > 1000;
        triage = service(entries, tracker);

        assertThatThrownBy(() -> triage.link(1, "149", "Sam"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        // An assistant that can reach GitHub could post there, with no trace in CKA.
                        refused -> assertThat(refused.forAssistants())
                                .contains("Tell the user")
                                .doesNotContain("yourself", "dismiss"))
                .hasMessageContaining("149 of the tracker CKA used before");

        assertThat(mention().state()).isEqualTo("OPEN");
        verify(tracker, never()).comment(any(), any());
    }

    @Test
    @DisplayName("A comment points to its own meeting's notes, and not to another's")
    void aCommentPointsToItsOwnNotes() {
        var other = ChainId.next();
        store.addNote(
                "default",
                other,
                Knowledge.builder()
                        .page(PageReference.builder()
                                .id("other.md")
                                .location("file:///vault/other.md")
                                .build())
                        .content(notes().content())
                        .summary(notes().summary())
                        .build());
        propose(ActionType.COMMENT, "149");
        jdbc.update("UPDATE action SET chain_id = ?", other.toString());

        triage.accept(List.of(1L), "Sam");

        verify(tracker)
                .comment(
                        "149",
                        new CommentPolicy(true, false, false)
                                .comment(
                                        other,
                                        notes().content().sourceId(),
                                        notes().content().title(),
                                        "file:///vault/other.md",
                                        "about 149"));
    }

    @Test
    @DisplayName("An action whose end is recorded already gets no second end")
    void anActionEndsOnce() {
        propose(ActionType.COMMENT, "149");
        // As when a second CKA starts on the same database while the first is still posting.
        doAnswer(_ -> {
                    service(entries, tracker).failInterrupted();
                    return null;
                })
                .when(tracker)
                .comment(any(), any());

        triage.accept(List.of(1L), "Sam");

        assertThat(steps()).containsExactly(AuditStep.ACTION_ACCEPTED, AuditStep.ACTION_FAILED);
        assertThat(triage.actions(null, 10)).extracting(TriagedAction::state).containsExactly(ActionState.FAILED);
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
        verify(tracker, times(accepted ? 1 : 0)).close(eq("142"), anyBoolean());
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
    @DisplayName("A request is finished with the tracker it began with, and the next one uses the new tracker")
    void aRequestKeepsItsTracker() {
        propose(ActionType.COMMENT, "149");
        propose(ActionType.COMMENT, "150");
        propose(ActionType.COMMENT, "151");
        find("the login ticket");
        var next = mock(WorkItemProvider.class);
        var current = new AtomicReference<>(tracker);
        var lookups = new AtomicInteger();
        var service = serviceAsking(entries, () -> {
            lookups.incrementAndGet();
            return current.get();
        });
        doAnswer(_ -> {
                    current.set(next);
                    return null;
                })
                .when(tracker)
                .comment(eq("149"), any());

        service.accept(List.of(1L, 2L), "Sam");
        verify(tracker).comment(eq("150"), any());
        verifyNoInteractions(next);
        service.accept(List.of(3L), "Sam");
        verify(next).comment(eq("151"), any());

        // Linking looks the ticket up first, and then comments.
        when(next.candidatePool()).thenAnswer(_ -> {
            current.set(tracker);
            return List.of(ticket("160", false));
        });
        service.link(1, "160", "Sam");
        verify(next).comment(eq("160"), any());

        propose(ActionType.COMMENT, "152");
        var failed = triage.actions(null, 1).getFirst().id();
        doThrow(new IllegalStateException("GitHub is down"))
                .doNothing()
                .when(tracker)
                .comment(eq("152"), any());
        service.accept(List.of(failed), "Sam");
        assertThat(service.retry(failed, "Sam").state()).isEqualTo(ActionState.APPLIED);
        assertThat(lookups).as("one for each request").hasValue(5);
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
        when(tracker.close(eq("142"), anyBoolean())).thenReturn(false);

        assertThat(triage.accept(List.of(1L), "Sam"))
                .extracting(TriagedAction::state)
                .containsExactly(ActionState.APPLIED);
        assertThat(entries.chain(chain).getLast().detail()).isEqualTo("Applied CLOSE on 142: it was already closed");
    }

    @Test
    @DisplayName("Turned on, the ticket is closed first and then says why, and names who approved it only if asked to")
    void aCloseIsExplained() {
        propose(ActionType.CLOSE, "142");
        propose(ActionType.CLOSE, "143");

        service(TestSettings.explainingCloses(false, false)).accept(List.of(1L), "sam@example.com");
        service(TestSettings.explainingCloses(true, true)).accept(List.of(2L), "sam@example.com");

        var why = CloseReason.builder()
                .chainId(chain)
                .meeting("Sprint 14 refinement")
                .capturedAt(Instant.ofEpochMilli(ChainId.capturedAtEpochMilli(chain)))
                .confidence(0.7);
        var inOrder = inOrder(tracker);
        inOrder.verify(tracker).close("142", false);
        inOrder.verify(tracker).sayWhyClosed("142", why.build());
        inOrder.verify(tracker).close("143", false);
        inOrder.verify(tracker)
                .sayWhyClosed(
                        "143",
                        why.approvedBy("sam@example.com").excerpt("about 143").build());
    }

    @Test
    @DisplayName("A ticket somebody else had already closed is not explained: it was closed for their reason")
    void somebodyElsesCloseIsNotExplained() {
        propose(ActionType.CLOSE, "142");
        when(tracker.close(any(), anyBoolean())).thenReturn(false);

        service(TestSettings.explainingCloses(false, false)).accept(List.of(1L), "Sam");

        verify(tracker, never()).sayWhyClosed(any(), any());
    }

    @Test
    @DisplayName("When only the comment fails, the failure says the ticket is closed, and a retry finishes the comment")
    void aFailedExplanationIsRetried() {
        propose(ActionType.CLOSE, "142");
        var explaining = service(TestSettings.explainingCloses(false, true));
        doThrow(new IllegalStateException(TIMED_OUT)).doNothing().when(tracker).sayWhyClosed(any(), any());

        assertThat(explaining.accept(List.of(1L), "Sam"))
                .extracting(TriagedAction::state, TriagedAction::error)
                .containsExactly(tuple(
                        ActionState.FAILED,
                        "Ticket 142 is closed. The comment saying why was not confirmed: " + TIMED_OUT));

        // What a tracker says of a ticket that is closed already.
        when(tracker.close("142", true)).thenReturn(false);
        assertThat(explaining.retry(1L, "Priya").state()).isEqualTo(ActionState.APPLIED);

        assertThat(entries.chain(chain).getLast().detail())
                .isEqualTo(
                        "Applied CLOSE on 142: it was already closed, perhaps by an earlier try, and the ticket says why");
        // Both times it names the person who approved the close, not the one who retried.
        verify(tracker, times(2)).sayWhyClosed(eq("142"), argThat(why -> "Sam".equals(why.approvedBy())));
    }

    @Test
    @DisplayName("A failure on the way to the comment does not make the retry after it forget the comment")
    void anUnexplainedCloseIsRemembered() {
        propose(ActionType.CLOSE, "142");
        var explaining = service(TestSettings.explainingCloses(false, false));
        doThrow(new IllegalStateException("No")).doNothing().when(tracker).sayWhyClosed(any(), any());
        explaining.accept(List.of(1L), "Sam");
        doThrow(new IllegalStateException("Bad gateway"))
                .doReturn(false)
                .when(tracker)
                .close("142", true);

        assertThat(explaining.retry(1L, "Sam").error())
                .isEqualTo("Bad gateway. An earlier try found or left it closed."
                        + " The comment saying why was not confirmed");
        assertThat(explaining.retry(1L, "Sam").state()).isEqualTo(ActionState.APPLIED);

        verify(tracker, times(2)).sayWhyClosed(any(), any());
    }

    @Test
    @DisplayName("A comment refused twice gives the same failure twice, and not one that grows")
    void aCommentRefusedTwice() {
        propose(ActionType.CLOSE, "142");
        var explaining = service(TestSettings.explainingCloses(false, false));
        doThrow(new IllegalStateException("No")).when(tracker).sayWhyClosed(any(), any());
        var expected = "Ticket 142 is closed. The comment saying why was not confirmed: No";

        assertThat(explaining.accept(List.of(1L), "Sam").getFirst().error()).isEqualTo(expected);
        assertThat(explaining.retry(1L, "Sam").error()).isEqualTo(expected);
    }

    @Test
    @DisplayName("Settings that cannot be read stop a close before the ticket is touched")
    void unreadableSettingsCloseNothing() {
        propose(ActionType.CLOSE, "142");

        assertThat(service(PipelineSettings.from(new MockEnvironment(), Map.of()))
                        .accept(List.of(1L), "Sam"))
                .extracting(TriagedAction::state)
                .containsExactly(ActionState.FAILED);

        verify(tracker, never()).close(any(), anyBoolean());
    }

    @Test
    @DisplayName("Turned off before the retry, nothing is posted, and the audit trail does not claim that anything was")
    void turnedOffBeforeTheRetry() {
        propose(ActionType.CLOSE, "142");
        doThrow(new IllegalStateException("No")).when(tracker).sayWhyClosed(any(), any());
        service(TestSettings.explainingCloses(false, false)).accept(List.of(1L), "Sam");
        when(tracker.close("142", true)).thenReturn(false);

        triage.retry(1L, "Sam");

        verify(tracker, times(1)).sayWhyClosed(any(), any());
        assertThat(entries.chain(chain).getLast().detail())
                .isEqualTo("Applied CLOSE on 142: it was already closed, perhaps by an earlier try");
    }

    @Test
    @DisplayName("A close that never reached the tracker is not explained by a retry that finds somebody else's")
    void aRetryDoesNotClaimSomebodyElsesClose() {
        propose(ActionType.CLOSE, "142");
        var explaining = service(TestSettings.explainingCloses(false, false));
        doThrow(new IllegalStateException("Refused"))
                .doReturn(false)
                .when(tracker)
                .close(any(), anyBoolean());
        explaining.accept(List.of(1L), "Sam");

        assertThat(explaining.retry(1L, "Sam").state()).isEqualTo(ActionState.APPLIED);

        verify(tracker, never()).sayWhyClosed(any(), any());
    }

    @Test
    @DisplayName("CKA stopping between closing and saying why leaves a failure, and its retry says why")
    void aStopBeforeTheExplanation() {
        propose(ActionType.CLOSE, "142");
        var explaining = service(TestSettings.explainingCloses(false, false));
        doThrow(new Error("killed")).doNothing().when(tracker).sayWhyClosed(any(), any());
        assertThatThrownBy(() -> explaining.accept(List.of(1L), "Sam")).hasMessage("killed");

        explaining.failInterrupted();
        verify(tracker, times(1)).sayWhyClosed(any(), any());
        when(tracker.close("142", true)).thenReturn(false);

        assertThat(explaining.retry(1L, "Sam").state()).isEqualTo(ActionState.APPLIED);
        verify(tracker, times(2)).sayWhyClosed(any(), any());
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

    @Test
    @DisplayName("Linking a mention posts what accepting a comment would, and the chain says who linked it")
    void aLinkPostsTheComment() {
        find("the old payments ticket");

        assertThat(triage.link(1, "149", "Sam"))
                .extracting(UnmatchedMention::state, UnmatchedMention::workItemId, UnmatchedMention::decidedBy)
                .containsExactly("LINKED", "149", "Sam");

        verify(tracker)
                .comment(
                        "149",
                        new CommentPolicy(true, false, false).comment(chain, notes(), "the old payments ticket"));
        assertThat(triage.actions(null, 10))
                .extracting(TriagedAction::type, TriagedAction::state, TriagedAction::decidedBy)
                .containsExactly(tuple(ActionType.COMMENT, ActionState.APPLIED, "Sam"));
        assertThat(entries.chain(chain))
                .extracting(AuditEntry::step, entry -> entry.decider().name(), AuditEntry::detail)
                .containsExactly(
                        tuple(AuditStep.MENTION_LINKED, "Sam", "Linked to 149: \"the old payments ticket\""),
                        tuple(AuditStep.ACTION_APPLIED, null, "Applied COMMENT on 149"));
        assertThat(entries.chain(chain)).allSatisfy(entry -> {
            assertThat(entry.confidence()).isEqualTo(0.64);
            assertThat(entry.threshold()).isEqualTo(0.6);
            assertThat(entry.producedBy()).isEqualTo(scorer());
        });
    }

    @Test
    @DisplayName("A linked comment is evidence about neither the trust score nor the comment line")
    void aLinkedCommentIsNoEvidenceAboutTheLine() {
        find("the old payments ticket");

        triage.link(1, "149", "Sam");

        assertThat(entries.decisions("default", ActionType.COMMENT, Instant.EPOCH))
                .isEmpty();
        // A comment below its threshold was held back by the line. Calibration (T23, part 3) reads only those.
        assertThat(triage.actions(null, 10))
                .singleElement()
                .satisfies(action -> assertThat(action.confidence()).isGreaterThanOrEqualTo(action.threshold()));
        assertThat(jdbc.queryForObject("SELECT decided_in_bulk FROM action", Integer.class))
                .isZero();
    }

    @Test
    @Timeout(20)
    @DisplayName("Two clicks at once link once and post once, and the second does not wait for the tracker")
    void twoLinksPostOnce() throws Exception {
        find("the old payments ticket");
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
            var first = clicks.submit(() -> triage.link(1, "149", "Sam"));
            posting.await();
            try {
                assertThat(triage.link(1, "150", "Priya"))
                        .extracting(UnmatchedMention::workItemId, UnmatchedMention::decidedBy)
                        .containsExactly("149", "Sam");
            } finally {
                secondAnswered.countDown();
            }
            first.get();
        }

        verify(tracker, times(1)).comment(any(), any());
        assertThat(steps()).containsExactly(AuditStep.MENTION_LINKED, AuditStep.ACTION_APPLIED);
    }

    @Test
    @DisplayName("Links and dismissals racing decide once")
    void aRaceResolvesOnce() throws Exception {
        find("the old payments ticket");
        // Every link has read the mention as open before any click saves.
        var allLooking = new CyclicBarrier(11);
        when(tracker.candidatePool()).thenAnswer(_ -> {
            allLooking.await(10, SECONDS);
            return List.of(ticket("149", false), ticket("150", false));
        });

        var answers = new ArrayList<Future<UnmatchedMention>>();
        try (var clicks = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var click = 0; click < 10; click++) {
                var ticket = click % 2 == 0 ? "149" : "150";
                answers.add(clicks.submit(() -> triage.link(1, ticket, "Sam")));
            }
            answers.add(clicks.submit(() -> {
                allLooking.await(10, SECONDS);
                return triage.dismiss(1, "Priya");
            }));
        }

        for (var answer : answers) {
            assertThat(answer.get()).as("what every click is told").isEqualTo(mention());
        }

        var linked = mention().state().equals("LINKED");
        verify(tracker, times(linked ? 1 : 0)).comment(any(), any());
        assertThat(steps())
                .containsExactly(
                        linked
                                ? new AuditStep[] {AuditStep.MENTION_LINKED, AuditStep.ACTION_APPLIED}
                                : new AuditStep[] {AuditStep.MENTION_DISMISSED});
    }

    @Test
    @DisplayName("A dismissed mention stays dismissed: linking it, or the same event arriving again, changes nothing")
    void aDismissalIsFinal() {
        find("the old payments ticket");

        assertThat(service(entries, null).dismiss(1, "Sam"))
                .extracting(UnmatchedMention::state, UnmatchedMention::workItemId, UnmatchedMention::decidedBy)
                .containsExactly("DISMISSED", null, "Sam");
        find("the old payments ticket");

        assertThat(triage.link(1, "149", "Priya")).isEqualTo(mention());
        // Already answered, so what the ticket is no longer matters.
        assertThat(triage.link(1, "no such ticket", "Priya")).isEqualTo(mention());
        assertThat(triage.dismiss(1, "Priya")).isEqualTo(mention());
        assertThat(mention())
                .extracting(UnmatchedMention::state, UnmatchedMention::decidedBy)
                .containsExactly("DISMISSED", "Sam");
        verify(tracker, never()).comment(any(), any());
        assertThat(entries.chain(chain))
                .extracting(AuditEntry::step, entry -> entry.decider().name(), AuditEntry::detail)
                .containsExactly(tuple(
                        AuditStep.MENTION_DISMISSED, "Sam", "Dismissed as no ticket: \"the old payments ticket\""));
    }

    @Test
    @DisplayName("A linked mention cannot be dismissed afterwards")
    void aLinkIsFinal() {
        find("the old payments ticket");
        triage.link(1, "149", "Sam");

        assertThat(triage.dismiss(1, "Priya"))
                .extracting(UnmatchedMention::state, UnmatchedMention::workItemId, UnmatchedMention::decidedBy)
                .containsExactly("LINKED", "149", "Sam");
        assertThat(steps()).containsExactly(AuditStep.MENTION_LINKED, AuditStep.ACTION_APPLIED);
    }

    @Test
    @DisplayName("When the comment cannot be posted the mention is linked, and the comment is a failure that says why")
    void aFailedLinkIsAFailedAction() {
        find("the old payments ticket");
        doThrow(new IllegalStateException("GitHub answered 500")).when(tracker).comment(any(), any());

        assertThat(triage.link(1, "149", "Sam").state()).isEqualTo("LINKED");

        assertThat(triage.actions(null, 10))
                .extracting(TriagedAction::state, TriagedAction::error)
                .containsExactly(tuple(ActionState.FAILED, "GitHub answered 500"));
        assertThat(steps()).containsExactly(AuditStep.MENTION_LINKED, AuditStep.ACTION_FAILED);
    }

    @Test
    @DisplayName("CKA stopping while it posts a linked comment leaves a failure, and repeats nothing")
    void aCrashWhileLinkingIsNotRepeated() {
        find("the old payments ticket");
        doThrow(new Error("killed")).when(tracker).comment(any(), any());
        assertThatThrownBy(() -> triage.link(1, "149", "Sam")).hasMessage("killed");

        triage.failInterrupted();
        triage.link(1, "149", "Sam");

        assertThat(states()).containsExactly(ActionState.FAILED);
        verify(tracker, times(1)).comment(any(), any());
    }

    @ParameterizedTest
    @DisplayName("Only an open ticket on the configured tracker's own list can be linked, by its exact number")
    @ValueSource(strings = {"151", "7", "other/shop#149", "https://github.com/other/shop/issues/149", " 149", "0149"})
    void onlyAListedTicketCanBeLinked(String ticket) {
        find("the old payments ticket");

        assertThatThrownBy(() -> triage.link(1, ticket, "Sam"))
                .isInstanceOf(Refused.class)
                .hasMessage(ticket.equals("7") ? "Ticket 7 has been closed" : "There is no ticket " + ticket);

        assertNothingLinked();
    }

    @Test
    @DisplayName("A tracker that cannot be read leaves the mention open, and the refusal says why")
    void anUnreadableTrackerLinksNothing() {
        find("the old payments ticket");
        when(tracker.candidatePool()).thenThrow(new IllegalStateException("GitHub answered 401"));

        assertThatThrownBy(() -> triage.link(1, "149", "Sam"))
                .isInstanceOf(Refused.class)
                .hasMessage("Could not look for the ticket: GitHub answered 401");

        assertNothingLinked();
    }

    @Test
    @DisplayName("A second mention of the same ticket is linked without a second comment")
    void theMeetingCommentsOnceOnATicket() {
        find("the old payments ticket");
        find("that payments thing");

        triage.link(1, "149", "Sam");
        assertThat(triage.link(2, "149", "Sam").state()).isEqualTo("LINKED");

        verify(tracker, times(1)).comment(any(), any());
        assertThat(states()).containsExactly(ActionState.APPLIED);
        assertThat(steps())
                .containsExactly(AuditStep.MENTION_LINKED, AuditStep.ACTION_APPLIED, AuditStep.MENTION_LINKED);
    }

    @Test
    @Timeout(20)
    @DisplayName("A second mention of a ticket, linked while the first is still being posted, posts nothing")
    void aSecondMentionDoesNotPostWhileTheFirstDoes() {
        find("the old payments ticket");
        find("that payments thing");
        doAnswer(_ -> triage.link(2, "149", "Priya"))
                .doThrow(new AssertionError("posted twice"))
                .when(tracker)
                .comment(any(), any());

        triage.link(1, "149", "Sam");

        verify(tracker, times(1)).comment(any(), any());
        assertThat(states()).containsExactly(ActionState.APPLIED);
        assertThat(store.unmatched("default", 50))
                .extracting(UnmatchedMention::state)
                .containsExactly("LINKED", "LINKED");
    }

    @Test
    @DisplayName("While CKA cannot place the meeting's notes, a link is refused and the mention stays open")
    void aLinkNeedsItsMeeting() {
        find("the old payments ticket");
        jdbc.update("DELETE FROM meeting");

        assertThatThrownBy(() -> triage.link(1, "149", "Sam"))
                .isInstanceOf(Refused.class)
                .hasMessage("CKA has no record of where this meeting's notes are");

        assertNothingLinked();
    }

    @ParameterizedTest
    @DisplayName("A comment on that ticket that waits, failed or was rejected is not overridden: the link is refused")
    @EnumSource(
            value = ActionState.class,
            names = {"PENDING", "REJECTED", "FAILED", "DISMISSED"})
    void aLinkNeverOverridesTheMeetingsComment(ActionState state) {
        find("the old payments ticket");
        propose(ActionType.COMMENT, "149");
        jdbc.update("UPDATE action SET state = ?, decided_by = 'Priya', error = 'GitHub answered 500'", state.name());

        assertThatThrownBy(() -> triage.link(1, "149", "Sam"))
                .isInstanceOf(Refused.class)
                .hasMessage("This meeting's comment on 149 "
                        + switch (state) {
                            case PENDING -> "is waiting for a decision. Decide that first";
                            case REJECTED -> "was rejected by Priya";
                            case DISMISSED -> "was dismissed after it failed";
                            default -> "was not confirmed: GitHub answered 500. Retry that first";
                        });

        assertThat(states()).containsExactly(state);
        assertThat(mention().state()).isEqualTo("OPEN");
        assertThat(steps()).isEmpty();
        verify(tracker, never()).comment(any(), any());
    }

    @Test
    @DisplayName("A pending close of the same ticket does not stand in a link's way")
    void aCloseIsNotTheMeetingsComment() {
        find("the old payments ticket");
        propose(ActionType.CLOSE, "149");

        triage.link(1, "149", "Sam");

        assertThat(states()).containsExactly(ActionState.APPLIED, ActionState.PENDING);
        verify(tracker, never()).close(any(), anyBoolean());
    }

    @Test
    @DisplayName("A mention that is unknown, or another pipeline's, is refused")
    void anUnknownMentionIsRefused() {
        store.addUnmatched("team-b", chain, mentioned("theirs"), 0.6);

        for (var id : List.of(1L, 99L)) {
            assertThatThrownBy(() -> triage.link(id, "149", "Sam")).hasMessage("There is no unmatched mention " + id);
            assertThatThrownBy(() -> triage.dismiss(id, "Sam")).hasMessage("There is no unmatched mention " + id);
        }

        assertThat(store.unmatched("team-b", 50))
                .extracting(UnmatchedMention::state)
                .containsExactly("OPEN");
        verify(tracker, never()).comment(any(), any());
    }

    @Test
    @DisplayName("A link or a dismissal that cannot be recorded is not made")
    void aResolutionAndItsEntryAreSavedTogether() {
        find("the old payments ticket");
        var failing = mock(AuditStore.class);
        doThrow(new IllegalStateException("disk full")).when(failing).record(any());
        var unrecorded = service(failing, tracker);

        assertThatThrownBy(() -> unrecorded.link(1, "149", "Sam")).hasMessage("disk full");
        assertThatThrownBy(() -> unrecorded.dismiss(1, "Sam")).hasMessage("disk full");

        assertNothingLinked();
    }

    @Test
    @DisplayName("Linking needs a tracker, and neither linking nor dismissing happens without an audit store")
    void withoutAProviderTheMentionStaysOpen() {
        find("the old payments ticket");

        assertThatThrownBy(() -> service(entries, null).link(1, "149", "Sam"))
                .hasMessageContaining("CKA_PROVIDER_WORKITEM");
        assertThatThrownBy(() -> service(null, tracker).link(1, "149", "Sam"))
                .hasMessageContaining("CKA_PROVIDER_AUDIT");
        assertThatThrownBy(() -> service(null, tracker).dismiss(1, "Sam")).hasMessageContaining("CKA_PROVIDER_AUDIT");

        assertNothingLinked();
    }

    @Test
    @DisplayName("A retry carries out what failed, and the first approval stands")
    void aRetryCarriesItOut() {
        propose(ActionType.CLOSE, "142");
        failOnce(new IllegalStateException("Bad credentials")).close(any(), anyBoolean());
        triage.accept(List.of(1L), "Sam");

        assertThat(triage.retry(1L, "Priya"))
                .extracting(TriagedAction::state, TriagedAction::error, TriagedAction::decidedBy)
                .containsExactly(ActionState.APPLIED, null, "Sam");

        verify(tracker).close("142", false);
        // Only the second says it is a retry, which must leave a reopened ticket open.
        verify(tracker).close("142", true);
        assertThat(entries.chain(chain))
                .extracting(AuditEntry::step, entry -> entry.decider().name(), AuditEntry::detail)
                .containsExactly(
                        tuple(AuditStep.ACTION_ACCEPTED, "Sam", "Accepted CLOSE on 142"),
                        tuple(AuditStep.ACTION_FAILED, null, "Failed CLOSE on 142: Bad credentials"),
                        tuple(AuditStep.ACTION_RETRIED, "Priya", "Retried CLOSE on 142"),
                        tuple(AuditStep.ACTION_APPLIED, null, "Applied CLOSE on 142"));
        assertThat(AuditStep.humanDecisions())
                .containsExactlyInAnyOrder(AuditStep.ACTION_ACCEPTED, AuditStep.ACTION_REJECTED);
    }

    @Test
    @DisplayName("What a person decided about a proposal stays as calibration will read it (T23)")
    void theVerdictOnTheProposalStays() {
        propose(ActionType.COMMENT, "149");
        propose(ActionType.COMMENT, "150");
        doThrow(new IllegalStateException("Bad credentials")).when(tracker).comment(any(), any());
        triage.accept(List.of(1L, 2L), "Sam");
        var columns = "SELECT decided_by, decided_at, decided_in_bulk, confidence, threshold FROM action ORDER BY id";
        var before = jdbc.queryForList(columns);

        triage.retry(1L, "Priya");
        triage.dismissFailed(2L, "Priya");

        assertThat(jdbc.queryForList(columns)).isEqualTo(before);
    }

    @Test
    @DisplayName("A comment CKA tried by itself can be retried, and is still nobody's decision")
    void anAutomaticCommentCanBeRetried() {
        fail("149", "GitHub answered 502");

        assertThat(triage.retry(1L, "Sam"))
                .extracting(TriagedAction::state, TriagedAction::decidedBy)
                .containsExactly(ActionState.APPLIED, null);
        verify(tracker).comment("149", new CommentPolicy(true, false, false).comment(chain, notes(), "about 149"));
    }

    @Test
    @Timeout(20)
    @DisplayName("Two clicks on retry try once: the second is told it is under way")
    void twoRetriesTryOnce() throws Exception {
        fail("149", "GitHub answered 502");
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
            var first = clicks.submit(() -> triage.retry(1L, "Sam"));
            posting.await();
            try {
                assertThat(triage.retry(1L, "Sam"))
                        .extracting(TriagedAction::state, TriagedAction::error)
                        .containsExactly(ActionState.ACCEPTED, null);
                assertThat(triage.dismissFailed(1L, "Sam").state()).isEqualTo(ActionState.ACCEPTED);
            } finally {
                secondAnswered.countDown();
            }
            assertThat(first.get().state()).isEqualTo(ActionState.APPLIED);
        }

        verify(tracker, times(1)).comment(any(), any());
        assertThat(steps()).containsExactly(AuditStep.ACTION_RETRIED, AuditStep.ACTION_APPLIED);
    }

    @Test
    @DisplayName("Retry and dismiss racing do one or the other, once")
    void aRaceOverAFailureHasOneWinner() {
        fail("149", "GitHub answered 502");

        try (var clicks = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var click = 0; click < 20; click++) {
                var retries = click % 2 == 0;
                clicks.submit(() -> retries ? triage.retry(1L, "Sam") : triage.dismissFailed(1L, "Priya"));
            }
        }

        var retried = states().equals(List.of(ActionState.APPLIED));
        verify(tracker, times(retried ? 1 : 0)).comment(any(), any());
        assertThat(steps())
                .containsExactly(
                        retried
                                ? new AuditStep[] {AuditStep.ACTION_RETRIED, AuditStep.ACTION_APPLIED}
                                : new AuditStep[] {AuditStep.ACTION_DISMISSED});
    }

    @Test
    @DisplayName(
            "A retry that fails again says why, can be retried, and never forgets that an earlier try may have arrived")
    void aRetryCanFailAgain() {
        fail("149", TIMED_OUT);
        doThrow(new IllegalStateException("Bad credentials"), new IllegalStateException("Still bad"))
                .doNothing()
                .when(tracker)
                .comment(any(), any());

        var expected = List.of(
                "Bad credentials. An earlier try may have been done, so check the ticket",
                "Still bad. An earlier try may have been done, so check the ticket");
        for (var error : expected) {
            assertThat(triage.retry(1L, "Sam"))
                    .extracting(TriagedAction::state, TriagedAction::error)
                    .containsExactly(ActionState.FAILED, error);
        }

        assertThat(triage.retry(1L, "Sam").state()).isEqualTo(ActionState.APPLIED);
        assertThat(steps())
                .containsExactly(
                        AuditStep.ACTION_RETRIED,
                        AuditStep.ACTION_FAILED,
                        AuditStep.ACTION_RETRIED,
                        AuditStep.ACTION_FAILED,
                        AuditStep.ACTION_RETRIED,
                        AuditStep.ACTION_APPLIED);
    }

    @Test
    @DisplayName("A retry says it may have been done only if some try may have been")
    void aPlainFailureStaysPlain() {
        fail("149", "Bad credentials");
        doThrow(new IllegalStateException("Still bad"), new IllegalStateException(TIMED_OUT))
                .when(tracker)
                .comment(any(), any());

        assertThat(triage.retry(1L, "Sam").error()).isEqualTo("Still bad");
        assertThat(triage.retry(1L, "Sam").error()).isEqualTo(TIMED_OUT);
        // And it is said once.
        assertThat(triage.retry(1L, "Sam").error()).isEqualTo(TIMED_OUT);
    }

    @Test
    @DisplayName("CKA stopping during a retry leaves a failure that can be retried after the restart")
    void aCrashDuringARetry() {
        fail("149", "Bad credentials");
        doThrow(new Error("killed")).doNothing().when(tracker).comment(any(), any());
        assertThatThrownBy(() -> triage.retry(1L, "Sam")).hasMessage("killed");

        var restarted = service(entries, tracker);
        restarted.failInterrupted();
        assertThat(restarted.actions(null, 1).getFirst().error())
                .isEqualTo("CKA stopped before this finished. It may have been done, so check the ticket");

        assertThat(restarted.retry(1L, "Sam").state()).isEqualTo(ActionState.APPLIED);
    }

    @Test
    @DisplayName(
            "A dismissed failure is never tried again, keeps its reason, and stays dismissed whatever arrives later")
    void aDismissedFailureStaysDismissed() {
        fail("149", TIMED_OUT);

        assertThat(triage.dismissFailed(1L, "Sam"))
                .extracting(TriagedAction::state, TriagedAction::error, TriagedAction::decidedBy)
                .containsExactly(ActionState.DISMISSED, TIMED_OUT, null);

        triage.retry(1L, "Priya");
        triage.dismissFailed(1L, "Priya");
        service(entries, tracker).failInterrupted();
        fail("149", "Again");
        store.addAction("default", chain, action(ActionType.COMMENT, "149"), ActionState.PENDING, null);
        store.addAction("default", chain, action(ActionType.COMMENT, "149"), ActionState.APPLIED, null);

        assertThat(states()).containsExactly(ActionState.DISMISSED);
        assertThat(entries.chain(chain).getFirst())
                .extracting(AuditEntry::actionType, AuditEntry::confidence, AuditEntry::producedBy)
                .containsExactly(ActionType.COMMENT, 0.7, scorer());
        verifyNoInteractions(tracker);
        assertThat(entries.chain(chain))
                .extracting(AuditEntry::step, entry -> entry.decider().name(), AuditEntry::detail)
                .containsExactly(tuple(
                        AuditStep.ACTION_DISMISSED, "Sam", "Dismissed COMMENT on 149, which had failed: " + TIMED_OUT));
    }

    @ParameterizedTest
    @EnumSource(
            value = ActionState.class,
            names = {"FAILED"},
            mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("Only a failure can be retried or dismissed")
    void onlyAFailureCanBeRetriedOrDismissed(ActionState state) {
        store.addAction("default", chain, action(ActionType.COMMENT, "149"), state, null);

        assertThat(triage.retry(1L, "Sam").state()).isEqualTo(state);
        assertThat(triage.dismissFailed(1L, "Sam").state()).isEqualTo(state);

        verifyNoInteractions(tracker);
        assertThat(entries.chain(chain)).isEmpty();
    }

    @Test
    @DisplayName("Another pipeline's failure, or one that does not exist, is unknown")
    void anUnknownFailureIsRefused() {
        fail("149", "GitHub answered 502");
        jdbc.update("UPDATE action SET pipeline_id = 'team-b'");

        assertThatThrownBy(() -> triage.retry(1L, "Sam")).hasMessage("There is no action 1");
        assertThatThrownBy(() -> triage.dismissFailed(1L, "Sam")).hasMessage("There is no action 1");
        assertThat(store.retry("default", 1L)).isFalse();
        assertThat(store.dismiss("default", 1L)).isFalse();
    }

    @Test
    @DisplayName("A retry or a dismissal that cannot be recorded is not made, and one that cannot work is refused")
    void aRetryAndItsEntryAreSavedTogether() {
        fail("149", "GitHub answered 502");
        var failing = mock(AuditStore.class);
        doThrow(new IllegalStateException("disk full")).when(failing).record(any());

        assertThatThrownBy(() -> service(failing, tracker).retry(1L, "Sam")).hasMessage("disk full");
        assertThatThrownBy(() -> service(failing, tracker).dismissFailed(1L, "Sam"))
                .hasMessage("disk full");
        assertThatThrownBy(() -> service(entries, null).retry(1L, "Sam")).hasMessageContaining("CKA_PROVIDER_WORKITEM");
        assertThatThrownBy(() -> service(null, tracker).retry(1L, "Sam")).hasMessageContaining("CKA_PROVIDER_AUDIT");
        assertThatThrownBy(() -> service(null, tracker).dismissFailed(1L, "Sam"))
                .hasMessageContaining("CKA_PROVIDER_AUDIT");

        assertThat(states()).containsExactly(ActionState.FAILED);
        verifyNoInteractions(tracker);
        // Giving up needs no tracker.
        assertThat(service(entries, null).dismissFailed(1L, "Sam").state()).isEqualTo(ActionState.DISMISSED);
    }

    /** An automatic comment that failed. */
    private void fail(String ticket, String error) {
        store.addAction("default", chain, action(ActionType.COMMENT, ticket), ActionState.FAILED, error);
    }

    private WorkItemProvider failOnce(RuntimeException failure) {
        return doThrow(failure).doReturn(true).when(tracker);
    }

    private void assertNothingLinked() {
        assertThat(mention().state()).isEqualTo("OPEN");
        assertThat(states()).isEmpty();
        assertThat(steps()).isEmpty();
        verify(tracker, never()).comment(any(), any());
    }

    private void find(String excerpt) {
        store.addUnmatched("default", chain, mentioned(excerpt), 0.6);
    }

    private static Mention mentioned(String excerpt) {
        return Mention.builder()
                .excerpt(excerpt)
                .confidence(0.64)
                .scoredBy(scorer())
                .build();
    }

    private UnmatchedMention mention() {
        return store.mention("default", 1).orElseThrow();
    }

    private static WorkItem ticket(String id, boolean closed) {
        return WorkItem.builder()
                .id(id)
                .title("Ticket " + id)
                .url("https://github.example/issues/" + id)
                .type(WorkItemType.OTHER)
                .providerTypeName("Issue")
                .closed(closed)
                .build();
    }

    private TriageService service(AuditStore audit, WorkItemProvider workItems) {
        return serviceAsking(audit, () -> workItems);
    }

    private TriageService service(PipelineSettings settings) {
        return service(entries, () -> tracker, settings);
    }

    private TriageService serviceAsking(AuditStore audit, Supplier<WorkItemProvider> workItems) {
        return service(audit, workItems, TestSettings.rules(10, true));
    }

    private TriageService service(AuditStore audit, Supplier<WorkItemProvider> workItems, PipelineSettings settings) {
        return new TriageService(
                "default",
                store,
                audit == null ? null : new AuditTrail(audit, new InMemoryEventBus(), Clock.systemUTC()),
                _ -> new ProviderSet(null, null, null, workItems.get(), settings),
                sameTracker,
                transaction);
    }

    private void propose(ActionType type, String ticket) {
        store.addAction("default", chain, action(type, ticket), ActionState.PENDING, null);
    }

    private static Action action(ActionType type, String ticket) {
        return Action.builder()
                .type(type)
                .workItemId(ticket)
                .excerpt("about " + ticket)
                .confidence(0.7)
                .threshold(0.9)
                .decidedBy(scorer())
                .build();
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
