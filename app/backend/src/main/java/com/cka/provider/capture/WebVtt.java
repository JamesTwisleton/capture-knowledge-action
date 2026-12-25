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
    /** Both ends, because somebody may type "10:30 --> 11:00". */
    private static final Pattern TIMES = Pattern.compile("[ \t]*\\d+:[\\d:.]+[ \t]*-->[ \t]*\\d+:[\\d:]+\\.\\d{3}");

    private static final Pattern COMMENT = Pattern.compile("(NOTE|STYLE|REGION)([ \t].*)?");

    /** As Teams writes one. Another without a number may be something somebody said, so it is kept. */
    private static final Pattern CUE_NAME = Pattern.compile("(?=.*\\d)(?=.*[/-])\\S+");

    private static final Pattern VOICE = Pattern.compile("<v(?:\\.[^<> \t]*)?[ \t]+([^<>]+)>");
    private static final Pattern TAG =
            Pattern.compile("</?(?:v|lang)(?:[. \t][^<>]*)?>|</?(?:c|b|i|u|ruby|rt)(?:\\.[^<> \t]*)?>|<\\d+:[\\d:.]+>");

    /** What a line may begin with to be somebody else's. Better one line too many than two people in one. */
    private static final Pattern SPEAKER = Pattern.compile("([^\\s:][^:]{0,60}):(?=\\s|$)");

    /** No small first letters: "Do not close: 142" is a sentence. */
    private static final Pattern NAME = Pattern.compile("[^\\p{Ll}\\s]\\S*( [^\\p{Ll}\\s]\\S*){0,4}");

    private WebVtt() {}

    /** @throws IllegalArgumentException for a file that is not WebVTT, or in which nobody says anything */
    static String transcript(String vtt) {
        if (!vtt.startsWith(HEADER)) {
            throw new IllegalArgumentException("It does not begin with " + HEADER + ", so it is not a VTT transcript");
        }
        var transcript = new StringBuilder();
        String lastSpeaker = null;
        for (var said : cues(vtt).stream().flatMap(cue -> speech(cue).stream()).toList()) {
            var isSameSpeaker = said.speaker() != null && said.speaker().equals(lastSpeaker);
            // Both start a cue every few words. Joined, a sentence can be quoted whole.
            if (isSameSpeaker && (said.isTagged() || NAME.matcher(lastSpeaker).matches())) {
                transcript.append(' ').append(said.words());
            } else {
                transcript
                        .append(transcript.isEmpty() ? "" : "\n")
                        .append(said.speaker() == null ? "" : said.speaker() + ": ")
                        .append(said.words());
            }
            lastSpeaker = said.speaker();
        }
        if (transcript.isEmpty()) {
            throw new IllegalArgumentException("No speech was found in it");
        }
        return transcript.toString();
    }

    /**
     * The lines of each cue. Everything from one cue's times to the next's is kept, although an empty line
     * should end a cue: an exporter that breaks that rule would otherwise lose what somebody said. Left out
     * are comments, and what looks like the next cue's name: the number that is next, or an ID with a digit and a
     * slash or hyphen in it.
     */
    private static List<List<String>> cues(String vtt) {
        var cues = new ArrayList<List<String>>();
        var inComment = false;
        var startsBlock = false;
        var mayBeCueName = false;
        Integer firstNumber = null;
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
            if (cues.isEmpty() && line.matches("\\d{1,8}")) {
                firstNumber = Integer.valueOf(line);
            }
            mayBeCueName = !inComment
                    && (startsBlock && CUE_NAME.matcher(line).matches()
                            || firstNumber != null && line.equals(String.valueOf(firstNumber + cues.size())));
            startsBlock = line.isBlank();
        }
        return cues;
    }

    /**
     * @param speaker  {@code null} if the file does not say
     * @param isTagged whether the file says so in a voice tag, and not only with a colon
     */
    private record Said(String speaker, boolean isTagged, String words) {}

    private static List<Said> speech(List<String> cue) {
        var speech = new ArrayList<Said>();
        for (var part : String.join("\n", cue).split("(?=<v[. \t])|</v>")) {
            var voice = VOICE.matcher(part);
            if (voice.lookingAt()) {
                // Its line breaks are only layout.
                add(speech, plain(voice.group(1)), true, plain(part).replace('\n', ' '));
                continue;
            }
            String speaker = null;
            var words = new StringBuilder();
            for (var line : plain(part).split("\n[ \t]*")) {
                var named = SPEAKER.matcher(line);
                if (named.lookingAt()) {
                    add(speech, speaker, false, words.toString());
                    speaker = named.group(1);
                    words = new StringBuilder(line.substring(named.end()));
                } else {
                    words.append(' ').append(line);
                }
            }
            add(speech, speaker, false, words.toString());
        }
        return speech;
    }

    private static void add(List<Said> speech, String speaker, boolean isTagged, String words) {
        if (!words.isBlank()) {
            speech.add(new Said(speaker, isTagged, words.strip()));
        } else if (speaker != null && !isTagged) {
            // Nothing follows it, so it was not a name.
            speech.add(new Said(null, false, speaker + ":"));
        }
    }

    /** Without tags and escapes, and without the marks that only say which way text runs. */
    private static String plain(String text) {
        return HtmlUtils.htmlUnescape(TAG.matcher(text).replaceAll(""))
                .replace('\u00A0', ' ')
                .replaceAll("[\u200E\u200F\u202A-\u202E\u2066-\u2069]", "")
                .strip();
    }
}
