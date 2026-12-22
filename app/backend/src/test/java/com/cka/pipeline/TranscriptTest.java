package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("A transcript is cut into sentences and passages (T08)")
class TranscriptTest {

    @Test
    @DisplayName("A sentence ends at its punctuation, and always at a new speaker")
    void aSentenceEndsAtItsPunctuationAndAtANewSpeaker() {
        assertThat(Transcript.sentences("00:00:00\nPriya: for the rubber duck\nTom: 142 is done. Close v1.2?\n\n"))
                .containsExactly("00:00:00", "Priya: for the rubber duck", "Tom: 142 is done.", "Close v1.2?");
    }

    @Test
    @DisplayName("Passages hold whole sentences up to the limit, and lose nothing")
    void passagesHoldWholeSentences() {
        var sentence = "x".repeat(Transcript.PASSAGE_LENGTH / 2 - 1) + ".";
        var tooLong = "y".repeat(Transcript.PASSAGE_LENGTH + 1);

        assertThat(Transcript.passages(String.join("\n", sentence, "short.", sentence, tooLong)))
                .containsExactly(sentence + "\nshort.", sentence, tooLong);
    }

    @Test
    @DisplayName("A transcript with nothing in it has no passages")
    void anEmptyTranscriptHasNoPassages() {
        assertThat(Transcript.passages(" \n\n")).isEmpty();
    }
}
