package com.cka.provider.capture;

import java.util.ArrayList;
import java.util.regex.Pattern;
import org.springframework.web.util.HtmlUtils;

/**
 * What was said, from a <a href="https://www.w3.org/TR/webvtt1/">WebVTT</a> transcript, which is what Zoom and
 * Teams both export. Zoom writes "Priya: hello." and Teams a voice tag, {@code <v Priya>hello.</v>}. Both
 * come out as the first, one line for each time somebody speaks, which is what mention detection expects. The
 * times are left out: nobody quotes one, and they cost more to summarise than the words do.
 */
final class WebVtt {

    private static final String HEADER = "WEBVTT";
    private static final Pattern VOICE = Pattern.compile("<v(?:\\.[^ \t>]*)?[ \t]+([^>]+)>");
    private static final Pattern TAG = Pattern.compile("</?(?:v|c|i|b|u|ruby|rt|lang)(?:[. \t][^>]*)?>|<[\\d:.]+>");

    /** A line break inside a cue is only layout, unless the next line names a speaker. */
    private static final Pattern LAYOUT = Pattern.compile("\n(?!\\p{L}[^:\n]{0,60}: )");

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
        for (var block : text.split("\n\n+")) {
            // A name for the cue may come before its times. Notes and styles have no times.
            var cue = block.split("\n", 3);
            var times = cue[0].contains("-->") ? 0 : 1;
            if (cue.length <= times + 1 || !cue[times].contains("-->")) {
                continue;
            }
            var said = block.substring(block.indexOf('\n', block.indexOf("-->")) + 1);
            for (var part : LAYOUT.matcher(said).replaceAll(" ").split("\n|(?=<v[. \t])")) {
                var voice = VOICE.matcher(part);
                var speaker = voice.lookingAt() ? plain(voice.group(1)) : null;
                var words = plain(TAG.matcher(part).replaceAll(""));
                if (words.isEmpty()) {
                    continue;
                }
                // Teams starts a cue every few words. Joined, a sentence can be quoted whole.
                if (speaker != null && speaker.equals(lastVoice)) {
                    lines.add(lines.removeLast() + " " + words);
                } else {
                    lines.add(speaker == null ? words : speaker + ": " + words);
                }
                lastVoice = speaker;
            }
        }
        return String.join("\n", lines);
    }

    /** Without escapes, and without the marks that only say which way text runs. */
    private static String plain(String text) {
        return HtmlUtils.htmlUnescape(text)
                .replace('\u00A0', ' ')
                .replaceAll("[\u200E\u200F]", "")
                .strip();
    }
}
