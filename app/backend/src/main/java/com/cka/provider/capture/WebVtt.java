package com.cka.provider.capture;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * What was said, from a <a href="https://www.w3.org/TR/webvtt1/">WebVTT</a> transcript, which is what Zoom and
 * Teams both export. Zoom writes "Priya: hello." and Teams a voice tag, {@code <v Priya>hello.</v>}. Both
 * come out as the first. The times are left out: nobody quotes one, and they cost the summary's reader and
 * its price more than the words do.
 */
final class WebVtt {

    private static final String HEADER = "WEBVTT";
    private static final Pattern BLANK_LINE = Pattern.compile("\n[ \t]*\n");
    private static final Pattern VOICE = Pattern.compile("<v(?:\\.[^ \t>]*)?[ \t]+([^>]+)>");
    private static final Pattern TAG = Pattern.compile("</?(?:v|c|i|b|u|ruby|rt|lang)(?:[. \t][^>]*)?>|<[\\d:.]+>");

    private WebVtt() {}

    /**
     * Blank if nobody has said anything in it yet.
     *
     * @throws IllegalArgumentException for a file that is not WebVTT
     */
    static String transcript(String vtt) {
        var text = vtt.replace("\r\n", "\n").replace('\r', '\n');
        if (!text.startsWith(HEADER)) {
            throw new IllegalArgumentException("It does not begin with " + HEADER + ", so it is not a VTT transcript");
        }
        var lines = new ArrayList<String>();
        String lastVoice = null;
        for (var block : BLANK_LINE.split(text)) {
            var cue = block.lines().toList();
            // A name for the cue may come before its times. Notes and styles have no times.
            var times = cue.isEmpty() || cue.getFirst().contains("-->") ? 0 : 1;
            if (cue.size() <= times || !cue.get(times).contains("-->")) {
                continue;
            }
            for (var line : cue.subList(times + 1, cue.size())) {
                var voice = VOICE.matcher(line);
                var speaker = voice.find() ? unescaped(voice.group(1)).strip() : null;
                var said = unescaped(TAG.matcher(line).replaceAll("")).strip();
                if (said.isEmpty()) {
                    continue;
                }
                // Teams starts a cue every few words. Joined, a sentence can be quoted whole.
                if (speaker != null && speaker.equals(lastVoice)) {
                    lines.add(lines.removeLast() + " " + said);
                } else {
                    lines.add(speaker == null ? said : speaker + ": " + said);
                }
                lastVoice = speaker;
            }
        }
        return String.join("\n", lines);
    }

    /** The only escapes the format has. The ampersand's goes last, or {@code &amp;lt;} would become a bracket. */
    private static String unescaped(String text) {
        for (var escape : Arrays.asList("&lt;|<", "&gt;|>", "&nbsp;| ", "&lrm;|", "&rlm;|", "&amp;|&")) {
            var parts = escape.split("\\|", 2);
            text = text.replace(parts[0], parts[1]);
        }
        return text;
    }
}
