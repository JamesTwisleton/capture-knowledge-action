package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Check 2: the trigger phrase and a ticket id in one sentence (T08)")
class TriggerPhraseTest {

    private final TriggerPhrase phrase = new TriggerPhrase("for the rubber duck");

    @ParameterizedTest
    @DisplayName("Passes however the transcriber punctuated it")
    @ValueSource(
            strings = {
                "For the rubber duck: please close issue 142.",
                "Priya Raman: for the, rubber duck close #142",
                "Close (142), FOR THE RUBBER DUCK!"
            })
    void passes(String sentence) {
        assertThat(phrase.isSaidWith("142", sentence)).isTrue();
    }

    @ParameterizedTest
    @DisplayName("Fails without the whole phrase, or without exactly this id")
    @ValueSource(
            strings = {
                "Please close issue 142.",
                "The rubber duck says close 142.",
                "For the rubber ducks, close 142.",
                "For the rubber duck, close it.",
                "For the rubber duck, close 1142.",
                "For the rubber duck, close 1421.",
                "For the rubber duck, close CKA-142.",
                "For the rubber duck, close 1.142.",
                "For the rubber duck, close 142.5.",
                "For the rubber duck, close 142-3.",
                // With a character nobody can see, so a reader sees 1142.
                "For the rubber duck, close 1\u200b142.",
                "For the rubber duck, close 1\ufe0f142.",
                "For the rubber duck, close 1\u034f142.",
                "For the rubber duck, close 1\u180b142.",
                "For the rubber duck, close 1\u2065142.",
                // Right to left, so a reader sees 421.
                "For the rubber duck, close \u200f1\u200f42\u200f.",
                "For the rubber duck, close 1\u0001142.",
                "For the rubber duck, close 1\u200e.142.",
                "For the rubber duck, close 142.\u200e5."
            })
    void fails(String sentence) {
        assertThat(phrase.isSaidWith("142", sentence)).isFalse();
    }

    @Test
    @DisplayName("Finds an id beside a mark that Hebrew and Arabic text holds")
    void findsAnIdBesideAHiddenMark() {
        assertThat(phrase.isSaidWith("142", "For the rubber duck, close \u200f142\u200f."))
                .isTrue();
    }

    @Test
    @DisplayName("Finds a phrase in a language that needs hidden characters, such as Persian")
    void findsAPhraseWithAJoiner() {
        var persian = new TriggerPhrase("نمی\u200cدانم");

        assertThat(persian.isSaidWith("142", "نمی\u200cدانم، 142")).isTrue();
        assertThat(persian.isSaidWith("142", "نمی دانم، 142")).isTrue();
    }

    @Test
    @DisplayName("Finds an id with a project prefix, in any case")
    void findsAPrefixedId() {
        assertThat(phrase.isSaidWith("CKA-7", "For the rubber duck, close cka-7."))
                .isTrue();
    }

    @Test
    @DisplayName("A number inside the phrase is not a ticket")
    void aNumberInsideThePhraseIsNotATicket() {
        assertThat(new TriggerPhrase("duck 9").isSaidWith("9", "Duck 9, close it."))
                .isFalse();
    }

    @ParameterizedTest
    @DisplayName("A phrase with no words in it matches nothing")
    @ValueSource(strings = {"", "  ", "!"})
    void anEmptyPhraseMatchesNothing(String blank) {
        assertThat(new TriggerPhrase(blank).isSaidWith("142", "Close 142!")).isFalse();
    }
}
