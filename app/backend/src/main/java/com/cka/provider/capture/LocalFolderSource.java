package com.cka.provider.capture;

import com.cka.core.CapturedContent;
import com.cka.provider.ProviderHealth;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import lombok.extern.slf4j.Slf4j;

/**
 * A folder on this computer that a person drops transcripts into (T24). One file is one meeting, and the file's
 * name is the meeting's. It is no meeting vendor: it knows nothing about who made the file.
 *
 * <p><strong>A meeting is known by what its file says</strong>, as a hash. Everything else about a file
 * changes in an ordinary week: it is renamed, copied, downloaded twice, or replaced by next week's under the same
 * name. The price is that correcting a file makes it another meeting.
 */
@Slf4j
class LocalFolderSource implements MeetingSource {

    /** Hours of speech are under a megabyte, so anything this big is something else. It is read into memory. */
    private static final long MAX_BYTES = 10_000_000;

    private final Path folder;

    /** What a browser adds to the name of a second download, which is usually next week's. */
    private static final String DOWNLOADED_AGAIN = " \\(\\d+\\)$";

    /** How long a file must stay the same: the time between two looks. */
    private final Duration quiet;

    /** Each file since it was last seen to change. In memory: a restart only means one more look. */
    private final Map<Path, Known> known = new HashMap<>();

    /** Said once each, not at every look. */
    private final Set<Path> refused = new TreeSet<>();

    private record Seen(long size, FileTime modified) {}

    /** A file nobody touches keeps its ID, so it is not read again at every look. */
    private static final class Known {
        private final Seen seen;
        private final long since = System.nanoTime();
        private String sourceId;

        private Known(Seen seen) {
            this.seen = seen;
        }
    }

    LocalFolderSource(String folder, Duration quiet) {
        this.folder = Path.of(folder).toAbsolutePath().normalize();
        this.quiet = quiet;
    }

    /**
     * Only the files directly in the folder. Hidden ones are skipped, because that is what a program calls a
     * file it is still working on.
     */
    @Override
    public synchronized List<Found> meetings() {
        var found = new ArrayList<Found>();
        try (var files = Files.list(folder)) {
            var names = files.sorted().toList();
            for (var file : names) {
                var name = file.getFileName().toString();
                if (!name.startsWith(".") && isTranscript(name) && isAllowed(file)) {
                    seen(file).ifPresent(seen -> found.add(dropped(file, seen)));
                }
            }
            known.keySet().retainAll(names);
            refused.retainAll(names);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list the folder " + folder, e);
        }
        return found;
    }

    private Dropped dropped(Path file, Seen seen) {
        var before = known.get(file);
        if (before == null || !before.seen.equals(seen)) {
            known.put(file, new Known(seen));
            return new Dropped(file, known.get(file), false);
        }
        // Not only seen twice: the demo's reset looks too, whenever a person asks for it.
        return new Dropped(file, before, System.nanoTime() - before.since >= quiet.toNanos());
    }

    private static boolean isTranscript(String name) {
        var lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".vtt") || lower.endsWith(".txt");
    }

    /**
     * A link that leads out of the folder is refused, because what is read here is sent to the LLM provider. So
     * is anything but a file: reading a pipe would wait for ever.
     */
    private boolean isAllowed(Path file) {
        String why;
        try {
            var real = file.toRealPath();
            if (!real.startsWith(folder.toRealPath())) {
                why = "it is a link that leads out of the folder";
            } else if (!Files.isRegularFile(real)) {
                why = "it is not a file";
            } else if (Files.size(real) > MAX_BYTES) {
                why = "it is too big for a transcript";
            } else {
                refused.remove(file);
                return true;
            }
        } catch (NoSuchFileException e) {
            why = "it is a link that leads nowhere";
        } catch (IOException e) {
            why = e.getClass().getSimpleName();
        }
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && refused.add(file)) {
            log.warn("\"{}\" is not read: {}", file.getFileName(), why);
        }
        return false;
    }

    /** Empty if it has gone since it was listed. */
    private static Optional<Seen> seen(Path file) throws IOException {
        try {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class);
            return Optional.of(new Seen(attributes.size(), attributes.lastModifiedTime()));
        } catch (NoSuchFileException e) {
            return Optional.empty();
        }
    }

    /**
     * @param settled whether it has been the same for long enough. A file appears as soon as copying it
     *                starts, and nothing in it says where it ends
     */
    private final class Dropped implements Found {

        private final Path file;
        private final Known known;
        private final boolean settled;

        private Dropped(Path file, Known known, boolean settled) {
            this.file = file;
            this.known = known;
            this.settled = settled;
        }

        @Override
        public String sourceId() {
            if (known.sourceId == null) {
                known.sourceId = idOf(bytes());
            }
            return known.sourceId;
        }

        @Override
        public String title() {
            var name = file.getFileName().toString();
            return name.substring(0, name.lastIndexOf('.'));
        }

        @Override
        public Optional<CapturedContent> read() {
            if (!settled) {
                return Optional.empty();
            }
            var bytes = bytes();
            var transcript = transcript(bytes);
            if (transcript.isBlank() || hasChanged()) {
                return Optional.empty();
            }
            return Optional.of(CapturedContent.builder()
                    .sourceId(idOf(bytes))
                    .sourceUri(file.toUri().toString())
                    .title(title())
                    .contentType(MeetingName.contentType(title().replaceFirst(DOWNLOADED_AGAIN, "")))
                    .transcript(transcript)
                    .build());
        }

        private String transcript(byte[] bytes) {
            String text;
            try {
                text = StandardCharsets.UTF_8
                        .newDecoder()
                        .decode(ByteBuffer.wrap(bytes))
                        .toString();
            } catch (CharacterCodingException e) {
                // Without the cause, whose message says only how long the bad part is.
                throw new IllegalStateException("It is not UTF-8 text");
            }
            text = text.startsWith("\uFEFF") ? text.substring(1) : text;
            var isVtt = file.toString().toLowerCase(Locale.ROOT).endsWith(".vtt");
            return isVtt && !text.isBlank() ? WebVtt.transcript(text) : text.strip();
        }

        private boolean hasChanged() {
            try {
                return !seen(file).equals(Optional.of(known.seen));
            } catch (IOException e) {
                throw new UncheckedIOException("Could not look at the file", e);
            }
        }

        /** Checked again, because the file may have been swapped for a link or a pipe since it was listed. */
        private byte[] bytes() {
            try {
                var real = file.toRealPath();
                if (!real.startsWith(folder.toRealPath())) {
                    throw new IllegalStateException("It is a link that leads out of the folder");
                }
                if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalStateException("It is not a file");
                }
                try (var in = Files.newInputStream(real, LinkOption.NOFOLLOW_LINKS)) {
                    return in.readNBytes((int) MAX_BYTES);
                }
            } catch (IOException e) {
                // The exception of a refused file says only its name.
                throw new IllegalStateException(
                        "Could not read it: " + e.getClass().getSimpleName());
            }
        }
    }

    private static String idOf(byte[] bytes) {
        try {
            return "local-folder:"
                    + HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public ProviderHealth checkHealth() {
        try (var files = Files.list(folder)) {
            var transcripts = files.filter(
                            file -> isTranscript(file.getFileName().toString()))
                    .count();
            return ProviderHealth.up(
                    "watching the folder " + folder + ", which has " + transcripts + " .vtt or .txt file(s)");
        } catch (IOException e) {
            return ProviderHealth.down("cannot read the folder " + folder, e);
        }
    }
}
