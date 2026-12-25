package com.cka.provider.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.cka.core.CapturedContent;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import java.io.UncheckedIOException;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * What every place notes are kept must do (T24). A subclass says only how a person moves and deletes a note
 * there, and how that place goes wrong.
 */
@ExtendWith(OutputCaptureExtension.class)
abstract class KnowledgeContract {

    /** What a subclass has its vendor quote back in an error, if it has one that is given a key. */
    static final String TOKEN = "made-up-token-that-nobody-may-see";

    /** One that remembers nothing itself, as after a restart. It uses the same place every time. */
    abstract KnowledgeProvider provider();

    /** The same product, with its notes somewhere else. */
    abstract KnowledgeProvider providerElsewhere();

    /** As a person does it: a new title, in another folder. */
    abstract void moveAndRename(PageReference page) throws Exception;

    abstract void delete(PageReference page) throws Exception;

    abstract void becomeUnreachable() throws Exception;

    PageReference store(String title, String summary) {
        return store(provider(), title, summary);
    }

    private static PageReference store(KnowledgeProvider provider, String title, String summary) {
        return provider.store("default", content(title), summary(summary));
    }

    private static CapturedContent content(String title) {
        return CapturedContent.builder()
                .sourceId("test:" + title)
                .sourceUri("https://meet.example/recording")
                .title(title)
                .contentType("Sprint Refinement")
                .transcript("Priya: 142 is merged.")
                .build();
    }

    private static Summary summary(String text) {
        return Summary.builder()
                .text(text)
                .producedBy(
                        Provenance.builder().provider("test").model("made-up").build())
                .promptVersion(1)
                .build();
    }

    private String read(PageReference page, String title) {
        return provider().read("default", page.id(), title).orElseThrow();
    }

    private Set<String> deleted(PageReference... pages) {
        return provider()
                .deleted("default", Stream.of(pages).map(PageReference::id).collect(Collectors.toSet()));
    }

    @Test
    @DisplayName("A note is there as soon as it is stored, and says which store it is in")
    void thereAtOnce() {
        var page = store("Retro", "The team agreed 142 is done.");

        assertThat(read(page, "Retro")).contains("The team agreed 142 is done.");
        assertThat(page.location()).isNotBlank();
        assertThat(page.store()).isEqualTo(provider().storeId());
        assertThat(deleted(page)).isEmpty();
        assertThat(provider().read("team-b", page.id(), "Retro"))
                .as("another pipeline's")
                .isEmpty();
    }

    @Test
    @DisplayName("The same product with its notes elsewhere is another store")
    void anotherPlaceIsAnotherStore() {
        var there = store(providerElsewhere(), "Retro", "First.");

        assertThat(store("Retro", "First.").store()).isNotEqualTo(there.store());
    }

    @Test
    @DisplayName("Two meetings with one title have a note each")
    void oneTitleTwoNotes() {
        var monday = store("Stand-up", "Monday went well.");
        var tuesday = store("Stand-up", "Tuesday did not.");
        var again = store("Stand-up", "Nor did Wednesday.");

        assertThat(Set.of(monday.id(), tuesday.id(), again.id())).hasSize(3);
        assertThat(read(monday, "Stand-up")).contains("Monday went well.");
        assertThat(read(tuesday, "Stand-up")).contains("Tuesday did not.");
        assertThat(read(again, "Stand-up")).contains("Nor did Wednesday.");
    }

    @Test
    @DisplayName("A note a person has moved and renamed is still found, by the ID it was stored with")
    void movedIsNotDeleted() throws Exception {
        var page = store("Retro", "The team agreed 142 is done.");

        moveAndRename(page);

        assertThat(deleted(page)).isEmpty();
        assertThat(read(page, "Retro")).contains("The team agreed 142 is done.");
    }

    @Test
    @DisplayName("A deleted note is reported, and its neighbour with the same title is not")
    void deletedIsReported() throws Exception {
        var gone = store("Retro", "First.");
        var kept = store("Retro", "Second.");

        delete(gone);

        assertThat(deleted(gone, kept)).containsExactly(gone.id());
        assertThat(provider().read("default", gone.id(), "Retro")).isEmpty();
    }

    @Test
    @DisplayName("Out of reach, it reports itself down and fails, and never says a note was deleted or shows its key")
    void outOfReach(CapturedOutput log) throws Exception {
        var page = store("Retro", "First.");
        assertThat(provider().checkHealth().up()).isTrue();

        becomeUnreachable();

        var asked = catchThrowable(() -> deleted(page));
        assertThat(asked).isNotNull();
        assertThat(catchThrowable(() -> read(page, "Retro")))
                .as("nor that it is not there")
                .isInstanceOf(UncheckedIOException.class);
        assertThat(provider().checkHealth())
                .satisfies(health -> assertThat(health.up()).isFalse())
                .satisfies(health -> assertThat(health.detail()).doesNotContain(TOKEN));
        for (var cause = asked; cause != null; cause = cause.getCause()) {
            assertThat(cause.toString()).doesNotContain(TOKEN);
        }
        assertThat(log).doesNotContain(TOKEN);
    }

    static Stream<String> awkwardTitles() {
        return Stream.of(
                "Q3/Q4 planning: \"scope\" <draft> | v2?",
                "../../etc/passwd",
                "Tom & Priya's 1:1 ]]> --> {code}",
                "Größe 会議 🎉",
                "会議".repeat(200),
                "Retro\r\ncka-id: somebody-elses",
                " . ");
    }

    @ParameterizedTest
    @MethodSource("awkwardTitles")
    @DisplayName("Whatever a meeting is called, its note is stored, read back and found again")
    void awkwardTitlesAreStored(String title) throws Exception {
        var page = store(title, "The team agreed 142 is done.");

        assertThat(read(page, title)).contains("The team agreed 142 is done.");
        assertThat(deleted(page)).isEmpty();
        delete(page);
        assertThat(deleted(page)).containsExactly(page.id());
    }

    @Test
    @DisplayName("HTML in a summary reads back as the text it was")
    void htmlIsText() {
        var page = store("Retro", "Before <script>alert(1)</script> & <b>after</b> ]]> </ac:structured-macro>");

        assertThat(read(page, "Retro"))
                .contains("Before", "<script>alert(1)</script>", "& <b>after</b> ]]> </ac:structured-macro>");
    }
}
