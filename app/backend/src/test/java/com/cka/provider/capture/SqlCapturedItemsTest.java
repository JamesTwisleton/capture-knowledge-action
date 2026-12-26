package com.cka.provider.capture;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.PageReference;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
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
 * <p>Each test uses its own IDs. One database file is shared by the class, as one Spring
 * context is, so a test reusing another's ID would be asserting on a row another test wrote.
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

    private static PageReference page(String store, String id) {
        return PageReference.builder().store(store).id(id).location("x").build();
    }

    @Test
    @DisplayName("A meeting that has not been captured is not reported as captured")
    void aMeetingNotCapturedIsNotReported() {
        assertThat(captured.alreadyCaptured("Never seen")).isFalse();
    }

    @Test
    @DisplayName("Only the first to remember a meeting is told it was the first")
    void onlyTheFirstToRememberIsToldSo() {
        // Two polls can both read a meeting as new before either writes it, and only one of them
        // may hand it on.
        assertThat(captured.remember("drive:1", "Stand-up")).isTrue();
        assertThat(captured.remember("drive:1", "Stand-up")).isFalse();
        assertThat(captured.alreadyCaptured("drive:1")).isTrue();
    }

    @Test
    @DisplayName("Two meetings with one title are two meetings, and IDs are matched exactly")
    void oneTitleTwoMeetings() {
        assertThat(captured.remember("drive:a", "Retro")).isTrue();
        assertThat(captured.remember("drive:b", "Retro")).isTrue();
        assertThat(captured.alreadyCaptured("drive:A")).isFalse();
        assertThat(captured.alreadyCaptured("Retro")).isFalse();

        captured.confirmStored("drive:a", page("vault", "page-a"));
        assertThat(captured.unstored()).extracting(UnstoredCapture::sourceId).contains("drive:b");
        assertThat(captured.retry("drive:a")).as("its note was written").isFalse();
        assertThat(captured.retry("drive:b")).isTrue();
        assertThat(captured.alreadyCaptured("drive:a")).isTrue();
    }

    @Test
    @DisplayName("A meeting is listed as unstored until its note is written, and then as stored where that was")
    void whereANoteIs() {
        captured.remember("drive:2", "Planning");
        assertThat(captured.unstored()).extracting(UnstoredCapture::sourceId).contains("drive:2");

        captured.confirmStored("drive:2", page("vault A", "first"));
        captured.confirmStored("drive:2", page("vault A", "second"));

        assertThat(captured.unstored()).extracting(UnstoredCapture::sourceId).doesNotContain("drive:2");
        assertThat(captured.stored())
                .contains(new CapturedItems.StoredCapture("drive:2", "Planning", "vault A", "second"));

        captured.forget("drive:2");
        captured.remember("drive:2", "Planning");
        assertThat(captured.stored())
                .extracting(CapturedItems.StoredCapture::sourceId)
                .doesNotContain("drive:2");
    }

    @Test
    @DisplayName("A skipped meeting is not captured, is on no list, and can be included after all (T25)")
    void skipped() {
        var mine = new SqlCapturedItems("team-skips", jdbc, Clock.systemUTC());
        mine.remember("captured", "Retro");
        mine.skip(Map.of("captured", "Retro", "old", "Planning"));

        assertThat(mine.isSkipped("old")).isTrue();
        assertThat(mine.isSkipped("captured")).isFalse();
        assertThat(mine.alreadyCaptured("old")).isTrue();
        assertThat(mine.remember("old", "Planning")).isFalse();
        assertThat(mine.retry("old")).isFalse();
        assertThat(mine.unstored()).extracting(UnstoredCapture::sourceId).containsExactly("captured");

        var others = new SqlCapturedItems("team-skips-too", jdbc, Clock.systemUTC());
        others.skip(Map.of("old", "Planning"));
        mine.skip(Map.of("late", "Demo"));
        mine.confirmStored("late", page("vault", "late")); // Handed on, retried and skipped before its note was there.

        mine.include(Set.of("captured", "old", "late"));
        assertThat(mine.alreadyCaptured("old")).isFalse();
        assertThat(mine.alreadyCaptured("captured")).isTrue();
        assertThat(mine.alreadyCaptured("late")).as("it has a note").isTrue();
        assertThat(others.isSkipped("old")).isTrue();
    }

    @Test
    @DisplayName("Two pipelines that captured the same meeting each keep their own record of it")
    void twoPipelinesKeepTheirOwnRecords() {
        var id = "drive:3";
        var others = new SqlCapturedItems("team-b", jdbc, Clock.systemUTC());

        assertThat(captured.remember(id, "Weekly")).isTrue();
        assertThat(others.alreadyCaptured(id)).isFalse();
        assertThat(others.unstored()).isEmpty();

        assertThat(others.remember(id, "Weekly")).isTrue();
        captured.confirmStored(id, page("shared", "ours"));
        assertThat(others.stored()).isEmpty();
        others.confirmStored(id, page("shared", "theirs"));

        captured.forget(id);
        assertThat(others.stored())
                .extracting(CapturedItems.StoredCapture::pageId)
                .containsExactly("theirs");

        captured.remember(id, "Weekly");
        others.forget(id);
        assertThat(others.retry(id)).isFalse();
        assertThat(captured.alreadyCaptured(id)).isTrue();
    }

    @Test
    @DisplayName("Confirming a meeting that was never captured records nothing")
    void confirmingAnUncapturedMeetingRecordsNothing() {
        captured.confirmStored("drive:never", page("nowhere", "p"));

        assertThat(captured.stored())
                .extracting(CapturedItems.StoredCapture::sourceId)
                .doesNotContain("drive:never");
        assertThat(captured.alreadyCaptured("drive:never")).isFalse();
    }
}
