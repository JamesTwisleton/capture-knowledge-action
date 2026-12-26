package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
                "For the rubber duck, close 142-3."
            })
    void fails(String sentence) {
        assertThat(phrase.isSaidWith("142", sentence)).isFalse();
    }

    @Test
    @DisplayName("Finds an id with a project prefix, in any case")
    void findsAPrefixedId() {
        assertThat(phrase.isSaidWith("CKA-7", "For the rubber duck, close cka-7."))
                .isTrue();
    }

    @ParameterizedTest
    @DisplayName("Finds a number however it is said")
    @CsvSource({
        "142, one four two",
        "142, One forty-two",
        "142, one-four-two",
        "142, a hundred and forty two",
        "142, one hundred forty-two",
        "142, 1 4 2",
        "42, forty-two",
        "40, ticket forty",
        "7, issue number seven",
        "104, one oh four",
        "140, 'one forty, oh no'",
        "110, one ten",
        "900, nine hundred",
        "1205, twelve oh five",
        "1205, twelve hundred and five",
        "1234, twelve thirty-four",
        "2026, two thousand and twenty-six",
        "1142, one thousand one hundred and forty-two",
        "CKA-42, CKA forty-two",
        "CKA-42, CKA 42",
        "CKA-42, cka42",
        "CKA-42, C K A four two",
        "CKA-42, C.K.A. 42",
        "CKA-7, CKA seven",
        "CKA-7, CKA-seven",
        "CKA-42, C-K-A 42",
        "CKA-42, CKA #42",
        "CKA-42, CKA number forty-two",
        "P2-34, P2 34",
        "7, tickets seven",
        "7, ticket: seven",
        "42, CKA forty-two and ticket four two",
        "142, one forty\u2013two",
        "142, one forty\u2011two",
        "142, one forty\u00a0two",
        "142, one forty-two\u2014now",
        "142, tickets 142\u2013145",
        "145, tickets 142\u2013145",
        "142, issue\u2011142",
        "CKA-1007, CKA one oh oh seven",
        "CKA-420, 'CKA four two oh, now'",
        "100, 'one hundred, two of us agreed'",
        "CKA-42, CKA ticket forty-two",
        "142, 142\u20142 people agreed",
        "42, CKA forty-two and 143",
        "142, 142 to save one hundred million pounds",
        "142, 142 to save a thousand thousand",
        "'10142', 'ten thousand, one hundred and forty-two'"
    })
    void findsASpokenNumber(String id, String said) {
        assertThat(phrase.isSaidWith(id, "For the rubber duck, close " + said + " please."))
                .isTrue();
    }

    @ParameterizedTest
    @DisplayName("Words that name another ticket, or none, do not name this one")
    @CsvSource({
        "1, one four two",
        "42, one four two",
        "14, one four two",
        "42, one forty-two",
        "42, 1 4 2",
        "100, a hundred and forty two",
        "1, this one",
        "2, one of the two",
        "1, one forty-second",
        "140, one forty-second",
        "422, forty-two two days late",
        "42, forty-two two days late",
        "142, one forty two point five",
        "140, one forty two point five",
        "42, three point forty two",
        "100, a hundred percent",
        "142, one and forty two",
        "142, one or four two",
        "72, 7 2 days ago",
        "1142, one hundred one hundred and forty-two",
        "CKA-42, forty-two",
        "CKA-42, OPS forty-two",
        "CKA-42, CKA one forty-two",
        "CKA-42, CKA 142",
        "CKA-42, CKA 42.5",
        "CKA-42, blocka 42",
        "42, CKA-forty-two",
        "42, hundred forty-two",
        "42, the hundred and forty-two",
        "140, one forty\u2011two",
        "42, 1 forty-two",
        "142, 'ten thousand, one hundred and forty-two'",
        "42, zero four two",
        "42, two million and forty two",
        "140, one forty second",
        "100, two hundred hundred",
        "12, one two days early",
        "P2-34, P 234",
        "42, ticket forty \u2014 two people agreed",
        "42, ticket forty\u2014two people agreed",
        "42, ticket forty - two people agreed",
        "140, one forty 2",
        "CKA-1, CKA one oh oh seven",
        "CKA-42, 'CKA four two oh, now'",
        "CKA-1, CKA one double four",
        "CKA-1, CKA one oh",
        "CKA-10, CKA one oh",
        "CKA-4, CKA 4 2",
        "102, 'one hundred, two of us agreed'",
        "2, that ticket - two of us agreed",
        "1, 'that ticket, one of us agreed'",
        "CKA-2, CKA - two of us agreed",
        "CKA-2, CKA - 2 of us agreed",
        "100, the one hundred and first ticket",
        "CKA-2, CKA two hundredth",
        "100, one hundred and 42",
        "20, ticket twenty 5"
    })
    void doesNotFindAnother(String id, String said) {
        assertThat(phrase.isSaidWith(id, "For the rubber duck, close " + said + " please."))
                .isFalse();
    }

    /** A transcript with no full stops is one sentence, and this is asked about every ticket. */
    @Test
    @Timeout(5)
    @DisplayName("A very long sentence is searched quickly")
    void aLongSentence() {
        var sentence = "For the rubber duck, " + "this is the one that we said we would look at ".repeat(3000);

        for (var ticket = 0; ticket < 5; ticket++) {
            assertThat(phrase.isSaidWith("142", sentence)).isFalse();
        }
    }

    @Test
    @DisplayName("Numbers on either side of the phrase do not join up")
    void numbersEitherSideOfThePhraseDoNotJoinUp() {
        assertThat(phrase.isSaidWith("142", "Close one for the rubber duck forty two."))
                .isFalse();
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
