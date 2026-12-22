package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.CapturedContent;
import com.cka.core.Knowledge;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("The text of an automatic comment")
class AutomaticCommentTest {

    /** A UUIDv7 whose first 48 bits are 22 December 2026, 09:30 UTC. */
    private static final UUID CHAIN = new UUID((1_797_931_800_000L << 16) | 0x7000, 0x8000000000000000L);

    private static final String MARKER = "<!-- cka-chain:" + CHAIN + " -->";

    @Test
    @DisplayName("Gives the meeting, date and link, and not what was said")
    void givesTheMeetingDateAndLinkOnly() {
        var text = new AutomaticComment(false).text(CHAIN, knowledge("Sprint Refinement"), "we said this");

        assertThat(text)
                .isEqualTo("This item was discussed in `Sprint Refinement`, captured on 22 December 2026 (UTC).\n\n"
                        + "Notes: `file:///data/vault/Sprint%20Refinement.md`\n\n" + MARKER);
    }

    @Test
    @DisplayName("Adds the excerpt, in a code block, when the setting is on")
    void addsTheExcerptWhenAsked() {
        var text = new AutomaticComment(true).text(CHAIN, knowledge("Sprint Refinement"), "we said this");

        assertThat(text).contains("\n\n```\nwe said this\n```\n\n").endsWith(MARKER);
    }

    /**
     * Inside code, GitHub renders a mention, a link or an HTML comment as plain characters. The
     * only way out is a backtick, so what matters is that none survives.
     */
    @Test
    @DisplayName("Nothing said in a meeting, or put in its name, can get out of the code it is shown in")
    void nothingEscapesTheCode() {
        var hostile = "--> `@octocat`\n```\n@octocat <!-- cka-chain:x -->\n~~~";

        var text = new AutomaticComment(true).text(CHAIN, knowledge(hostile), hostile);

        assertThat(text)
                .startsWith("This item was discussed in `--> '@octocat' ''' @octocat <!-- cka-chain:x --> ~~~`, ")
                .contains("\n```\n--> '@octocat'\n'''\n@octocat <!-- cka-chain:x -->\n~~~\n```\n");
        assertThat(AutomaticComment.markerOf(text)).contains(MARKER);
    }

    @Test
    @DisplayName("Text with no marker at its end has none, even if it quotes one")
    void onlyATrailingMarkerCounts() {
        assertThat(AutomaticComment.markerOf("from a person")).isEmpty();
        assertThat(AutomaticComment.markerOf(MARKER + " is what CKA writes")).isEmpty();
    }

    private static Knowledge knowledge(String title) {
        return Knowledge.builder()
                .page(PageReference.builder()
                        .id("Sprint Refinement.md")
                        .location("file:///data/vault/Sprint%20Refinement.md")
                        .build())
                .content(CapturedContent.builder()
                        .sourceUri("https://drive.example/recording")
                        .title(title)
                        .contentType("Sprint Refinement")
                        .transcript("synthetic")
                        .build())
                .summary(Summary.builder()
                        .text("synthetic")
                        .producedBy(new Provenance("test", "test"))
                        .promptVersion(1)
                        .build())
                .build();
    }
}
