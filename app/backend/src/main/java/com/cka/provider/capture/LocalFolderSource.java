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

    /** Each file as the last look found it. In memory: a restart only means one more look. */
    private Map<Path, Seen> lastLook = Map.of();

    /** So that a file nobody touches is not read again at every look. */
    private final Map<Path, Known> known = new HashMap<>();

    /** Said once each, not at every look. */
    private final Set<Path> refused = new TreeSet<>();

    private record Seen(long size, FileTime modified) {}

    private record Known(Seen as, String sourceId) {}

    LocalFolderSource(String folder) {
        this.folder = Path.of(folder).toAbsolutePath().normalize();
    }

    /**
     * Only the files directly in the folder. Hidden ones are skipped, because that is what a program calls a
     * file it is still working on.
     */
    @Override
    public synchronized List<Found> meetings() {
        var before = lastLook;
        var now = new HashMap<Path, Seen>();
        try (var files = Files.list(folder)) {
            for (var file : files.sorted().toList()) {
                var name = file.getFileName().toString();
                if (!name.startsWith(".") && isTranscript(name) && isAllowed(file)) {
                    seen(file).ifPresent(seen -> now.put(file, seen));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list the folder " + folder, e);
        }
        lastLook = now;
        known.keySet().retainAll(now.keySet());
        return now.keySet().stream()
                .sorted()
                .<Found>map(
                        file -> new Dropped(file, now.get(file), now.get(file).equals(before.get(file))))
                .toList();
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
     * @param settled whether it was the same at the look before this one. A file appears as soon as copying it
     *                starts, and nothing in it says where it ends
     */
    private final class Dropped implements Found {

        private final Path file;
        private final Seen seen;
        private final boolean settled;

        private Dropped(Path file, Seen seen, boolean settled) {
            this.file = file;
            this.seen = seen;
            this.settled = settled;
        }

        @Override
        public String sourceId() {
            var before = known.get(file);
            if (before != null && before.as().equals(seen)) {
                return before.sourceId();
            }
            var sourceId = idOf(bytes());
            known.put(file, new Known(seen, sourceId));
            return sourceId;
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
                    .contentType(MeetingName.contentType(title()))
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
                return !seen(file).equals(Optional.of(seen));
            } catch (IOException e) {
                throw new UncheckedIOException("Could not look at the file", e);
            }
        }

        /** Where the link led when it was checked, and nowhere else since. */
        private byte[] bytes() {
            try {
                var real = file.toRealPath();
                if (!real.startsWith(folder.toRealPath())) {
                    throw new IllegalStateException("It is a link that leads out of the folder");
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
            return ProviderHealth.up("watching the folder " + folder + ", which has " + transcripts + " transcript(s)");
        } catch (IOException e) {
            return ProviderHealth.down("cannot read the folder " + folder, e);
        }
    }
}
