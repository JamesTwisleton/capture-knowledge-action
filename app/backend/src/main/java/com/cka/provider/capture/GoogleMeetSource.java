package com.cka.provider.capture;

import com.cka.core.CapturedContent;
import com.cka.provider.ProviderHealth;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import java.util.stream.Stream;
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
     * to one — see {@link #normalised}. They are a vendor's naming convention rather than an
     * API, so re-check them against a real recording; the transcript one is the only one that
     * decides whether a meeting is usable at all.
     */
    private static final List<String> TRANSCRIPT_SUFFIXES = List.of(" - Transcript");

    private static final List<String> NOTES_SUFFIXES = List.of(" - Notes by Gemini", " - Notes");

    private static final List<String> RECORDING_SUFFIXES = List.of(" - Recording.mp4", " - Recording");

    /**
     * Where Meet's own timestamp begins, in the two forms a real folder has shown:
     * "Sprint Refinement started 2026/06/27 21:43 BST" and "Meeting Jun 27, 2026 at 21:43 BST".
     * A dash or an opening bracket before the date is allowed for too, though not yet seen.
     * Cutting at the date — rather than at " at ", which leaves the date behind — is what leaves
     * the name somebody actually gave the meeting.
     */
    private static final Pattern MEET_TIMESTAMP = Pattern.compile("(^|\\s+)([-(]\\s*)?(started\\s+)?"
            + "(\\d{4}[/-]\\d{1,2}[/-]\\d{1,2}|[A-Z][a-z]{2}\\s+\\d{1,2},\\s*\\d{4})");

    /** A date and a time. A date alone may be part of the name, as in "Budget 2027-01-01 review", used every week. */
    private static final Pattern MEET_TIME = Pattern.compile(MEET_TIMESTAMP.pattern() + "(\\s+at)?\\s+\\d{1,2}:\\d{2}");

    /**
     * The word Meet uses when nobody named the meeting. Everything after it is a date, so what
     * is left is a placeholder rather than a type, and calling it one would give every unnamed
     * meeting a type of "Meeting".
     */
    private static final List<String> UNNAMED = List.of("Meeting", "Meet");

    /** What Drive prepends to a duplicated file, and prepends again to a duplicate of that. */
    private static final String COPY_PREFIX = "Copy of ";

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
            public Instant newestPart() {
                return Stream.of(meeting.transcript(), meeting.notes(), meeting.recording())
                        .filter(Objects::nonNull)
                        .map(FolderFile::createdAt)
                        .filter(Objects::nonNull)
                        .max(Comparator.naturalOrder())
                        .orElse(null);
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
                        .contentType(contentTypeOf(meeting.title()))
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
        return MEET_TIME.matcher(normalised(title)).find() ? title : file.folderId() + "/" + title;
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

    /**
     * The content type is the meeting's own name, and nothing here maps it to anything. PRD 7.6
     * keys prompts by content type and lets a team add one by adding a row, and
     * {@code PromptStore.current} already falls back to the General prompt for a type it has
     * never seen — so a table of known meeting names here would be a second place to add a
     * meeting type, and the one that silently wins.
     *
     * <p>The name is the title with Meet's timestamp removed: "Sprint Refinement started
     * 2026/11/08 14:32 GMT" is one meeting, but the type it shares with every other refinement is
     * "Sprint Refinement". Brackets are left alone — "Planning (Q4)" is a name, not a timestamp.
     *
     * <p>A title with no name left in it is {@link CapturedContent#UNKNOWN_CONTENT_TYPE} rather
     * than empty, since {@code contentType} is {@code @NonNull} and an empty one gives a prompt
     * nothing to key on.
     */
    private String contentTypeOf(String title) {
        // Drive's own prefix when somebody duplicates a file, not part of what the meeting was
        // called — and without removing it the placeholder check below sees "Copy of Meeting"
        // rather than "Meeting", so a nameless meeting quietly acquires a content type.
        var name = title.trim();
        while (name.startsWith(COPY_PREFIX)) {
            name = name.substring(COPY_PREFIX.length()).trim();
        }
        var timestamp = MEET_TIMESTAMP.matcher(normalised(name));
        if (timestamp.find()) {
            name = name.substring(0, timestamp.start()).trim();
        }
        return name.isEmpty() || UNNAMED.contains(name) ? CapturedContent.UNKNOWN_CONTENT_TYPE : name;
    }

    /**
     * Dashes, flattened to one kind. Meet separates a meeting's name from the file's role with an
     * <em>en</em> dash — "Meeting started 2026/06/27 21:43 BST – Notes by Gemini", U+2013 — and
     * matching an ASCII hyphen against that finds nothing at all, silently, because a file that
     * matches no suffix is simply not part of any meeting. Normalising rather than writing the
     * en dash into the constants keeps them readable and accepts either, which matters because
     * the character is a vendor's choice and nothing promises it will not change again.
     *
     * <p>One character for one, so an index into the normalised name is an index into the
     * original, and the title keeps the dash the folder actually used.
     */
    private String normalised(String name) {
        return name.replace('\u2013', '-').replace('\u2014', '-');
    }

    private void classify(
            Map<String, Meeting> meetings,
            FolderFile file,
            List<String> suffixes,
            BiFunction<Meeting, FolderFile, Meeting> with) {
        var comparable = normalised(file.name());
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
