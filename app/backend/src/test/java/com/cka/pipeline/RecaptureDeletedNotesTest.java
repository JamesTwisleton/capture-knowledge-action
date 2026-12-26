package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.core.PageReference;
import com.cka.provider.ProviderSet;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.capture.SqlCapturedItems;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.testsupport.EmptyDatabase;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@DisplayName("Deleting a note from the knowledge store asks for the meeting again")
@ExtendWith(OutputCaptureExtension.class)
class RecaptureDeletedNotesTest {

    /** The IDs of the pages each store still has. */
    private final Set<String> inTheVault = new HashSet<>();

    private final Set<String> inAnotherVault = new HashSet<>();

    private final KnowledgeProvider vault = storeCalled("vault", inTheVault);
    private final KnowledgeProvider anotherVault = storeCalled("another vault", inAnotherVault);
    private KnowledgeProvider inUse = vault;

    private ContentListener capture = mock(ContentListener.class);
    private CapturedItems captured;
    private RecaptureDeletedNotes reconciler;

    @BeforeEach
    void nothingYet(@TempDir Path folder) {
        captured = new SqlCapturedItems("team-b", EmptyDatabase.in(folder), Clock.systemUTC());
        reconciler = every(Duration.ofMinutes(1));
    }

    private RecaptureDeletedNotes every(Duration interval) {
        return new RecaptureDeletedNotes(
                "team-b", captured, _ -> new ProviderSet(capture, null, inUse, null, null, null), interval);
    }

    private KnowledgeProvider storeCalled(String name, Set<String> pages) {
        var store = mock(KnowledgeProvider.class);
        when(store.storeId()).thenReturn(name);
        when(store.deleted(eq("team-b"), any())).thenAnswer(call -> {
            Set<String> asked = call.getArgument(1);
            return asked.stream().filter(id -> !pages.contains(id)).collect(Collectors.toSet());
        });
        return store;
    }

    /** Captured, and its note written to the store in use. The page's ID is the meeting's. */
    private void stored(String... meetings) {
        for (var meeting : meetings) {
            captured.remember(meeting, "Stand-up");
            captured.confirmStored(
                    meeting,
                    PageReference.builder()
                            .store(inUse.storeId())
                            .id(meeting)
                            .location("x")
                            .build());
            (inUse == vault ? inTheVault : inAnotherVault).add(meeting);
        }
    }

    private void reconcileTwice() {
        reconciler.reconcileOnce();
        reconciler.reconcileOnce();
    }

    private void isRemembered(String... meetings) {
        assertThat(List.of(meetings)).allMatch(captured::alreadyCaptured);
    }

    @Test
    @DisplayName("A meeting whose note has been deleted is forgotten, and another with its title is not")
    void aMeetingWhoseNoteWasDeletedIsForgotten() {
        stored("first", "second");
        inTheVault.remove("first");

        reconcileTwice();

        assertThat(captured.alreadyCaptured("first")).isFalse();
        isRemembered("second");
    }

    @Test
    @DisplayName("A meeting whose note has not been written yet is not mistaken for a deleted one")
    void aMeetingWhoseNoteIsNotWrittenYetIsKept() {
        // The failure this prevents filled a real vault: a meeting is remembered when it is
        // handed on and its note appears only after summarising, so a reconcile in between saw
        // no note, forgot the meeting, and the next poll captured it again — another summary,
        // another timestamped note, on every poll.
        captured.remember("waiting", "Stand-up");

        reconcileTwice();

        isRemembered("waiting");
        verify(vault, never()).deleted(any(), any());
    }

    @Test
    @DisplayName("Changing the notes product or folder makes no note look deleted, and changing back works")
    void anotherStoreHoldsNoneOfThem() {
        stored("one", "two", "three");
        inUse = anotherVault;
        reconcileTwice();
        isRemembered("one", "two", "three");

        // Neither while the new one is in use.
        stored("four");
        inAnotherVault.remove("four");
        reconcileTwice();
        assertThat(captured.alreadyCaptured("four")).isFalse();
        isRemembered("one", "two", "three");

        inUse = vault;
        inTheVault.remove("one");
        reconcileTwice();
        assertThat(captured.alreadyCaptured("one")).isFalse();
        isRemembered("two", "three");
    }

    @Test
    @DisplayName("While capture is off nothing is forgotten, because nothing would capture it again (T25)")
    void withoutCapture() {
        stored("first", "second");
        inTheVault.remove("first");
        capture = null;

        reconcileTwice();

        isRemembered("first", "second");
    }

    @Test
    @DisplayName("With no notes product, and with a note from before T24, nothing is forgotten")
    void whatCannotBeAskedAboutIsKept(CapturedOutput log) {
        captured.remember("old", "Stand-up");
        captured.confirmStored(
                "old", PageReference.builder().id("Stand-up.md").location("x").build());
        reconcileTwice();

        stored("new");
        inUse = null;
        reconcileTwice();

        isRemembered("old", "new");
        assertThat(log).as("this is a setting, not a fault").doesNotContain("Could not check");
    }

    @Test
    @DisplayName("Stopping it stops the checking, so no thread outlives its context")
    void stoppingItStopsTheChecking() throws InterruptedException {
        // The failure this prevents was visible in a running stack: the reconciler is built with
        // new rather than being a bean, so when DevTools closed the context on a class change
        // the old thread kept polling a connection pool that had shut down — "Failed to obtain
        // JDBC Connection", once an interval, forever, and another thread on the next change.
        var fast = every(Duration.ofMillis(20));
        stored("one", "two");
        inTheVault.remove("one");

        fast.start();
        for (var i = 0; i < 500 && captured.alreadyCaptured("one"); i++) {
            Thread.sleep(10);
        }
        assertThat(captured.alreadyCaptured("one")).as("it is running").isFalse();

        fast.stop();
        Thread.sleep(100);
        inTheVault.remove("two");
        Thread.sleep(200);

        isRemembered("two");
    }

    @Test
    @DisplayName("A store that cannot be read forgets nothing")
    void aStoreThatCannotBeReadForgetsNothing() {
        // "I cannot tell you what I have" must not be read as "I have nothing": that would clear
        // every record of capture and re-summarise the whole folder, at a real cost per meeting,
        // because a vault was briefly unreadable.
        stored("one");
        inTheVault.clear();
        reconciler.reconcileOnce();
        when(vault.deleted(any(), any())).thenThrow(new IllegalStateException("the vault is unreachable"));

        reconcileTwice();

        isRemembered("one");
    }

    @Test
    @DisplayName("A store missing more than a few notes forgets nothing, however many new ones arrive")
    void aStoreMissingManyNotesForgetsNothingHoweverManyArrive() {
        // A volume that did not mount leaves an empty folder that reads perfectly well. New
        // meetings are stored in it, and must not wear the protection down.
        stored("1", "2", "3", "4");
        inTheVault.clear();
        for (int i = 1; i <= 50; i++) {
            stored("New " + i);
            reconciler.reconcileOnce();
        }

        isRemembered("1", "2", "3", "4");
    }

    @Test
    @DisplayName("A few notes deleted together by a person are all captured again")
    void aFewNotesDeletedTogetherAreCapturedAgain() {
        stored("1", "2", "3");
        inTheVault.clear();

        reconcileTwice();

        assertThat(List.of("1", "2", "3")).noneMatch(captured::alreadyCaptured);
    }

    @Test
    @DisplayName("A note missing for a moment, while it is saved or synced, is not taken for deleted")
    void aNoteMissingForAMomentIsKept() {
        stored("1");
        for (int i = 0; i < 3; i++) {
            inTheVault.remove("1");
            reconciler.reconcileOnce();
            inTheVault.add("1");
            reconciler.reconcileOnce();
        }

        isRemembered("1");
    }
}
