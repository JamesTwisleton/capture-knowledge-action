package com.cka.pipeline;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Cuts a transcript into the pieces the gates read. */
final class Transcript {

    /** About a minute of speech: enough context to recognise a ticket, short enough to quote. */
    static final int PASSAGE_LENGTH = 1000;

    private Transcript() {}

    /**
     * A new line always ends a sentence, because it is a new speaker: one person's trigger phrase
     * must not join up with a ticket number somebody else said.
     */
    static List<String> sentences(String transcript) {
        var sentences = new ArrayList<String>();
        transcript.lines().forEach(line -> {
            var breaks = BreakIterator.getSentenceInstance(Locale.ROOT);
            breaks.setText(line);
            var start = breaks.first();
            for (var end = breaks.next(); end != BreakIterator.DONE; start = end, end = breaks.next()) {
                var sentence = line.substring(start, end).strip();
                if (!sentence.isEmpty()) {
                    sentences.add(sentence);
                }
            }
        });
        return sentences;
    }

    /** Whole sentences, packed up to {@link #PASSAGE_LENGTH}. A longer sentence stands alone. */
    static List<String> passages(String transcript) {
        var passages = new ArrayList<String>();
        var passage = new StringBuilder();
        for (var sentence : sentences(transcript)) {
            if (!passage.isEmpty() && passage.length() + 1 + sentence.length() > PASSAGE_LENGTH) {
                passages.add(passage.toString());
                passage.setLength(0);
            }
            passage.append(passage.isEmpty() ? "" : "\n").append(sentence);
        }
        if (!passage.isEmpty()) {
            passages.add(passage.toString());
        }
        return passages;
    }
}
