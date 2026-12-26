package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.TimeZone;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("A comment as GitHub shows it")
class GitHubCommentTest {

    private static final UUID CHAIN = UUID.fromString("019b45f0-0000-7000-8000-000000000000");

    /** {@code printf 'google-drive:Sprint Refinement' | shasum -a 256} */
    private static final String MARKER =
            "<!-- cka-meeting:75b1d443a0ca39845dc086df9cfd2c99b2cd0dd72745a697b28de87e55242fa8 cka-chain:" + CHAIN
                    + " -->";

    /** What CKA wrote before T24: {@code printf 'Sprint Refinement' | shasum -a 256} */
    private static final String OLD_MARKER =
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
        assertThat(GitHubComment.isAbout(comment(hostile, null), text)).isTrue();
    }

    @Test
    @DisplayName("Is about its own meeting whichever chain wrote it, and about no other")
    void isAboutItsOwnMeeting() {
        var text = GitHubComment.text(comment("Sprint Refinement", null));

        assertThat(GitHubComment.isAbout(comment("Sprint Refinement", null), text))
                .isTrue();
        assertThat(GitHubComment.isAbout(comment("Sprint Refinement", null), text + "\n"))
                .isTrue();
        assertThat(GitHubComment.isAbout(comment("Retrospective", null), text)).isFalse();
        assertThat(GitHubComment.isAbout(comment("Sprint Refinement", null), "from a person"))
                .isFalse();
    }

    @Test
    @DisplayName("Is about no other meeting with its title, unless it is from before T24, when only the title was kept")
    void anotherMeetingMayShareItsTitle() {
        var meeting = comment("Sprint Refinement", null);
        var another = meeting.toBuilder().sourceId("google-drive:another").build();

        assertThat(GitHubComment.isAbout(another, GitHubComment.text(meeting))).isFalse();
        assertThat(GitHubComment.isAbout(meeting, OLD_MARKER)).isTrue();
        assertThat(GitHubComment.isAbout(another, OLD_MARKER)).isTrue();
        // An event from before the upgrade may still be waiting when the new version starts.
        var waiting = meeting.toBuilder().sourceId("Sprint Refinement").build();
        assertThat(GitHubComment.isAbout(meeting, GitHubComment.text(waiting))).isTrue();
        assertThat(GitHubComment.isAbout(waiting, OLD_MARKER)).isTrue();
        assertThat(GitHubComment.isAbout(waiting, GitHubComment.text(meeting))).isFalse();
        assertThat(GitHubComment.isAbout(comment("Retrospective", null), OLD_MARKER))
                .isFalse();
        assertThat(GitHubComment.isCkas(OLD_MARKER)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://acme.atlassian.net/wiki/spaces/CKA/pages/123/Sprint+Refinement",
                "https://notes.example:8443/a?b=c&d=e%20f#g"
            })
    @DisplayName("A note on the web is a link")
    void aWebAddressIsALink(String address) {
        assertThat(notes(address)).isEqualTo("Notes: <" + address + ">");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "file:///data/vault/Retro.md",
                "http://notes.example/a",
                "javascript:alert(1)",
                "https://notes.example/a> @octocat <b",
                "https://notes.example/a b",
                "https://notes.example/a)[x](https://evil.example",
                "https://notes.example@evil.example/",
                "https://notes.example/\n@octocat"
            })
    @DisplayName(
            "An address of a file on CKA's machine, or one that could mean more than itself, is shown and is no link")
    void anyOtherAddressIsText(String address) {
        assertThat(notes(address)).startsWith("Notes: `").endsWith("`");
    }

    private static String notes(String address) {
        var text = GitHubComment.text(
                comment("Retro", null).toBuilder().pageLocation(address).build());
        return text.lines()
                .filter(line -> line.startsWith("Notes: "))
                .findFirst()
                .orElseThrow();
    }

    @Test
    @DisplayName("A marker quoted inside somebody's comment does not make it CKA's")
    void onlyATrailingMarkerCounts() {
        assertThat(GitHubComment.isAbout(comment("Sprint Refinement", null), MARKER + " is what CKA writes"))
                .isFalse();
    }

    @Test
    @DisplayName("Says why an item was closed: the meeting, its date, the score and the approval, then its own marker")
    void saysWhyAnItemWasClosed() {
        assertThat(GitHubComment.text(closed("Sprint Refinement").build()))
                .isEqualTo("A person approved closing this item in CKA.\n\n"
                        + "Somebody asked for it in `Sprint Refinement`, captured on 22 December 2026 (UTC)."
                        + " CKA's score for that was 93.5%.\n\n"
                        + "<!-- cka-closed cka-chain:" + CHAIN + " -->");
        assertThat(GitHubComment.text(closed(null).build())).contains("Somebody asked for it in a meeting, ");
    }

    @Test
    @DisplayName("An approver's address tags nobody, and nothing that was said gets out of the code it is shown in")
    void nothingInAReasonEscapes() {
        var hostile = "--> `@octocat`\n```\n@octocat";

        var text = GitHubComment.text(
                closed(hostile).approvedBy("sam`@octocat").excerpt(hostile).build());

        assertThat(text)
                .contains("in `--> '@octocat' ''' @octocat`, ")
                .contains("\n\nApproved by: `sam'@octocat`\n\n")
                .contains("\n```\n--> '@octocat'\n'''\n@octocat\n```\n");
    }

    @Test
    @DisplayName("A reason for closing and a meeting's comment are never taken for each other, and both are CKA's")
    void theTwoKindsAreToldApart() {
        var why = GitHubComment.text(closed("Sprint Refinement").build());
        var discussed = GitHubComment.text(comment("Sprint Refinement", null));

        assertThat(GitHubComment.saysWhyClosed(CHAIN, why)).isTrue();
        assertThat(GitHubComment.saysWhyClosed(UUID.randomUUID(), why)).isFalse();
        assertThat(GitHubComment.saysWhyClosed(CHAIN, discussed)).isFalse();
        assertThat(GitHubComment.isAbout(comment("Sprint Refinement", null), why))
                .isFalse();
        assertThat(GitHubComment.isCkas(why)).isTrue();
    }

    static CloseReason.CloseReasonBuilder closed(String meeting) {
        return CloseReason.builder()
                .chainId(CHAIN)
                .meeting(meeting)
                .capturedAt(Instant.parse("2026-12-22T23:30:00Z"))
                .confidence(0.935);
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
                .sourceId("google-drive:" + meeting)
                .meeting(meeting)
                .capturedAt(Instant.parse("2026-12-22T23:30:00Z"))
                .pageLocation("file:///data/vault/Sprint%20Refinement.md")
                .excerpt(excerpt)
                .build();
    }
}
