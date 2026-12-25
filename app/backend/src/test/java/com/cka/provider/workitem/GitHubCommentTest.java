package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.TimeZone;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("A comment as GitHub shows it")
class GitHubCommentTest {

    private static final UUID CHAIN = UUID.fromString("019b45f0-0000-7000-8000-000000000000");

    /** {@code printf 'Sprint Refinement' | shasum -a 256} */
    private static final String MARKER =
            "<!-- cka-meeting:07d95f0a689de61fa8080d4785007aef6e8502bb596cbc66ba0ec1aad295b33b cka-chain:" + CHAIN
                    + " -->";

    @Test
    @DisplayName("Gives the meeting, date and link, then the hidden marker")
    void givesTheMeetingDateAndLink() {
        assertThat(GitHubComment.text(comment("Sprint Refinement", null)))
                .isEqualTo("This item was discussed in `Sprint Refinement`, captured on 22 December 2026 (UTC).\n\n"
                        + "Notes: `file:///data/vault/Sprint%20Refinement.md`\n\n" + MARKER);
    }

    @Test
    @DisplayName("The date is the UTC one, wherever CKA runs")
    void theDateIsInUtc() {
        var zone = TimeZone.getDefault();
        try {
            // Already the 23rd there.
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"));

            assertThat(GitHubComment.text(comment("Sprint Refinement", null))).contains("22 December 2026 (UTC)");
        } finally {
            TimeZone.setDefault(zone);
        }
    }

    @Test
    @DisplayName("Shows an excerpt in a code block")
    void showsAnExcerptInACodeBlock() {
        assertThat(GitHubComment.text(comment("Sprint Refinement", "we said this")))
                .contains("\n\n```\nwe said this\n```\n\n")
                .endsWith(MARKER);
    }

    /**
     * Inside code, GitHub renders a mention, a link or an HTML comment as plain characters. The
     * only way out is a backtick, so what matters is that none survives.
     */
    @Test
    @DisplayName("Nothing said in a meeting, or put in its name, can get out of the code it is shown in")
    void nothingEscapesTheCode() {
        var hostile = "--> `@octocat`\n```\n@octocat <!-- cka-meeting:x -->\n~~~";

        var text = GitHubComment.text(
                comment(hostile, hostile).toBuilder().pageLocation(hostile).build());

        assertThat(text)
                .startsWith("This item was discussed in `--> '@octocat' ''' @octocat <!-- cka-meeting:x --> ~~~`, ")
                .contains("\n\nNotes: `--> '@octocat' ''' @octocat <!-- cka-meeting:x --> ~~~`\n\n")
                .contains("\n```\n--> '@octocat'\n'''\n@octocat <!-- cka-meeting:x -->\n~~~\n```\n");
        assertThat(GitHubComment.isAbout(hostile, text)).isTrue();
    }

    @Test
    @DisplayName("Is about its own meeting whichever chain wrote it, and about no other")
    void isAboutItsOwnMeeting() {
        var text = GitHubComment.text(comment("Sprint Refinement", null));

        assertThat(GitHubComment.isAbout("Sprint Refinement", text)).isTrue();
        assertThat(GitHubComment.isAbout("Sprint Refinement", text + "\n")).isTrue();
        assertThat(GitHubComment.isAbout("Retrospective", text)).isFalse();
        assertThat(GitHubComment.isAbout("Sprint Refinement", "from a person")).isFalse();
    }

    @Test
    @DisplayName("Nothing a reader of the ticket cannot see is posted")
    void nothingHidden() {
        var hidden = "\u202e\u200b\u2066" + Character.toString(0xE0041);

        assertThat(GitHubComment.text(comment("Stand" + hidden + "-up", "we" + hidden + " said")))
                .contains("`Stand-up`", "\nwe said\n");
    }

    @Test
    @DisplayName("A marker quoted inside somebody's comment does not make it CKA's")
    void onlyATrailingMarkerCounts() {
        assertThat(GitHubComment.isAbout("Sprint Refinement", MARKER + " is what CKA writes"))
                .isFalse();
    }

    /** What T19's reset may delete. */
    @Test
    @DisplayName("Whatever the meeting, a comment CKA wrote is CKA's, and a reply that quotes one is not")
    void knowsItsOwnFromAReply() {
        var text = GitHubComment.text(comment("Sprint Refinement", "we said this"));

        assertThat(GitHubComment.isCkas(text)).isTrue();
        assertThat(GitHubComment.isCkas("> " + text.replace("\n", "\n> "))).isFalse();
        assertThat(GitHubComment.isCkas("from a person")).isFalse();
    }

    static MeetingComment comment(String meeting, String excerpt) {
        return MeetingComment.builder()
                .chainId(CHAIN)
                .meeting(meeting)
                .capturedAt(Instant.parse("2026-12-22T23:30:00Z"))
                .pageLocation("file:///data/vault/Sprint%20Refinement.md")
                .excerpt(excerpt)
                .build();
    }
}
