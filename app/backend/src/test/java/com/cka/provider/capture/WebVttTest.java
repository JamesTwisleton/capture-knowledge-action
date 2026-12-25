package com.cka.provider.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The examples follow what Zoom and Teams document. Neither has been checked with a real export. */
@DisplayName("A VTT transcript is read as who said what")
class WebVttTest {

    @Test
    @DisplayName("Zoom's: numbered, with the speaker's name in the text")
    void zoom() {
        assertThat(WebVtt.transcript("""
                        WEBVTT

                        1
                        00:00:01.000 --> 00:00:04.000
                        Priya Shah: 142 is merged.

                        2
                        00:00:04.500 --> 00:00:06.000
                        Sam: Then it can

                        3
                        00:00:06.000 --> 00:00:07.000
                        Sam: be closed.
                        """)).isEqualTo("""
                        Priya Shah: 142 is merged.
                        Sam: Then it can be closed.""");
    }

    @Test
    @DisplayName("Teams': the speaker in a voice tag, and a sentence over several cues is put back together")
    void teams() {
        assertThat(WebVtt.transcript("""
                        WEBVTT

                        0b1c/12-0
                        00:00:01.000 --> 00:00:02.000
                        <v Priya Shah>142 is</v>

                        0b1c/12-1
                        00:00:02.000 --> 00:00:03.000
                        <v Priya Shah>merged &amp; live.</v>

                        0b1c/13-0
                        00:00:04.000 --> 00:00:05.000
                        <v.loud Sam>Close it.</v>
                        """)).isEqualTo("""
                        Priya Shah: 142 is merged & live.
                        Sam: Close it.""");
    }

    @Test
    @DisplayName("Notes, styles and times are left out, whatever ends the lines")
    void onlyWhatWasSaid() {
        assertThat(WebVtt.transcript("""
                        WEBVTT - Retro
                        Kind: captions

                        STYLE
                        ::cue { color: red }

                        NOTE nobody said this

                        00:01.000 --> 00:02.000 align:start
                        <i>Kill</i> the job if a <b there> &lt; b &amp;lt; c
                        on two lines

                        NOTE nor this
                        """.replace("\n", "\r\n")))
                .isEqualTo("Kill the job if a <b there> < b &lt; c on two lines");
    }

    @Test
    @DisplayName("Two people in one cue stay two, and one person's words over two lines stay together")
    void whoSaidWhat() {
        assertThat(WebVtt.transcript("""
                        WEBVTT

                        00:01.000 --> 00:02.000
                        <v Priya>For the rubber duck
                        close 142.</v> <v Sam O&#39;Neil>Don&#39;t.</v>

                        00:02.000 --> 00:03.000
                        Tom: I agree
                        with Sam.
                        Priya: Fine.
                        """)).isEqualTo("""
                        Priya: For the rubber duck close 142.
                        Sam O'Neil: Don't.
                        Tom: I agree with Sam.
                        Priya: Fine.""");
    }

    @Test
    @DisplayName("Spare empty lines and an empty cue lose nothing that comes after")
    void spareLines() {
        assertThat(WebVtt.transcript("""
                        WEBVTT


                        1
                        00:01.000 --> 00:02.000

                        2
                        00:02.000 --> 00:03.000
                        Priya: two


                        3
                        00:03.000 --> 00:04.000
                        Sam: three
                        """)).isEqualTo("Priya: two\nSam: three");
    }

    @Test
    @DisplayName("What an exporter gets wrong about empty lines loses nobody's words")
    void untidy() {
        assertThat(WebVtt.transcript("""
                        WEBVTT
                        1
                        00:01.000 --> 00:02.000

                        Priya: one
                        2
                        00:02.000 --> 00:03.000
                        Sam: two

                        and a half

                        name-3
                        00:03.000 --> 00:04.000
                        Tom: three
                        """)).isEqualTo("Priya: one\nSam: two and a half\nTom: three");
        assertThat(WebVtt.transcript(
                        "WEBVTT\n \n00:01.000 --> 00:02.000\nPriya: one\n \n00:02.000 --> 00:03.000\nSam: two"))
                .isEqualTo("Priya: one\nSam: two");
    }

    @Test
    @DisplayName("A colon at the start of a line names nobody where voice tags do")
    void aColonInAVoice() {
        assertThat(
                        WebVtt.transcript(
                                "WEBVTT\n\n00:01.000 --> 00:02.000\n<v Priya>For the rubber duck: we have one\nproblem: close 142</v>"))
                .isEqualTo("Priya: For the rubber duck: we have one problem: close 142");
    }

    @Test
    @DisplayName("Spaces that do not break, and marks for the direction of text, are not in the words")
    void invisible() {
        assertThat(WebVtt.transcript("WEBVTT\n\n00:01.000 --> 00:02.000\n\u200EPriya:\u00A0one&nbsp;two\u200F"))
                .isEqualTo("Priya: one two");
    }

    @Test
    @DisplayName("What might be a cue's name, a tag or a time, but might be speech, is kept")
    void whenInDoubt() {
        assertThat(cues("", "Priya: close 142")).isEqualTo("Priya: close 142\nSam: ok");
        assertThat(cues("Priya: Hello", "", "please close 142")).isEqualTo("Priya: Hello please close 142\nSam: ok");
        assertThat(cues("Priya: which one", "142")).isEqualTo("Priya: which one 142\nSam: ok");
        assertThat(cues("", "yes")).isEqualTo("yes\nSam: ok");
        assertThat(cues("Priya: which", "", "142")).isEqualTo("Priya: which 142\nSam: ok");
        assertThat(cues("", "Priya:142")).isEqualTo("Priya:142\nSam: ok");
        assertThat(cues("Priya: close <142>")).isEqualTo("Priya: close <142>\nSam: ok");
        assertThat(cues("Priya: move it", "10:30 --> 11:00 please"))
                .isEqualTo("Priya: move it 10:30 --> 11:00 please\nSam: ok");
        assertThat(cues("Priya: yes", "Two things:")).isEqualTo("Priya: yes\nTwo things:\nSam: ok");
        assertThat(cues("3 --> 4 please")).isEqualTo("3 --> 4 please\nSam: ok");
        assertThat(cues("<v Priya close <i>142</i></v>")).contains("close 142");
        assertThat(cues("<v Priya close 142</v>")).contains("Priya close 142").endsWith("\nSam: ok");
    }

    @Test
    @DisplayName("Two people's words are not on one line, whatever their names begin with")
    void neverTwoInOne() {
        assertThat(cues("+44 7700 900: hello", "(Guest) Al: yo"))
                .isEqualTo("+44 7700 900: hello\n(Guest) Al: yo\nSam: ok");
        assertThat(cues("Priya: yes", "<b>Tom</b>: no")).isEqualTo("Priya: yes\nTom: no\nSam: ok");
        assertThat(cues("<v Priya>Hi</v>", "Tom: no")).isEqualTo("Priya: Hi\nTom: no\nSam: ok");
        assertThat(cues("Priya: yes", "[Guest] Al: no", "Tom:", "I disagree"))
                .isEqualTo("Priya: yes\n[Guest] Al: no\nTom: I disagree\nSam: ok");
        assertThat(cues("<v Priya>Hi</v> no")).isEqualTo("Priya: Hi\nno\nSam: ok");
    }

    @Test
    @DisplayName("Whoever a voice tag names is a person, and what they say is joined")
    void anyTaggedName() {
        assertThat(WebVtt.transcript(
                        "WEBVTT\n\n00:01.000-->00:02.000\n00:02.000-->00:03.000\n<v Priya de Souza>Close</v>"
                                + "\n\n00:03.000 --> 00:04.000\n<v Priya de Souza>142.</v>"))
                .isEqualTo("Priya de Souza: Close 142.");
    }

    @Test
    @DisplayName("Words before a colon are not taken for a name and dropped when they are said again")
    void aSentenceIsNoName() {
        assertThat(cues("Do not close: 142", "Do not close: 143"))
                .isEqualTo("Do not close: 142\nDo not close: 143\nSam: ok");
    }

    @Test
    @Timeout(20)
    @DisplayName("A long file does not hold up the others")
    void aLongFile() {
        assertThat(cues("Priya: yes\n".repeat(500_000), "a\n".repeat(500_000))).endsWith("Sam: ok");
    }

    /** One cue with these lines, and after it, with no empty line between, one of Sam's. */
    private static String cues(String... lines) {
        return WebVtt.transcript("WEBVTT\n\n00:01.000 --> 00:02.000\n" + String.join("\n", lines)
                + "\n00:02.000 --> 00:03.000\nSam: ok\n");
    }

    @Test
    @DisplayName("One in which nobody speaks is refused, so that somebody reads why it is not captured")
    void nothingSaid() {
        for (var silent : List.of("WEBVTT", "WEBVTT\n\n1\n00:01.000 --> 00:02.000\n<v Priya> </v>\n")) {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> WebVtt.transcript(silent))
                    .withMessage("No speech was found in it");
        }
    }

    @Test
    @DisplayName("Another kind of file is refused")
    void notVtt() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> WebVtt.transcript("1\n00:00:01,000 --> 00:00:02,000\nAn SRT file"))
                .withMessageContaining("not a VTT transcript");
    }
}
