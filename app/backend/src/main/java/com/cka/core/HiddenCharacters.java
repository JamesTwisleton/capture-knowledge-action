package com.cka.core;

import java.util.regex.Pattern;

/**
 * Characters a person cannot see, and a model, an assistant or GitHub can read: tags, spaces with no width,
 * variation selectors, and those that show the words after them backwards. The joiners and the two selectors that
 * choose between a letter and its emoji stay, because Persian, Hindi and emoji need them. The flags of England,
 * Scotland and Wales are made of tags, and become a plain black flag.
 */
public final class HiddenCharacters {

    private static final Pattern HIDDEN = Pattern.compile("[\\u00ad\\u034f\\u200b\\u202a-\\u202e\\u2060-\\u2064"
            + "\\u2066-\\u2069\\ufe00-\\ufe0d\\ufeff\\x{e0000}-\\x{e0fff}]");

    private HiddenCharacters() {}

    public static String removedFrom(String text) {
        return HIDDEN.matcher(text).replaceAll("");
    }
}
