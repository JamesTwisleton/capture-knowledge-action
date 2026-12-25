package com.cka.provider.capture;

import java.util.ArrayList;
import java.util.List;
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
    private static final Pattern TIMES = Pattern.compile("[ \t]*[\\d:.]+[ \t]*-->");
    private static final Pattern COMMENT = Pattern.compile("(NOTE|STYLE|REGION)([ \t].*)?");

    private static final Pattern VOICE = Pattern.compile("<v(?:\\.[^ \t>]*)?[ \t]+([^>]+)>");
    private static final Pattern NAME = Pattern.compile("(\\p{L}[^:\n]{0,60}): ");
    private static final Pattern TAG =
            Pattern.compile("</?(?:v|lang)(?:[. \t][^>]*)?>|</?(?:c|b|i|u|ruby|rt)(?:\\.[^> \t]*)?>|<[\\d:.]+>");

    private WebVtt() {}

    /** @throws IllegalArgumentException for a file that is not WebVTT, or in which nobody says anything */
    static String transcript(String vtt) {
        if (!vtt.startsWith(HEADER)) {
            throw new IllegalArgumentException("It does not begin with " + HEADER + ", so it is not a VTT transcript");
        }
        var lines = new ArrayList<String>();
        String lastSpeaker = null;
        for (var cue : cues(vtt)) {
            for (var part : parts(cue)) {
                var voice = VOICE.matcher(part);
                var words = plain(TAG.matcher(part).replaceAll(""));
                var name = NAME.matcher(words);
                String speaker = null;
                if (voice.lookingAt()) {
                    speaker = plain(voice.group(1));
                } else if (name.lookingAt()) {
                    speaker = name.group(1);
                    words = words.substring(name.end()).strip();
                }
                if (words.isEmpty()) {
                    continue;
                }
                // Both start a cue every few words. Joined, a sentence can be quoted whole.
                if (speaker != null && speaker.equals(lastSpeaker)) {
                    lines.add(lines.removeLast() + " " + words);
                } else {
                    lines.add(speaker == null ? words : speaker + ": " + words);
                }
                lastSpeaker = speaker;
            }
        }
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("Nobody says anything in it");
        }
        return String.join("\n", lines);
    }

    /**
     * The lines of each cue. Everything from one cue's times to the next's is kept, although an empty line
     * should end a cue: an exporter that breaks that rule would otherwise lose what somebody said.
     */
    private static List<List<String>> cues(String vtt) {
        var cues = new ArrayList<List<String>>();
        var inComment = false;
        var startsBlock = false;
        var mayBeCueName = false;
        for (var line : vtt.lines().toList()) {
            if (TIMES.matcher(line).lookingAt()) {
                if (mayBeCueName && !cues.isEmpty() && !cues.getLast().isEmpty()) {
                    cues.getLast().removeLast();
                }
                cues.add(new ArrayList<>());
                inComment = false;
            } else if (line.isBlank()) {
                inComment = false;
            } else if (startsBlock && COMMENT.matcher(line).matches()) {
                inComment = true;
            } else if (!inComment && !cues.isEmpty()) {
                cues.getLast().add(line);
            }
            mayBeCueName = !line.isBlank() && !inComment && (startsBlock || line.matches("\\d+"));
            startsBlock = line.isBlank();
        }
        return cues;
    }

    /** One for each person. A line break is only layout, unless the next line names somebody and no voice tag does. */
    private static List<String> parts(List<String> cue) {
        if (cue.stream().anyMatch(line -> VOICE.matcher(line).find())) {
            return List.of(String.join(" ", cue).split("(?=<v[. \t])"));
        }
        var parts = new ArrayList<String>();
        for (var line : cue) {
            if (parts.isEmpty() || NAME.matcher(line).lookingAt()) {
                parts.add(line);
            } else {
                parts.add(parts.removeLast() + " " + line);
            }
        }
        return parts;
    }

    /** Without escapes, and without the marks that only say which way text runs. */
    private static String plain(String text) {
        return HtmlUtils.htmlUnescape(text)
                .replace('\u00A0', ' ')
                .replaceAll("[\u200E\u200F]", "")
                .strip();
    }
}
