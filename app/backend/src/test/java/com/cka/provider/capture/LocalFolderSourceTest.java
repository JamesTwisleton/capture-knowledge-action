package com.cka.provider.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.cka.core.CapturedContent;
import com.cka.testsupport.EmptyDatabase;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** What {@link CaptureContract} cannot ask of every source: what happens to files in a folder. */
@DisplayName("A transcript dropped into a folder is one meeting, whatever is done to the file")
@ExtendWith(OutputCaptureExtension.class)
class LocalFolderSourceTest {

    private final List<CapturedContent> captured = new ArrayList<>();

    @TempDir
    private Path temp;

    private Path folder;
    private FolderWatcher watcher;

    @BeforeEach
    void watchAnEmptyFolder() throws Exception {
        folder = Files.createDirectory(temp.resolve("transcripts"));
        watcher = new FolderWatcher(
                new LocalFolderSource(folder.toString(), Duration.ZERO),
                new SqlCapturedItems("default", EmptyDatabase.in(temp), Clock.systemUTC()),
                Duration.ofHours(1));
    }

    private void look() {
        watcher.pollOnce(captured::add);
    }

    private void lookTwice() {
        look();
        look();
    }

    private Path drop(String name, String text) throws Exception {
        return Files.writeString(folder.resolve(name), text);
    }

    @Test
    @DisplayName("A text file is captured as it is, under its own name, with a link to the file")
    void aTextFile() throws Exception {
        var file = drop("Sprint Refinement.txt", "\uFEFFPriya: 142 is merged.\r\nSam: Größe 会議\n");

        lookTwice();

        assertThat(captured).singleElement().satisfies(content -> {
            assertThat(content.title()).isEqualTo("Sprint Refinement");
            assertThat(content.contentType()).isEqualTo("Sprint Refinement");
            assertThat(content.transcript()).isEqualTo("Priya: 142 is merged.\r\nSam: Größe 会議");
            assertThat(content.platformSummary()).isNull();
            assertThat(content.sourceUri()).isEqualTo(file.toUri().toString());
        });
    }

    @ParameterizedTest
    @CsvSource({
        "Retro.VTT, 'WEBVTT\n\n00:01.000 --> 00:02.000\nHello', Hello",
        "Retro v1.2.txt, Hello, Hello",
    })
    @DisplayName("The ending may be in capitals, and only the last one is not part of the name")
    void endings(String name, String text, String transcript) throws Exception {
        drop(name, text);

        lookTwice();

        assertThat(captured)
                .extracting(CapturedContent::title, CapturedContent::transcript)
                .containsExactly(tuple(name.substring(0, name.length() - 4), transcript));
    }

    @Test
    @DisplayName("A file still being copied waits until two looks find it the same")
    void halfWritten() throws Exception {
        var file = drop("Retro.txt", "Priya: 142 ");
        look();
        Files.writeString(file, "is merged.", StandardOpenOption.APPEND);
        look();
        assertThat(captured).isEmpty();

        look();

        assertThat(captured).extracting(CapturedContent::transcript).containsExactly("Priya: 142 is merged.");
    }

    @Test
    @DisplayName("A file that grows, or becomes a link that leads out, after it was listed is not read")
    void changedSinceItWasListed() throws Exception {
        var file = drop("Retro.txt", "Priya: 142 ");
        var source = new LocalFolderSource(folder.toString(), Duration.ZERO);
        source.meetings();
        var found = source.meetings().getFirst();
        assertThat(found.read()).isPresent();

        Files.writeString(file, "is merged.", StandardOpenOption.APPEND);
        assertThat(found.read()).isEmpty();

        Files.delete(file);
        Files.createSymbolicLink(file, Files.writeString(temp.resolve("private.txt"), "Priya: my salary."));
        assertThatThrownBy(found::read).hasMessage("It is a link that leads out of the folder");
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @DisplayName("A file swapped for a pipe after it was listed is not waited for")
    void swappedForAPipe() throws Exception {
        var file = drop("Retro.txt", "Priya: 142 is merged.");
        var found = new LocalFolderSource(folder.toString(), Duration.ZERO)
                .meetings()
                .getFirst();
        Files.delete(file);
        assertThat(new ProcessBuilder("mkfifo", file.toString()).start().waitFor())
                .isZero();

        assertThatThrownBy(found::sourceId).hasMessage("It is not a file");
    }

    @Test
    @DisplayName("Looking twice in quick succession is not waiting")
    void lookedAtTwiceAtOnce() throws Exception {
        drop("Retro.txt", "Priya: 142 ");
        var source = new LocalFolderSource(folder.toString(), Duration.ofMillis(200));
        source.meetings();
        assertThat(source.meetings())
                .singleElement()
                .satisfies(found -> assertThat(found.read()).isEmpty());

        Thread.sleep(250);

        assertThat(source.meetings())
                .singleElement()
                .satisfies(found -> assertThat(found.read()).isPresent());
    }

    @Test
    @DisplayName("A file that changes without growing has changed")
    void changedInPlace() throws Exception {
        var file = drop("Retro.txt", "Priya: 142.");
        look();
        Files.writeString(file, "Priya: 143.");
        Files.setLastModifiedTime(file, FileTime.fromMillis(1));
        look();
        assertThat(captured).isEmpty();
    }

    @Test
    @DisplayName("A renamed file, a copy and one touched again are the same meeting")
    void renamedOrTwice() throws Exception {
        var file = drop("Retro.txt", "Priya: 142 is merged.");
        drop("Retro (1).txt", "Priya: 142 is merged.");
        lookTwice();
        assertThat(captured)
                .singleElement()
                .satisfies(content -> assertThat(content.contentType()).isEqualTo("Retro"));

        Files.move(file, folder.resolve("Retrospective.txt"));
        Files.setLastModifiedTime(folder.resolve("Retro (1).txt"), FileTime.fromMillis(1));
        lookTwice();

        assertThat(captured).hasSize(1);
    }

    @Test
    @DisplayName("Next week's file under the same name is another meeting")
    void replaced() throws Exception {
        drop("Stand-up.txt", "Priya: Monday.");
        lookTwice();
        drop("Stand-up.txt", "Priya: Tuesday!");
        lookTwice();

        assertThat(captured)
                .extracting(CapturedContent::transcript)
                .containsExactly("Priya: Monday.", "Priya: Tuesday!");
        assertThat(captured).extracting(CapturedContent::sourceId).doesNotHaveDuplicates();
    }

    @Test
    // A thread of its own, because opening a pipe cannot be interrupted.
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @DisplayName("Anything but a transcript in the folder itself is left alone, and said once if it looks like one")
    void notATranscript(CapturedOutput log) throws Exception {
        var outside = Files.writeString(temp.resolve("private.txt"), "A password.");
        Files.createSymbolicLink(folder.resolve("Out.txt"), outside);
        Files.createSymbolicLink(folder.resolve("Up.txt"), Path.of("../private.txt"));
        Files.createSymbolicLink(folder.resolve("Nowhere.txt"), temp.resolve("nothing"));
        Files.createSymbolicLink(folder.resolve("Loop.txt"), folder.resolve("Loop.txt"));
        Files.createDirectory(folder.resolve("Folder.txt"));
        new ProcessBuilder("mkfifo", folder.resolve("Pipe.txt").toString())
                .start()
                .waitFor();
        Files.write(folder.resolve("Big.txt"), new byte[10_000_001]);
        drop(".Hidden.txt", "Still downloading.");
        drop("Recording.mp4", "A video.");
        drop("Empty.txt", " \n");
        Files.createSymbolicLink(folder.resolve("Linked.txt"), drop("Fine.txt", "Priya: 142 is merged."));

        lookTwice();
        lookTwice();

        assertThat(captured).extracting(CapturedContent::transcript).containsExactly("Priya: 142 is merged.");
        for (var name : List.of("Out.txt", "Up.txt", "Nowhere.txt", "Loop.txt", "Folder.txt", "Pipe.txt", "Big.txt")) {
            assertThat(log.getOut()).containsOnlyOnce("\"" + name + "\" is not read");
        }
        assertThat(log).doesNotContain("Hidden", "Recording.mp4", "password");
    }

    @Test
    @DisplayName("The folder may itself be a link")
    void theFolderIsALink() throws Exception {
        drop("Retro.txt", "Priya: 142 is merged.");
        var link = Files.createSymbolicLink(temp.resolve("link"), folder);
        var linked = new LocalFolderSource(link.toString(), Duration.ZERO);
        linked.meetings();

        assertThat(linked.meetings())
                .singleElement()
                .satisfies(found -> assertThat(found.read()).isPresent());
    }

    @Test
    @DisplayName("A file in another encoding is not captured as nonsense, and the log says why")
    void notUtf8(CapturedOutput log) throws Exception {
        Files.write(folder.resolve("Windows.txt"), "Größe".getBytes(StandardCharsets.UTF_16LE));
        Files.write(folder.resolve("Latin.txt"), "Größe".getBytes(StandardCharsets.ISO_8859_1));

        lookTwice();

        assertThat(captured).isEmpty();
        assertThat(log).contains("\"Latin\"", "\"Windows\"", "It is not UTF-8 text");
    }

    @Test
    @DisplayName("The status page says which folder is watched")
    void health() throws Exception {
        drop("Retro.txt", "Hello");

        assertThat(watcher.checkHealth().detail()).contains(folder.toString(), "1 .vtt or .txt file");
    }
}
