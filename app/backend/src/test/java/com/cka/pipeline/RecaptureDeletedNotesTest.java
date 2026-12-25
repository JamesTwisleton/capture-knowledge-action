package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.UnstoredCapture;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.knowledge.KnowledgeProvider.StoredTitles;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Deleting a note from the knowledge store asks for the meeting again")
class RecaptureDeletedNotesTest {

    private final Set<String> remembered = new HashSet<>();
    private final Set<String> confirmed = new HashSet<>();
    private final Set<String> inTheStore = new HashSet<>();
    private boolean everyNoteWasReadable = true;

    private final CapturedItems captured = new CapturedItems() {
        @Override
        public void skip(Set<String> titles) {}

        @Override
        public void include(Set<String> titles) {}

        @Override
        public boolean alreadyCaptured(String title) {
            return remembered.contains(title);
        }

        @Override
        public boolean remember(String title) {
            return remembered.add(title);
        }

        @Override
        public Set<String> allTitles() {
            return Set.copyOf(remembered);
        }

        @Override
        public void forget(String title) {
            remembered.remove(title);
            confirmed.remove(title);
        }

        @Override
        public void confirmStored(String title) {
            if (remembered.contains(title)) {
                confirmed.add(title);
            }
        }

        @Override
        public Set<String> confirmedStored() {
            return Set.copyOf(confirmed);
        }

        // A person's, from the API; nothing under test calls them.
        @Override
        public List<UnstoredCapture> unstored() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean retry(String title) {
            throw new UnsupportedOperationException();
        }
    };

    private final KnowledgeProvider knowledge = mock(KnowledgeProvider.class);

    {
        when(knowledge.storedTitles("team-b"))
                .thenAnswer(_ -> new StoredTitles(Set.copyOf(inTheStore), everyNoteWasReadable));
    }

    private final RecaptureDeletedNotes reconciler =
            new RecaptureDeletedNotes("team-b", captured, () -> knowledge, Duration.ofMinutes(1), true);

    @Test
    @DisplayName("A meeting whose note has been deleted is forgotten, so the next poll captures it")
    void aMeetingWhoseNoteWasDeletedIsForgotten() {
        remembered.addAll(Set.of("Sprint Refinement", "Retro"));
        inTheStore.addAll(Set.of("Sprint Refinement", "Retro"));
        reconciler.reconcileOnce();

        inTheStore.remove("Sprint Refinement");
        reconciler.reconcileOnce();
        reconciler.reconcileOnce();

        assertThat(remembered).containsExactly("Retro");
    }

    @Test
    @DisplayName("A meeting whose note has not been written yet is not mistaken for a deleted one")
    void aMeetingWhoseNoteIsNotWrittenYetIsKept() {
        // The failure this prevents filled a real vault: a meeting is remembered when it is
        // handed on and its note appears only after summarising, so a reconcile in between saw
        // no note, forgot the meeting, and the next poll captured it again — another summary,
        // another timestamped note, on every poll.
        remembered.add("Sprint Refinement");

        reconciler.reconcileOnce();
        reconciler.reconcileOnce();

        assertThat(remembered).containsExactly("Sprint Refinement");
    }

    @Test
    @DisplayName("Stopping it stops the checking, so no thread outlives its context")
    void stoppingItStopsTheChecking() throws InterruptedException {
        // The failure this prevents was visible in a running stack: the reconciler is built with
        // new rather than being a bean, so when DevTools closed the context on a class change
        // the old thread kept polling a connection pool that had shut down — "Failed to obtain
        // JDBC Connection", once an interval, forever, and another thread on the next change.
        var fast = new RecaptureDeletedNotes("team-b", captured, () -> knowledge, Duration.ofMillis(20), true);
        remembered.add("Sprint Refinement");
        confirmed.add("Sprint Refinement");

        fast.start();
        Thread.sleep(150);
        assertThat(remembered).as("it is running").isEmpty();

        fast.stop();
        remembered.add("Retro");
        confirmed.add("Retro");
        Thread.sleep(150);

        assertThat(remembered).as("nothing reconciled after stop").containsExactly("Retro");
    }

    @Test
    @DisplayName("A store that cannot be read forgets nothing")
    void aStoreThatCannotBeReadForgetsNothing() {
        // "I cannot tell you what I have" must not be read as "I have nothing": that would clear
        // every record of capture and re-summarise the whole folder, at a real cost per meeting,
        // because a vault was briefly unreadable.
        remembered.addAll(Set.of("Sprint Refinement", "Retro"));
        confirmed.addAll(Set.of("Sprint Refinement", "Retro"));
        when(knowledge.storedTitles("team-b")).thenThrow(new IllegalStateException("the vault is unreachable"));

        reconciler.reconcileOnce();
        reconciler.reconcileOnce();

        assertThat(remembered).containsExactlyInAnyOrder("Sprint Refinement", "Retro");
    }

    @Test
    @DisplayName("A store missing more than a few notes forgets nothing, however many new ones arrive")
    void aStoreMissingManyNotesForgetsNothingHoweverManyArrive() {
        // A volume that did not mount leaves an empty folder that reads perfectly well. New
        // meetings are stored in it, and must not wear the protection down.
        lost(4);
        for (int i = 1; i <= 50; i++) {
            remembered.add("New " + i);
            inTheStore.add("New " + i);
            reconciler.reconcileOnce();
        }

        assertThat(remembered).hasSize(54);
    }

    @Test
    @DisplayName("A few notes deleted together by a person are all captured again")
    void aFewNotesDeletedTogetherAreCapturedAgain() {
        lost(3);

        reconciler.reconcileOnce();
        reconciler.reconcileOnce();

        assertThat(remembered).isEmpty();
    }

    @Test
    @DisplayName("A note missing for a moment, while it is saved or synced, is not taken for deleted")
    void aNoteMissingForAMomentIsKept() {
        lost(1);
        for (int i = 0; i < 3; i++) {
            inTheStore.remove("Lost 1");
            reconciler.reconcileOnce();
            inTheStore.add("Lost 1");
            reconciler.reconcileOnce();
        }

        assertThat(remembered).containsExactly("Lost 1");
    }

    /** Meetings whose notes were seen and are not there now. */
    private void lost(int notes) {
        for (int i = 1; i <= notes; i++) {
            remembered.add("Lost " + i);
            confirmed.add("Lost " + i);
        }
    }

    @Test
    @DisplayName("While one note cannot be read, new notes are confirmed but none is taken for deleted")
    void whileOneNoteCannotBeReadNoneIsTakenForDeleted() {
        remembered.addAll(Set.of("Sprint Refinement", "Retro"));
        confirmed.add("Sprint Refinement");
        inTheStore.add("Retro");
        everyNoteWasReadable = false;

        reconciler.reconcileOnce();
        reconciler.reconcileOnce();

        assertThat(remembered).containsExactlyInAnyOrder("Sprint Refinement", "Retro");
        assertThat(confirmed).contains("Retro");
    }

    @Test
    @DisplayName("Switched off, a deleted note is left alone, and stored meetings are still confirmed")
    void switchedOffStoredMeetingsAreStillConfirmed() {
        // Unconfirmed, every meeting would sit on the unstored list, inviting a paid retry.
        remembered.addAll(Set.of("Sprint Refinement", "Retro"));
        confirmed.add("Sprint Refinement");
        inTheStore.add("Retro");

        var switchedOff = new RecaptureDeletedNotes("team-b", captured, () -> knowledge, Duration.ofMinutes(1), false);
        switchedOff.reconcileOnce();
        switchedOff.reconcileOnce();

        assertThat(remembered).containsExactlyInAnyOrder("Sprint Refinement", "Retro");
        assertThat(confirmed).contains("Retro");
    }

    @Test
    @DisplayName("With nothing captured the store is not read, so a vault not yet created is no failure")
    void withNothingCapturedTheStoreIsNotRead() {
        reconciler.reconcileOnce();

        verify(knowledge, never()).storedTitles("team-b");
    }
}
