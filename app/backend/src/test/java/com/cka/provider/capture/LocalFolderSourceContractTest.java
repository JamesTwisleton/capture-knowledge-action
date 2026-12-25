package com.cka.provider.capture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("A folder on this computer, as a place meetings are captured from")
class LocalFolderSourceContractTest extends CaptureContract {

    @TempDir
    private Path temp;

    private Path folder;

    @BeforeEach
    void anEmptyFolder() throws IOException {
        folder = Files.createDirectory(temp.resolve("transcripts"));
    }

    @Override
    MeetingSource source() {
        return new LocalFolderSource(folder.toString(), Duration.ZERO);
    }

    @Override
    String providerName() {
        return "local-folder";
    }

    /** The second with one title replaces the first, as next week's download of the same meeting does. */
    @Override
    void addMeeting(String title, String speech) {
        write(title + ".vtt", "WEBVTT\n\n00:01.000 --> 00:02.000\n" + speech + "\n");
    }

    /** As much of the file as has been copied so far. */
    @Override
    Runnable addUnfinished(String title, String speech) {
        write(title + ".vtt", "WEBVTT\n\n00:01.000 --> 00:02.000\n" + speech.substring(0, 5));
        return () -> addMeeting(title, speech);
    }

    @Override
    void addUnreadable(String title) {
        write(title + ".vtt", "not a transcript");
    }

    @Override
    void becomeUnreachable() {
        try {
            Files.move(folder, temp.resolve("unmounted"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void write(String name, String text) {
        try {
            Files.writeString(folder.resolve(name), text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
