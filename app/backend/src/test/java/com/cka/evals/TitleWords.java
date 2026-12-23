package com.cka.evals;

import com.cka.core.WorkItem;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The second floor: how much of a ticket's title the passage says, counting rare words for more.
 *
 * <p>This is BM25, the usual search-engine formula, divided by the best score the title could get.
 * Words hardly ever repeat in a title, so everything but the rarity of each word cancels out.
 */
final class TitleWords implements Contender {

    /** Chosen on the tuning half: the best balance of precision and recall, and 90% precision. */
    static final double MAYBE = 0.3;

    static final double SURE = 0.5;

    private static final Pattern WORD = Pattern.compile("[a-z]{3,}");

    @Override
    public String name() {
        return "Title words, no AI (baseline)";
    }

    @Override
    public String version() {
        return "1";
    }

    @Override
    public boolean calibrated() {
        return false;
    }

    @Override
    public Scores score(String passage, List<WorkItem> tickets) {
        var levels = shares(passage, tickets).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, share -> level(share.getValue())));
        return new Scores(levels, 0, 0);
    }

    /** By ticket id, the share of its title that the passage says. */
    static Map<String, Double> shares(String passage, List<WorkItem> tickets) {
        var titles = tickets.stream().collect(Collectors.toMap(WorkItem::id, ticket -> words(ticket.title())));
        var titlesWith = new HashMap<String, Integer>();
        titles.values().forEach(title -> title.forEach(word -> titlesWith.merge(word, 1, Integer::sum)));
        var said = words(passage);
        return titles.entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey, title -> share(title.getValue(), said, titlesWith, titles.size())));
    }

    /** Each word weighs more the fewer titles it is in. */
    private static double share(Set<String> title, Set<String> said, Map<String, Integer> titlesWith, int titles) {
        double all = 0;
        double matched = 0;
        for (var word : title) {
            var in = titlesWith.get(word);
            var rarity = Math.log(1 + (titles - in + 0.5) / (in + 0.5));
            all += rarity;
            matched += said.contains(word) ? rarity : 0;
        }
        return matched / all;
    }

    private static double level(double share) {
        return share >= SURE ? 1 : share >= MAYBE ? 0.5 : 0;
    }

    /** Without a plural s, so that "refunds" finds "refund". */
    static Set<String> words(String text) {
        return WORD.matcher(text.toLowerCase())
                .results()
                .map(match -> match.group().replaceFirst("(?<=[a-z]{3})s$", ""))
                .collect(Collectors.toSet());
    }
}
