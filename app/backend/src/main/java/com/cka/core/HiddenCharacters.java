package com.cka.core;

import java.util.regex.Pattern;

/**
 * Characters a person cannot see, and a model, an assistant or GitHub can read: tags, spaces with no width, and
 * those that show the words after them backwards. The joiners stay, because Persian, Hindi and emoji need them.
 */
public final class HiddenCharacters {

    private static final Pattern HIDDEN = Pattern.compile(
            "[\\u00ad\\u200b\\u202a-\\u202e\\u2060-\\u2064\\u2066-\\u2069\\ufeff\\x{e0000}-\\x{e007f}]");

    private HiddenCharacters() {}

    public static String removedFrom(String text) {
        return HIDDEN.matcher(text).replaceAll("");
    }
}
