package com.cka.provider.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.cka.core.CapturedContent;
import com.cka.testsupport.EmptyDatabase;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * What every place meetings are captured from must do (T24). A subclass says only how to put meetings there,
 * and how that place goes wrong.
 */
@ExtendWith(OutputCaptureExtension.class)
abstract class CaptureContract {

    /** What a subclass has its vendor quote back in an error, if it has one that is given a key. */
    static final String TOKEN = "made-up-token-that-nobody-may-see";

    private final List<CapturedContent> handedOn = new ArrayList<>();
    private CapturedItems captured;

    @BeforeEach
    void nothingCapturedYet(@TempDir Path database) {
        captured = new SqlCapturedItems("default", EmptyDatabase.in(database), Clock.systemUTC());
    }

    /** One that remembers nothing itself, as after a restart. It reads the same place every time. */
    abstract MeetingSource source();

    /** The provider's name in {@code cka.provider.capture}, which starts every ID it gives. */
    abstract String providerName();

    /** Puts one complete meeting there. Called twice with one title, it is two meetings. */
    abstract void addMeeting(String title, String speech);

    /** Puts one there that is still being written, and returns what finishes it. */
    abstract Runnable addUnfinished(String title, String speech);

    /** Puts one there that cannot be read. */
    abstract void addUnreadable(String title);

    abstract void becomeUnreachable();

    /** Some places are only trusted once two looks agree, so what is expected is what two looks find. */
    private void lookTwice(MeetingSource source) {
        var watcher = new FolderWatcher(source, captured, Duration.ofHours(1));
        watcher.pollOnce(handedOn::add);
        watcher.pollOnce(handedOn::add);
    }

    @Test
    @DisplayName("Each meeting is handed on once, a restart included, and says where it is from")
    void onceEach() {
        addMeeting("Retro", "Priya: 142 is merged.");

        lookTwice(source());
        lookTwice(source());

        assertThat(handedOn).singleElement().satisfies(content -> {
            assertThat(content.title()).isEqualTo("Retro");
            assertThat(content.transcript()).contains("Priya: 142 is merged.");
            assertThat(content.sourceId()).startsWith(providerName() + ":");
            assertThat(content.sourceUri()).isNotBlank();
        });
        assertThat(source().meetings())
                .extracting(MeetingSource.Found::sourceId)
                .as("the listing gives the same ID, so what was captured is not read again")
                .containsExactly(handedOn.getFirst().sourceId());
    }

    @Test
    @DisplayName("Two meetings with one title are both handed on")
    void oneTitleTwoMeetings() {
        addMeeting("Stand-up", "Priya: Monday.");
        lookTwice(source());
        addMeeting("Stand-up", "Priya: Tuesday.");
        lookTwice(source());

        assertThat(handedOn).hasSize(2);
        assertThat(handedOn.get(0).transcript()).contains("Monday");
        assertThat(handedOn.get(1).transcript()).contains("Tuesday");
    }

    @Test
    @DisplayName("A meeting still being written waits, and is then handed on whole")
    void anUnfinishedOneWaits() {
        var finish = addUnfinished("Retro", "Priya: 142 is merged.");
        var source = source();
        new FolderWatcher(source, captured, Duration.ofHours(1)).pollOnce(handedOn::add);
        assertThat(handedOn).isEmpty();

        finish.run();
        lookTwice(source);

        assertThat(handedOn)
                .singleElement()
                .satisfies(content -> assertThat(content.transcript()).contains("Priya: 142 is merged."));
    }

    @Test
    @DisplayName("A meeting that could not be handed on is tried again")
    void aFailedHandOffIsTriedAgain() {
        addMeeting("Retro", "Priya: 142 is merged.");
        var source = source();
        var watcher = new FolderWatcher(source, captured, Duration.ofHours(1));
        for (var poll = 0; poll < 2; poll++) {
            watcher.pollOnce(_ -> {
                throw new IllegalStateException("the broker is down");
            });
        }

        lookTwice(source);

        assertThat(handedOn).hasSize(1);
    }

    @Test
    @DisplayName("One that cannot be read holds back no other")
    void oneBadMeetingBlocksNoOther() {
        addMeeting("Before", "Priya: one.");
        addUnreadable("Bad");
        addMeeting("After", "Priya: two.");

        lookTwice(source());

        assertThat(handedOn).extracting(CapturedContent::title).containsExactlyInAnyOrder("Before", "After");
    }

    @Test
    @DisplayName("Out of reach, it reports itself down, stops nothing, and shows no key it was given")
    void outOfReach(CapturedOutput log) {
        addMeeting("Retro", "Priya: 142 is merged.");
        addUnreadable("Bad");
        assertThat(source().checkHealth().up()).isTrue();
        lookTwice(source());
        var source = source();
        becomeUnreachable();

        assertThatCode(() -> lookTwice(source)).doesNotThrowAnyException();
        var health = source.checkHealth();

        assertThat(health.up()).isFalse();
        assertThat(health.detail()).doesNotContain(TOKEN);
        assertThat(log).contains("Could not").doesNotContain(TOKEN);
    }
}
