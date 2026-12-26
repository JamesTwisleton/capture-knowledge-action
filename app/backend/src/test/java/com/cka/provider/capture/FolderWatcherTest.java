package com.cka.provider.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import com.cka.core.CapturedContent;
import com.cka.core.PageReference;
import com.cka.provider.ProviderHealth;
import com.cka.provider.eventbus.EventBus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * T09's first pass: the watcher's own logic, over a stand-in folder. What it decides — which
 * files belong to one meeting, which meetings are ready to hand on, which it has already handed
 * on, and what the content type is — is all testable without a Google account, and is where the
 * bugs live. Reaching Drive is the second pass.
 *
 * <p>A hand-written {@link RecordingFolder} rather than a mock: the folder has behaviour worth
 * getting right (files appear between polls, and reading one returns its text), and stubbing
 * that would mean writing the implementation in Mockito.
 */
@DisplayName("The folder watcher turns Meet's files into captured content, once each")
class FolderWatcherTest {

    /** A folder whose contents a test can change between polls. */
    private static final class FakeFolder implements RecordingFolder {
        private final Map<String, String> files = new LinkedHashMap<>();
        private final Map<String, Instant> createdAt = new HashMap<>();
        private final List<FolderFile> alsoListed = new ArrayList<>();
        private boolean reachable = true;
        private String unreadable;
        private volatile int listCalls;
        private final CountDownLatch firstList = new CountDownLatch(1);

        synchronized void put(String name, String content) {
            files.put(name, content);
        }

        @Override
        public synchronized List<FolderFile> list() {
            listCalls++;
            if (!reachable) {
                throw new IllegalStateException("folder unreachable");
            }
            var listing = files.keySet().stream()
                    .map(name -> new FolderFile(
                            name,
                            "retro-folder",
                            name,
                            "https://drive.test/" + name,
                            "text/plain",
                            createdAt.get(name)))
                    .toList();
            firstList.countDown();
            return Stream.concat(listing.stream(), alsoListed.stream()).toList();
        }

        @Override
        public String read(FolderFile file) {
            if (file.name().equals(unreadable)) {
                throw new IllegalStateException("Could not read it", new java.io.IOException("backend error"));
            }
            return files.computeIfAbsent(file.id(), id -> {
                throw new IllegalStateException("no such file: " + id);
            });
        }

        @Override
        public ProviderHealth checkHealth() {
            return reachable ? ProviderHealth.up("fake folder") : ProviderHealth.down("fake folder");
        }
    }

    /** The simplest thing that honours the contract: remembered meetings, in a set. */
    private static class RememberedInMemory implements CapturedItems {
        private final java.util.Set<String> sourceIds = new java.util.HashSet<>();
        private final java.util.Set<String> skipped = new java.util.HashSet<>();
        private boolean unreachable;
        private boolean readOnly;

        @Override
        public boolean alreadyCaptured(String sourceId) {
            if (unreachable) {
                throw new IllegalStateException("database is locked");
            }
            return sourceIds.contains(sourceId);
        }

        @Override
        public void skip(Map<String, String> titles) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isSkipped(String sourceId) {
            return skipped.contains(sourceId);
        }

        @Override
        public void include(Set<String> sourceIds) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean remember(String sourceId, String title) {
            if (readOnly) {
                throw new IllegalStateException("database is locked");
            }
            return sourceIds.add(sourceId);
        }

        @Override
        public void forget(String sourceId) {
            sourceIds.remove(sourceId);
        }

        // Nothing under test calls the rest.
        @Override
        public void confirmStored(String sourceId, PageReference page) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<StoredCapture> stored() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<UnstoredCapture> unstored() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean retry(String sourceId) {
            throw new UnsupportedOperationException();
        }
    }

    private final FakeFolder folder = new FakeFolder();
    private final RememberedInMemory remembered = new RememberedInMemory();
    private final List<CapturedContent> captured = new ArrayList<>();
    private final FolderWatcher watcher = watcher(Duration.ZERO);

    private FolderWatcher watcher(Duration notesWait) {
        return new FolderWatcher(new GoogleMeetSource(folder, notesWait), remembered, Duration.ofMillis(20));
    }

    private void aMeetingCalled(String name) {
        folder.put(name + " - Recording.mp4", "");
        folder.put(name + " - Transcript", "Priya: #142 is merged, so it can be closed.");
        folder.put(name + " - Notes by Gemini", "The team agreed #142 is done.");
    }

    @Test
    @DisplayName("A meeting's recording, transcript and notes become one captured item")
    void aMeetingsFilesBecomeOneCapturedItem() {
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");

        watcher.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
        var content = captured.getFirst();
        assertThat(content.title()).isEqualTo("Sprint Refinement started 2026/11/08 14:32 GMT");
        assertThat(content.transcript()).isEqualTo("Priya: #142 is merged, so it can be closed.");
        assertThat(content.platformSummary()).isEqualTo("The team agreed #142 is done.");
    }

    @Test
    @DisplayName("A meeting is still in the folder after it is handed on, and other files are not meetings (T19)")
    void namesTheMeetingsInTheFolder() {
        aMeetingCalled("Planning");
        folder.put("Shopping list", "");
        watcher.pollOnce(captured::add);

        assertThat(watcher.titles()).containsExactly("Planning");
    }

    @Test
    @DisplayName("The content type is the meeting's own name, so an unknown one gets the fallback prompt")
    void theContentTypeIsTheMeetingName() {
        // PRD 7.6 keys prompts by content type and PromptStore already falls back to General for
        // a type it has never seen — so the watcher names the type and decides nothing. A
        // mapping here would be a second place to add a meeting type, which 7.6 says is a row.
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");

        watcher.pollOnce(captured::add);

        assertThat(captured.getFirst().contentType()).isEqualTo("Sprint Refinement");
    }

    @Test
    @DisplayName("A meeting name containing brackets keeps them in its content type")
    void aMeetingNameContainingBracketsKeepsThem() {
        // Meeting names carry brackets of their own: "Planning (Q4)", "1:1 (Priya)". Cutting at
        // a bracket — which an earlier version did, for a timestamp format Meet never writes —
        // turns "Planning (Q4)" into "Planning": a different content type, and so a different
        // prompt, decided by where someone happened to put a bracket in a calendar invite.
        aMeetingCalled("Planning (Q4) started 2026/11/08 14:32 GMT");

        watcher.pollOnce(captured::add);

        assertThat(captured.getFirst().contentType()).isEqualTo("Planning (Q4)");
    }

    @Test
    @DisplayName("Meet's en dash is recognised as the separator, not just a hyphen")
    void meetsEnDashIsRecognised() {
        // Taken from a real folder: Meet writes "… BST – Notes by Gemini" with U+2013, not the
        // ASCII hyphen. Matching only the hyphen finds nothing and says nothing — a file that
        // matches no suffix is simply not part of any meeting — so the whole watcher would have
        // sat polling a folder full of recordings and captured none of them.
        folder.put("Meeting started 2026/06/27 21:43 BST \u2013 Transcript", "Priya: #142 is done.");
        folder.put("Meeting started 2026/06/27 21:43 BST \u2013 Notes by Gemini", "The team agreed.");

        watcher.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
        assertThat(captured.getFirst().transcript()).isEqualTo("Priya: #142 is done.");
        assertThat(captured.getFirst().platformSummary()).isEqualTo("The team agreed.");
        // The title keeps the dash the folder actually used, rather than the one matching used.
        assertThat(captured.getFirst().title()).isEqualTo("Meeting started 2026/06/27 21:43 BST");
    }

    @Test
    @DisplayName("Meet's own timestamp forms are stripped, leaving the name somebody gave it")
    void meetsTimestampFormsAreStripped() {
        // Both taken from a real folder: Meet writes "<name> started <date> <tz>" and
        // "<name> <Mon D, YYYY> at <time> <tz>". Neither is the bracketed form the code first
        // assumed, so without this every meeting's type was the whole filename — unique per
        // meeting, and so never matching a stored prompt.
        folder.put("Sprint Refinement started 2026/06/27 21:43 BST \u2013 Transcript", "Priya: done.");
        folder.put("Retro Jun 27, 2026 at 21:43 BST \u2013 Transcript", "Tom: fine.");

        watcher.pollOnce(captured::add);

        assertThat(captured).extracting(CapturedContent::contentType).containsExactly("Sprint Refinement", "Retro");
    }

    @Test
    @DisplayName("A meeting nobody named is Unknown, not \"Meeting\"")
    void aMeetingNobodyNamedIsUnknown() {
        // "Meeting Jun 27, 2026 at 21:43 BST" is what Meet calls an unnamed meeting, so the
        // word left after stripping the date is Meet's placeholder rather than a type. Calling
        // it one would give every unnamed meeting the same meaningless type.
        folder.put("Meeting Jun 27, 2026 at 21:43 BST \u2013 Transcript", "Priya: hello.");

        watcher.pollOnce(captured::add);

        assertThat(captured.getFirst().contentType()).isEqualTo(CapturedContent.UNKNOWN_CONTENT_TYPE);
    }

    @Test
    @DisplayName("A notes document with a transcript tab is the transcript, with no transcript file")
    void aNotesDocumentWithATranscriptTabIsTheTranscript() {
        // The shape a real folder turned out to have: Gemini writes one document with a
        // "Meeting records" tab and a "Transcript" tab, and Drive's export flattens both. There
        // is no transcript file to wait for, and a watcher that waits for one waits forever.
        folder.put("Sprint Refinement started 2026/06/27 21:43 BST \u2013 Notes by Gemini", """
                Jun 27, 2026
                Meeting records Transcript
                Summary
                The team agreed #142 is a duplicate.
                Details
                Jun 27, 2026
                00:00:00
                Priya Raman: One four two is merged.
                """);

        watcher.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
        assertThat(captured.getFirst().transcript()).startsWith("00:00:00").contains("Priya Raman:");
        assertThat(captured.getFirst().platformSummary())
                .contains("The team agreed #142 is a duplicate.")
                .doesNotContain("Priya Raman:");
        assertThat(captured.getFirst().contentType()).isEqualTo("Sprint Refinement");
    }

    @Test
    @DisplayName("A notes document with no transcript tab yet is waited for, not handed on")
    void aNotesDocumentWithNoTranscriptTabIsWaitedFor() {
        folder.put("Stand-up started 2026/06/27 09:02 BST \u2013 Notes by Gemini", "Summary\nNothing blocking.");

        watcher.pollOnce(captured::add);

        assertThat(captured).isEmpty();
    }

    @Test
    @DisplayName("Drive's \"Copy of\" prefix is not part of the meeting's name")
    void drivesCopyOfPrefixIsNotPartOfTheName() {
        // Seen in a real folder: duplicating a file in Drive renames it "Copy of …", and
        // duplicating that gives "Copy of Copy of …". Left in, a nameless meeting reads as
        // "Copy of Meeting" and so misses the placeholder check entirely.
        folder.put("Copy of Meeting started 2026/06/27 21:43 BST \u2013 Transcript", "Priya: hello.");
        folder.put("Copy of Copy of Retro started 2026/06/27 22:00 BST \u2013 Transcript", "Tom: fine.");

        watcher.pollOnce(captured::add);

        assertThat(captured)
                .extracting(CapturedContent::contentType)
                .containsExactly(CapturedContent.UNKNOWN_CONTENT_TYPE, "Retro");
    }

    @Test
    @DisplayName("A meeting with no transcript is not handed on at all")
    void aMeetingWithNoTranscriptIsNotHandedOn() {
        // The transcript is the thing being summarised. Publishing a recording without one would
        // start an action decision chain the LLM provider cannot do anything with, and the
        // failure would surface two stages away from the folder that caused it.
        folder.put("Sprint Refinement started 2026/11/08 14:32 GMT - Recording.mp4", "");

        watcher.pollOnce(captured::add);

        assertThat(captured).isEmpty();
    }

    @Test
    @DisplayName("A meeting with no notes is still handed on, with no platform summary")
    void aMeetingWithNoNotesIsStillHandedOn() {
        // Notes are Gemini's and may be switched off for the account; the transcript is enough.
        // CapturedContent.platformSummary is nullable for exactly this case.
        folder.put("Stand-up started 2026/11/08 09:02 GMT - Transcript", "Tom: nothing blocking.");

        watcher.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
        assertThat(captured.getFirst().platformSummary()).isNull();
    }

    @Test
    @DisplayName("A meeting already handed on is not handed on again")
    void aMeetingAlreadyHandedOnIsNotHandedOnAgain() {
        // Every poll sees the whole folder, so without this the same recording starts a new
        // action decision chain on every interval and comments on every ticket again.
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");

        watcher.pollOnce(captured::add);
        watcher.pollOnce(captured::add);
        watcher.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
    }

    @Test
    @DisplayName("A meeting that appears after the first poll is handed on when it appears")
    void aMeetingThatAppearsLaterIsHandedOn() {
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");
        watcher.pollOnce(captured::add);

        aMeetingCalled("Retro started 2026/11/08 16:00 GMT");
        watcher.pollOnce(captured::add);

        assertThat(captured).extracting(CapturedContent::contentType).containsExactly("Sprint Refinement", "Retro");
    }

    @Test
    @DisplayName("A transcript that arrives after its recording is waited for, then handed on once")
    void aTranscriptArrivingLateIsWaitedForThenHandedOnOnce() {
        // Meet writes the recording first and the transcript minutes later, so the folder is
        // genuinely incomplete for a while. The incomplete meeting must not be remembered as
        // handed on, or the transcript would never be picked up.
        folder.put("Sprint Refinement started 2026/11/08 14:32 GMT - Recording.mp4", "");
        watcher.pollOnce(captured::add);
        assertThat(captured).isEmpty();

        folder.put("Sprint Refinement started 2026/11/08 14:32 GMT - Transcript", "Priya: #142 is done.");
        watcher.pollOnce(captured::add);
        watcher.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
        assertThat(captured.getFirst().transcript()).isEqualTo("Priya: #142 is done.");
    }

    @Test
    @DisplayName("A meeting that may have been handed on is not handed on again")
    void aMeetingThatMayHaveBeenHandedOnIsNotHandedOnAgain() {
        // Only the broker's answer was lost. Handed on again, it would be paid for on every poll.
        aMeetingCalled("Sprint Refinement");
        for (var poll = 0; poll < 2; poll++) {
            watcher.pollOnce(content -> {
                captured.add(content);
                throw new EventBus.UnconfirmedException("no answer");
            });
        }

        assertThat(captured).hasSize(1);
        assertThat(remembered.sourceIds).hasSize(1);
    }

    @Test
    @DisplayName("The source link points at the recording, not the transcript")
    void theSourceLinkPointsAtTheRecording() {
        // PRD: the note links back to the recording, which is what a person wants to open.
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");

        watcher.pollOnce(captured::add);

        assertThat(captured.getFirst().sourceUri())
                .as("a link a person can open, not a filename")
                .startsWith("https://")
                .contains("Recording");
    }

    @Test
    @DisplayName("A folder that cannot be listed leaves the watcher reporting, not throwing")
    void aFolderThatCannotBeListedDoesNotThrow() {
        // A poll runs on a timer with nothing to catch what it throws, and Drive being briefly
        // unreachable is ordinary. The next poll must still happen.
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");
        folder.reachable = false;

        watcher.pollOnce(captured::add);

        assertThat(captured).isEmpty();
        folder.reachable = true;
        watcher.pollOnce(captured::add);
        assertThat(captured).hasSize(1);
    }

    @Test
    @DisplayName("Polling status says when it last looked and what it has found")
    void pollingStatusSaysWhatItHasFound() {
        // T16's activity log shows that CKA is polling and has found something, which is the
        // difference between "working" and "idle" to someone watching the screen.
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");

        watcher.pollOnce(captured::add);

        assertThat(watcher.status().polls()).isEqualTo(1);
        assertThat(watcher.status().captured()).isEqualTo(1);
        assertThat(watcher.status().lastPolledAt()).isNotNull();
    }

    @Test
    @DisplayName("One meeting that cannot be handed on does not starve the others")
    void oneBadMeetingDoesNotStarveTheOthers() {
        // The consumer is the bus, and a publish can fail. If one failure aborts the poll, every
        // meeting after it in iteration order is skipped — and skipped again on the next poll,
        // and the next, because the failing one is still there and still first. A folder would
        // silently stop making progress with nothing but a log line to say so.
        aMeetingCalled("Doomed started 2026/11/08 10:00 GMT");
        aMeetingCalled("Fine started 2026/11/08 11:00 GMT");

        watcher.pollOnce(content -> {
            if (content.title().startsWith("Doomed")) {
                throw new IllegalStateException("the bus refused it");
            }
            captured.add(content);
        });

        assertThat(captured).extracting(CapturedContent::contentType).containsExactly("Fine");
    }

    @Test
    @DisplayName("A capture record that cannot be read leaves the watcher reporting, not throwing")
    void aCaptureRecordThatCannotBeReadDoesNotThrow() {
        // The record is a database query, and anything thrown out of a poll cancels the timer:
        // the watcher would stop for good on the first locked database, and say nothing.
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");
        remembered.unreachable = true;

        assertThatCode(() -> watcher.pollOnce(captured::add)).doesNotThrowAnyException();

        remembered.unreachable = false;
        watcher.pollOnce(captured::add);
        assertThat(captured).hasSize(1);
    }

    @Test
    @DisplayName("Beside a transcript file, the notes' own transcript tab is not the platform summary")
    void theNotesTranscriptTabIsNotThePlatformSummary() {
        folder.put("Retro - Transcript", "Priya: #142 is merged.");
        folder.put(
                "Retro - Notes by Gemini",
                "Summary\nThe team agreed #142 is done.\n\n00:00:00\nPriya: #142 is merged.");

        watcher.pollOnce(captured::add);

        assertThat(captured.getFirst().platformSummary()).isEqualTo("Summary\nThe team agreed #142 is done.");
    }

    @Test
    @DisplayName("A transcript file holding only Drive's byte-order mark is not yet speech")
    void aTranscriptOfOnlyAByteOrderMarkIsWaitedFor() {
        folder.put("Retro - Transcript", "\uFEFF");

        watcher.pollOnce(captured::add);

        assertThat(captured).isEmpty();
    }

    @Test
    @DisplayName("A capture record that cannot be written hands nothing on, however many polls pass")
    void aCaptureRecordThatCannotBeWrittenHandsNothingOn() {
        // Handed on first and recorded after, the meeting went out again on every poll for as
        // long as another program held the database, and each was a paid summary.
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");
        remembered.readOnly = true;

        watcher.pollOnce(captured::add);
        watcher.pollOnce(captured::add);
        assertThat(captured).isEmpty();

        remembered.readOnly = false;
        watcher.pollOnce(captured::add);
        watcher.pollOnce(captured::add);
        assertThat(captured).hasSize(1);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("A meeting the bus refused is logged, and tried again on the next poll")
    void aMeetingTheBusRefusedIsTriedAgain(CapturedOutput output) {
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");

        watcher.pollOnce(_ -> {
            throw new IllegalStateException("the broker is down");
        });
        assertThat(output).contains("the broker is down");
        watcher.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
    }

    @Test
    @DisplayName("A meeting another poll claimed in the meantime is not handed on twice")
    void aMeetingAnotherPollClaimedIsNotHandedOn() {
        // Across a DevTools restart two watchers overlap briefly. This one reads the title as
        // new, and the other records it before this one can.
        var claimedMeanwhile = new RememberedInMemory() {
            @Override
            public boolean alreadyCaptured(String sourceId) {
                return false;
            }
        };
        claimedMeanwhile.remember("google-drive:retro-folder/Retro", "Retro");
        folder.put("Retro - Transcript", "Priya: #142 is merged.");

        new FolderWatcher(new GoogleMeetSource(folder, Duration.ZERO), claimedMeanwhile, Duration.ofMillis(20))
                .pollOnce(captured::add);

        assertThat(captured).isEmpty();
    }

    @Test
    @DisplayName("Of two transcripts with one name, the first listed is read")
    void ofTwoTranscriptsWithOneNameTheFirstIsRead() {
        // The folder lists shortcuts last, and this one points at a deleted document.
        folder.put("Retro - Transcript", "Priya: #142 is merged.");
        folder.alsoListed.add(new FolderFile("deleted", "retro-folder", "Retro - Transcript", "", "text/plain", null));

        watcher.pollOnce(captured::add);

        assertThat(captured).extracting(CapturedContent::transcript).containsExactly("Priya: #142 is merged.");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            Retro started 2026/11/08 16:00 GMT | google-drive:Retro started 2026/11/08 16:00 GMT
            Retro Jun 27, 2026 at 21:43 BST    | google-drive:Retro Jun 27, 2026 at 21:43 BST
            Retro                              | google-drive:retro-folder/Retro
            Budget 2027-01-01 review           | google-drive:retro-folder/Budget 2027-01-01 review
            """)
    @DisplayName(
            "A meeting is known by its title if that has the date and time Meet adds, and otherwise by its folder as well")
    void whatAMeetingIsKnownBy(String title, String sourceId) {
        folder.put(title + " - Transcript", "Priya: #142 is merged.");

        watcher.pollOnce(captured::add);

        assertThat(captured).extracting(CapturedContent::sourceId).containsExactly(sourceId);
    }

    @Test
    @DisplayName("A dated meeting's files are one meeting though somebody filed them apart")
    void filesFiledApartAreOneMeeting() {
        folder.put("Retro started 2026/11/08 16:00 GMT - Transcript", "Priya: #142 is merged.");
        folder.alsoListed.add(new FolderFile(
                "recording", "elsewhere", "Retro started 2026/11/08 16:00 GMT - Recording.mp4", "the video", "", null));

        watcher.pollOnce(captured::add);

        assertThat(captured).extracting(CapturedContent::sourceUri).containsExactly("the video");
    }

    @Test
    @DisplayName("A meeting captured before T24, when only its title was kept, is not captured again")
    void whatWasCapturedBeforeStaysCaptured() {
        aMeetingCalled("Retro started 2026/11/08 16:00 GMT");
        aMeetingCalled("Retro");
        remembered.remember("Retro started 2026/11/08 16:00 GMT", "Retro started 2026/11/08 16:00 GMT");
        remembered.remember("Retro", "Retro");

        watcher.pollOnce(captured::add);

        assertThat(captured).isEmpty();
    }

    @Test
    @DisplayName("Notes that arrive after the transcript are waited for")
    void notesThatArriveAfterTheTranscriptAreWaitedFor() {
        var patient = watcher(Duration.ofHours(1));
        folder.put("Retro - Transcript", "Priya: #142 is merged.");
        patient.pollOnce(captured::add);
        assertThat(captured).isEmpty();

        folder.put("Retro - Notes by Gemini", "The team agreed #142 is done.");
        patient.pollOnce(captured::add);

        assertThat(captured)
                .extracting(CapturedContent::platformSummary)
                .containsExactly("The team agreed #142 is done.");
    }

    @Test
    @DisplayName("A meeting asked for again waits for its notes again")
    void askedForAgainItWaitsAgain() throws InterruptedException {
        var patient = watcher(Duration.ofMillis(300));
        folder.put("Retro - Transcript", "Priya: #142 is merged.");
        patient.pollOnce(captured::add);
        folder.put("Retro - Notes by Gemini", "The team agreed #142 is done.");
        patient.pollOnce(captured::add);
        assertThat(captured).hasSize(1);
        Thread.sleep(350);

        remembered.forget(captured.getFirst().sourceId());
        folder.unreadable = "Retro - Notes by Gemini";
        patient.pollOnce(captured::add);
        assertThat(captured).as("Drive failed once").hasSize(1);
        folder.unreadable = null;
        patient.pollOnce(captured::add);

        assertThat(captured)
                .extracting(CapturedContent::platformSummary)
                .containsExactly("The team agreed #142 is done.", "The team agreed #142 is done.");
    }

    @Test
    @DisplayName("A meeting that has waited long enough does not wait again because the bus was down")
    void aFailedHandOffStartsNoNewWait() throws InterruptedException {
        var patient = watcher(Duration.ofMillis(300));
        folder.put("Retro - Transcript", "Priya: #142 is merged.");
        patient.pollOnce(captured::add);
        Thread.sleep(350);

        patient.pollOnce(_ -> {
            throw new IllegalStateException("the broker is down");
        });
        patient.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
    }

    @Test
    @DisplayName("Notes that never arrive stop being waited for")
    void notesThatNeverArriveStopBeingWaitedFor() throws InterruptedException {
        var patient = watcher(Duration.ofMillis(300));
        folder.put("Retro - Transcript", "Priya: #142 is merged.");
        patient.pollOnce(captured::add);
        assertThat(captured).isEmpty();

        Thread.sleep(350);
        patient.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
    }

    @Test
    @DisplayName("Notes that fail to read once are not lost")
    void notesThatFailToReadOnceAreNotLost() {
        var patient = watcher(Duration.ofHours(1));
        aMeetingCalled("Retro");
        folder.unreadable = "Retro - Notes by Gemini";
        patient.pollOnce(captured::add);
        assertThat(captured).isEmpty();

        folder.unreadable = null;
        patient.pollOnce(captured::add);

        assertThat(captured)
                .extracting(CapturedContent::platformSummary)
                .containsExactly("The team agreed #142 is done.");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("Notes that can never be read do not hold back the transcript, and the log says why")
    void notesThatCanNeverBeReadDoNotHoldBackTheTranscript(CapturedOutput output) {
        // A shortcut to a document this account was never given access to.
        aMeetingCalled("Retro");
        folder.unreadable = "Retro - Notes by Gemini";

        watcher.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
        assertThat(captured.getFirst().platformSummary()).isNull();
        assertThat(output).contains("backend error");
    }

    @Test
    @DisplayName("One failed read does not settle for the copy inside the notes")
    void oneFailedReadDoesNotSettleForTheNotesCopy() {
        folder.put("Retro - Transcript", "Priya: the whole meeting.");
        folder.put("Retro - Notes by Gemini", "Agreed.\nNov 8, 2026\nRetro - Transcript\n00:00:00\nPriya: part of it.");
        var patient = watcher(Duration.ofHours(1));

        folder.unreadable = "Retro - Transcript";
        patient.pollOnce(captured::add);
        assertThat(captured).isEmpty();

        folder.unreadable = null;
        patient.pollOnce(captured::add);
        assertThat(captured)
                .singleElement()
                .satisfies(content -> assertThat(content.transcript()).contains("the whole meeting"));
    }

    @Test
    @DisplayName("When the transcript stays unreadable, the copy inside the notes is used")
    void whenTheTranscriptCannotBeReadTheNotesCopyIsUsed() {
        folder.put("Retro - Transcript", "");
        folder.put(
                "Retro - Notes by Gemini",
                "Agreed.\nNov 8, 2026\nRetro - Transcript\n00:00:00\nPriya: #142 is merged.");
        folder.unreadable = "Retro - Transcript";

        watcher.pollOnce(captured::add);

        assertThat(captured).hasSize(1);
        assertThat(captured.getFirst().transcript()).contains("#142 is merged");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("A failed read logs the reason underneath, not only the wrapper")
    void aFailedReadLogsTheReasonUnderneath(CapturedOutput output) {
        // An expired Google token shows up only in the cause.
        folder.put("Retro - Transcript", "Priya: done.");
        folder.unreadable = "Retro - Transcript";

        watcher.pollOnce(captured::add);

        assertThat(output).contains("backend error");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            Sprint Refinement - 2025/05/13 10:28 PDT   | Sprint Refinement
            Sprint Refinement (2025-05-13 10:28 GMT-7) | Sprint Refinement
            Sprint Refinement – 2025/05/13 10:28 PDT   | Sprint Refinement
            2025/05/13 10:28 PDT                       | Unknown
            Planning (Q4) - 2025/05/13 10:28 PDT       | Planning (Q4)
            Follow-up (1:1)                            | Follow-up (1:1)
            """)
    @DisplayName("Whatever separates the date from the name, only the name is left")
    void whateverSeparatesTheDateOnlyTheNameIsLeft(String title, String contentType) {
        folder.put(title + " - Transcript", "Priya: #142 is merged.");

        watcher.pollOnce(captured::add);

        assertThat(captured.getFirst().contentType()).isEqualTo(contentType);
    }

    @Test
    @DisplayName("Listening polls repeatedly, and stops when told to")
    void listeningPollsRepeatedlyAndStops() throws InterruptedException {
        // The interval is 20ms here, so this is the schedule itself under test rather than a
        // guess about timing: a meeting added *after* listening starts has to be picked up, which
        // only a repeating poll does, and a one-shot schedule would pass every other assertion
        // in this class.
        var arrived = new CountDownLatch(1);
        watcher.listen(content -> {
            captured.add(content);
            arrived.countDown();
        });

        // Only once a poll has already listed the folder, so the meeting can only be found by a
        // later one. Added any earlier, the first poll could pick it up and prove nothing.
        assertThat(folder.firstList.await(5, TimeUnit.SECONDS))
                .as("a first poll")
                .isTrue();
        aMeetingCalled("Sprint Refinement started 2026/11/08 14:32 GMT");

        assertThat(arrived.await(5, TimeUnit.SECONDS))
                .as("a meeting added after the first look at the folder")
                .isTrue();

        watcher.stop();
        var pollsWhenStopped = folder.listCalls;
        Thread.sleep(200);
        assertThat(folder.listCalls)
                .as("no further polls after stop, so a shutdown leaves no thread behind")
                .isEqualTo(pollsWhenStopped);
    }

    @Test
    @DisplayName("Stopped in the middle of a poll, it finishes one meeting and begins no other (T25)")
    void stoppedHalfway() throws InterruptedException {
        aMeetingCalled("Retro started 2026/11/08 14:32 GMT");
        aMeetingCalled("Planning started 2026/11/08 15:32 GMT");
        var handingOn = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        watcher.listen(content -> {
            handingOn.countDown();
            try {
                finish.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException("interrupted", e);
            }
            captured.add(content);
        });
        assertThat(handingOn.await(5, TimeUnit.SECONDS)).isTrue();
        var stopping = Thread.ofPlatform().start(watcher::stop);
        await().until(() -> stopping.getState() == Thread.State.TIMED_WAITING);
        finish.countDown();
        stopping.join();

        assertThat(captured).hasSize(1);
    }

    @Test
    @DisplayName("Of what is there already, a meeting that is still being written counts as a new one (T25)")
    void notCaptured() {
        folder.put("Whole - Transcript", "Priya: done.");
        folder.put("Whole - Notes by Gemini", "Notes");
        folder.put("Being written - Transcript", "");
        folder.put("No tab yet - Notes by Gemini", "Notes");
        folder.put("Just finished - Recording.mp4", "");
        folder.put("Unreadable - Transcript", "Priya: secret.");
        folder.put("Handed on - Transcript", "Priya: done.");
        folder.put("Handed on - Notes by Gemini", "Notes");
        folder.put("Skipped - Transcript", "Priya: done.");
        folder.put("Skipped - Notes by Gemini", "Notes");
        folder.unreadable = "Unreadable - Transcript";
        remembered.sourceIds.addAll(
                Set.of("google-drive:retro-folder/Handed on", "Skipped", "google-drive:retro-folder/Skipped"));
        remembered.skipped.add("google-drive:retro-folder/Skipped");
        remembered.sourceIds.add("google-drive:retro-folder/Skipped, now empty");
        remembered.skipped.add("google-drive:retro-folder/Skipped, now empty");
        folder.put("Skipped, now empty - Transcript", "");

        assertThat(watcher(Duration.ofMinutes(15)).notCaptured())
                .containsOnly(
                        Map.entry("google-drive:retro-folder/Whole", "Whole"),
                        Map.entry("google-drive:retro-folder/Skipped", "Skipped"),
                        Map.entry("google-drive:retro-folder/Skipped, now empty", "Skipped, now empty"));
    }

    @Test
    @DisplayName("One from before yesterday is not read to find that out, because a year of them takes minutes (T25)")
    void anOldOneIsNotRead() {
        folder.put("Old - Recording.mp4", "");
        folder.put("Old - Transcript", "");
        folder.put("Late - Recording.mp4", "");
        folder.put("Late - Transcript", "");
        var before = Instant.now().minus(Duration.ofHours(25));
        for (var name : List.of("Old - Recording.mp4", "Old - Transcript", "Late - Recording.mp4")) {
            folder.createdAt.put(name, before);
        }
        folder.createdAt.put("Late - Transcript", Instant.now());
        folder.put("Last night - Transcript", "");
        folder.createdAt.put("Last night - Transcript", Instant.now().minus(Duration.ofHours(23)));

        assertThat(watcher.notCaptured()).containsOnlyKeys("google-drive:retro-folder/Old");
    }

    @Test
    @DisplayName("It has what is in its folder, also under the name from before T24")
    void whatItHas() {
        folder.put("Retro - Recording.mp4", "");

        assertThat(watcher.has("google-drive:retro-folder/Retro")).isTrue();
        assertThat(watcher.has("Retro")).isTrue();
        assertThat(watcher.has("Planning")).isFalse();
    }

    @Test
    @DisplayName("Health is the folder's own answer")
    void healthIsTheFoldersOwnAnswer() {
        assertThat(watcher.checkHealth().up()).isTrue();

        folder.reachable = false;

        assertThat(watcher.checkHealth().up()).isFalse();
    }
}
