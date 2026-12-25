package com.cka.provider.capture;

import com.cka.core.CapturedContent;
import com.cka.provider.ProviderHealth;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NestedExceptionUtils;

/**
 * Google Meet's recordings (T09). What it knows about Meet is one thing: Meet names a meeting's files
 * alike, with a suffix saying which is which. Grouping by that shared prefix is the whole of the mechanism.
 */
@Slf4j
class GoogleMeetSource implements MeetingSource {

    /**
     * The suffixes Meet appends, longest first so that stripping finds the most specific match.
     * Written with an ASCII hyphen and matched against a name whose dashes have been normalised
     * to one — see {@link MeetingName#normalised}. They are a vendor's naming convention rather than an
     * API, so re-check them against a real recording; the transcript one is the only one that
     * decides whether a meeting is usable at all.
     */
    private static final List<String> TRANSCRIPT_SUFFIXES = List.of(" - Transcript");

    private static final List<String> NOTES_SUFFIXES = List.of(" - Notes by Gemini", " - Notes");

    private static final List<String> RECORDING_SUFFIXES = List.of(" - Recording.mp4", " - Recording");

    private final RecordingFolder folder;

    /**
     * How long a transcript waits for Gemini's notes, which can arrive after it. Without a wait
     * the meeting is handed on with no platform summary, and is never looked at again; without
     * an end to it, an account with Gemini switched off would capture nothing.
     */
    private final Duration notesWait;

    /**
     * When each meeting still waiting for its notes was first seen. In memory: a restart only
     * starts the wait again.
     */
    private final Map<String, Instant> waitingSince = new HashMap<>();

    GoogleMeetSource(RecordingFolder folder, Duration notesWait) {
        this.folder = folder;
        this.notesWait = notesWait;
    }

    @Override
    public ProviderHealth checkHealth() {
        return folder.checkHealth();
    }

    /** Insertion-ordered, so meetings are handed on in the order the folder lists them. */
    @Override
    public List<Found> meetings() {
        Map<String, Meeting> meetings = new LinkedHashMap<>();
        for (var file : folder.list()) {
            classify(meetings, file, TRANSCRIPT_SUFFIXES, Meeting::withTranscript);
            classify(meetings, file, NOTES_SUFFIXES, Meeting::withNotes);
            classify(meetings, file, RECORDING_SUFFIXES, Meeting::withRecording);
        }
        return meetings.values().stream().map(this::found).toList();
    }

    private Found found(Meeting meeting) {
        return new Found() {
            @Override
            public String sourceId() {
                return "google-drive:" + meeting.key();
            }

            @Override
            public String sourceIdBefore() {
                return meeting.title();
            }

            @Override
            public String title() {
                return meeting.title();
            }

            @Override
            public Optional<CapturedContent> read() {
                var speech = speechOf(meeting);
                if (speech == null || speech.summary() == null && stillWaiting(meeting.key())) {
                    return Optional.empty();
                }
                return Optional.of(CapturedContent.builder()
                        .sourceId(sourceId())
                        .sourceUri(meeting.anyFile().uri())
                        .title(meeting.title())
                        .contentType(MeetingName.contentType(meeting.title()))
                        .transcript(speech.transcript())
                        .platformSummary(speech.summary())
                        .build());
            }

            /** So that it waits anew if somebody asks for it again. */
            @Override
            public void handedOn() {
                waitingSince.remove(meeting.key());
            }
        };
    }

    /**
     * What tells one meeting from another. A title with a date and time is enough, and it stays true when somebody
     * tidies the files into other folders. Without them two meetings can share a title, and what
     * keeps those apart is that Meet gives each its own folder.
     */
    private String keyOf(String title, FolderFile file) {
        return MeetingName.hasTime(title) ? title : file.folderId() + "/" + title;
    }

    private boolean stillWaiting(String key) {
        var since = waitingSince.computeIfAbsent(key, _ -> Instant.now());
        return Instant.now().isBefore(since.plus(notesWait));
    }

    private static String reasonFor(Exception e) {
        return NestedExceptionUtils.getMostSpecificCause(e).getMessage();
    }

    /**
     * What was said, and the platform's own summary of it, from whichever of Meet's two shapes
     * this folder happens to use.
     *
     * <p>The first is a {@code – Transcript} file beside the notes. The second is the one a real
     * folder turned out to hold: <em>no</em> transcript file at all, because Gemini writes one
     * document with a "Meeting records" tab and a "Transcript" tab, which Drive's text export
     * flattens into a single stream — so the notes document is the transcript as well. A watcher
     * that only knew the first shape would wait for a file that is never coming.
     *
     * <p>Null when neither yields speech, which the caller treats as "not ready yet" rather than
     * as an error: a transcript file is created before it is written, and a notes document gains
     * its transcript tab after the meeting ends.
     */
    private Speech speechOf(Meeting meeting) {
        if (meeting.transcript() != null) {
            var transcript = transcriptFrom(meeting);
            if (!transcript.isBlank()) {
                // The notes parsed even here, because Gemini's document carries the transcript as
                // a second tab — read whole, the platform's summary would be the transcript again.
                return new Speech(transcript, summaryFrom(meeting));
            }
        }
        if (meeting.notes() != null) {
            var notes = GeminiNotes.parse(folder.read(meeting.notes()));
            if (notes.hasTranscript()) {
                return new Speech(notes.transcript(), notes.summary());
            }
        }
        return null;
    }

    /** Empty when it cannot be read and there are notes, which may hold the transcript as well. */
    private String transcriptFrom(Meeting meeting) {
        try {
            return GeminiNotes.cleaned(folder.read(meeting.transcript()));
        } catch (RuntimeException e) {
            // Waited for first: one passing error would otherwise settle for the notes for good.
            if (meeting.notes() == null || stillWaiting(meeting.key())) {
                throw e;
            }
            log.warn("Could not read the transcript of \"{}\": {}", meeting.title(), reasonFor(e));
            return "";
        }
    }

    /**
     * The platform's summary, or null when there is none <em>or it cannot be read</em>. Both wait
     * the same time and then go on without: notes this account may never open must not hold back
     * a transcript it can.
     */
    private String summaryFrom(Meeting meeting) {
        if (meeting.notes() == null) {
            return null;
        }
        try {
            return GeminiNotes.parse(folder.read(meeting.notes())).summary();
        } catch (RuntimeException e) {
            log.warn("Could not read the notes for \"{}\": {}", meeting.title(), reasonFor(e));
            return null;
        }
    }

    /**
     * A meeting's words, and whatever the platform made of them. A blank summary is none at all,
     * so the note does not gain an empty "platform's own summary" section for a notes document
     * that could not be read or held nothing above its transcript.
     */
    private record Speech(String transcript, String summary) {
        Speech {
            if (summary != null && summary.isBlank()) {
                summary = null;
            }
        }
    }

    private void classify(
            Map<String, Meeting> meetings,
            FolderFile file,
            List<String> suffixes,
            BiFunction<Meeting, FolderFile, Meeting> with) {
        var comparable = MeetingName.normalised(file.name());
        for (var suffix : suffixes) {
            if (comparable.endsWith(suffix)) {
                var title = file.name().substring(0, file.name().length() - suffix.length());
                var key = keyOf(title, file);
                var meeting = meetings.computeIfAbsent(key, _ -> new Meeting(key, title, null, null, null));
                meetings.put(key, with.apply(meeting, file));
                return;
            }
        }
    }

    /** One meeting's files, as far as the folder has them. The first of each kind listed is kept. */
    private record Meeting(String key, String title, FolderFile transcript, FolderFile notes, FolderFile recording) {

        Meeting withTranscript(FolderFile file) {
            return transcript != null ? this : new Meeting(key, title, file, notes, recording);
        }

        Meeting withNotes(FolderFile file) {
            return notes != null ? this : new Meeting(key, title, transcript, file, recording);
        }

        Meeting withRecording(FolderFile file) {
            return recording != null ? this : new Meeting(key, title, transcript, notes, file);
        }

        /**
         * What the note links back to: the recording if there is one, since that is what a
         * person wants to open, and otherwise whichever document the meeting does have.
         */
        FolderFile anyFile() {
            return recording != null ? recording : (transcript != null ? transcript : notes);
        }
    }
}
