package com.cka.provider.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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

                        a name, 3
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
    @DisplayName("One in which nobody speaks is refused, so that somebody reads why it is not captured")
    void nothingSaid() {
        for (var silent : List.of("WEBVTT", "WEBVTT\n\n1\n00:01.000 --> 00:02.000\n<v Priya> </v>\n")) {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> WebVtt.transcript(silent))
                    .withMessage("Nobody says anything in it");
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
