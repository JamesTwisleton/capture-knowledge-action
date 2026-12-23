package com.cka.evals;

import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** One half of the set: its own ticket list, and its meetings cut into passages. No answers. */
record EvalSet(String half, List<WorkItem> tickets, List<Passage> passages) {

    static final Path FOLDER = Path.of("evals");
    static final String TUNING = "tuning";
    static final String HELD_OUT = "held-out";

    record Passage(String id, String meeting, String text) {}

    static EvalSet load(String half) {
        if (!half.equals(TUNING) && !half.equals(HELD_OUT)) {
            throw new IllegalArgumentException("No half called \"" + half + "\": say tuning or held-out");
        }
        var tickets = rows(FOLDER.resolve(half).resolve("tickets.tsv")).stream()
                .map(row -> WorkItem.builder()
                        .id(row[0])
                        .title(row[1])
                        .description(row[2].isEmpty() ? null : row[2]) // as GitHub sends an issue without one
                        .type(WorkItemType.TASK)
                        .providerTypeName("Issue")
                        .build())
                .toList();
        return new EvalSet(half, tickets, passages(FOLDER.resolve(half).resolve("meetings")));
    }

    Set<String> ticketIds() {
        return tickets.stream().map(WorkItem::id).collect(Collectors.toSet());
    }

    static List<String[]> rows(Path file) {
        try {
            return Files.readAllLines(file).stream()
                    .skip(1)
                    .map(line -> line.split("\t", -1))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<Passage> passages(Path meetings) {
        try (var files = Files.list(meetings)) {
            var passages = new ArrayList<Passage>();
            for (var file : files.sorted().toList()) {
                var meeting = file.getFileName().toString().replace(".md", "");
                var body = Files.readString(file).split("\n", 2)[1]; // the first line is the title
                var number = 1;
                for (var text : body.split("\n---\n")) {
                    passages.add(new Passage(meeting + "." + number++, meeting, text.strip()));
                }
            }
            return passages;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
