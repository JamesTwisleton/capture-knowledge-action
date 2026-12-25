package com.cka.provider.capture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Against a real SQLite database, for the reason T10 gives: the migration and the primary key
 * are the whole of this, and they are what differ between one SQL database and another.
 *
 * <p>Each test uses its own title. One database file is shared by the class, as one Spring
 * context is, so a test reusing another's title would be asserting on a row another test wrote.
 */
@SpringBootTest(properties = "cka.provider.eventbus=none")
@DisplayName("Captured meetings are remembered across restarts in SQLite")
class SqlCapturedItemsTest {

    private static final Path DATABASE = temporaryDatabasePath();

    @Autowired
    private CapturedItems captured;

    @Autowired
    private JdbcOperations jdbc;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static Path temporaryDatabasePath() {
        try {
            return Files.createTempDirectory("cka-captured-test").resolve("cka.db");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    @DisplayName("A meeting that has not been captured is not reported as captured")
    void aMeetingNotCapturedIsNotReported() {
        assertThat(captured.alreadyCaptured("Never seen")).isFalse();
    }

    @Test
    @DisplayName("A remembered meeting is reported as captured")
    void aRememberedMeetingIsReported() {
        captured.remember("Sprint Refinement 2026-11-08");

        assertThat(captured.alreadyCaptured("Sprint Refinement 2026-11-08")).isTrue();
    }

    @Test
    @DisplayName("Only the first to remember a meeting is told it was the first")
    void onlyTheFirstToRememberIsToldSo() {
        // Two polls can both read a title as new before either writes it, and only one of them
        // may hand the meeting on.
        assertThat(captured.remember("Stand-up 2026-11-08")).isTrue();
        assertThat(captured.remember("Stand-up 2026-11-08")).isFalse();
    }

    @Test
    @DisplayName("Titles are matched exactly, so two meetings named alike stay separate")
    void titlesAreMatchedExactly() {
        captured.remember("Retro 2026-11-08");

        assertThat(captured.alreadyCaptured("Retro 2026-11-09")).isFalse();
        assertThat(captured.alreadyCaptured("retro 2026-11-08")).isFalse();
    }

    @Test
    @DisplayName("A meeting is not confirmed as stored until it is, and forgetting it clears that")
    void confirmingStoredIsRecordedAndForgotten() {
        captured.remember("Planning 2026-11-08");
        assertThat(captured.confirmedStored()).doesNotContain("Planning 2026-11-08");

        captured.confirmStored("Planning 2026-11-08");
        assertThat(captured.confirmedStored()).contains("Planning 2026-11-08");

        captured.forget("Planning 2026-11-08");
        captured.remember("Planning 2026-11-08");
        assertThat(captured.confirmedStored()).doesNotContain("Planning 2026-11-08");
    }

    @Test
    @DisplayName("A meeting whose note was never seen is listed, and stops being listed once it is")
    void unstoredMeetingsAreListedUntilTheirNoteIsSeen() {
        captured.remember("Demo 2026-11-08");

        assertThat(captured.unstored()).extracting(UnstoredCapture::title).contains("Demo 2026-11-08");

        captured.confirmStored("Demo 2026-11-08");
        assertThat(captured.unstored()).extracting(UnstoredCapture::title).doesNotContain("Demo 2026-11-08");
    }

    @Test
    @DisplayName("A skipped meeting is not captured, is on no list, and can be included after all (T25)")
    void skipped() {
        var mine = new SqlCapturedItems("team-skips", jdbc, Clock.systemUTC());
        mine.remember("Captured");
        mine.skip(Set.of("Captured", "Old"));

        assertThat(mine.alreadyCaptured("Old")).isTrue();
        assertThat(mine.remember("Old")).isFalse();
        assertThat(mine.retry("Old")).isFalse();
        assertThat(mine.allTitles()).containsExactly("Captured");
        assertThat(mine.unstored()).extracting(UnstoredCapture::title).containsExactly("Captured");

        mine.include(Set.of("Captured", "Old"));
        assertThat(mine.alreadyCaptured("Old")).isFalse();
        assertThat(mine.alreadyCaptured("Captured")).isTrue();
    }

    @Test
    @DisplayName("Two pipelines that captured a meeting with the same title each keep their own record of it")
    void twoPipelinesKeepTheirOwnRecords() {
        var title = "Weekly 2026-11-08";
        var others = new SqlCapturedItems("team-b", jdbc, Clock.systemUTC());

        assertThat(captured.remember(title)).isTrue();
        assertThat(others.alreadyCaptured(title)).isFalse();
        assertThat(others.allTitles()).isEmpty();
        assertThat(others.unstored()).isEmpty();

        assertThat(others.remember(title)).isTrue();
        captured.confirmStored(title);
        assertThat(others.confirmedStored()).isEmpty();
        others.confirmStored(title);

        captured.forget(title);
        assertThat(others.confirmedStored()).containsExactly(title);

        captured.remember(title);
        others.forget(title);
        assertThat(others.retry(title)).isFalse();
        assertThat(captured.alreadyCaptured(title)).isTrue();
    }

    @Test
    @DisplayName("Confirming a meeting that was never captured records nothing")
    void confirmingAnUncapturedMeetingRecordsNothing() {
        captured.confirmStored("Never captured 2026-11-08");

        assertThat(captured.confirmedStored()).doesNotContain("Never captured 2026-11-08");
        assertThat(captured.alreadyCaptured("Never captured 2026-11-08")).isFalse();
    }
}
