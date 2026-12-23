package com.cka.evals;

import com.cka.core.WorkItem;
import com.cka.provider.decision.QuestionDecisionProvider;
import com.cka.provider.decision.questions.Answers;
import com.cka.provider.decision.questions.QuestionProvider;
import com.cka.provider.llm.LlmProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.core.env.PropertiesPropertySource;

/**
 * The questions CKA asks, put by CKA's own code to the model CKA would ask. <strong>Every score is a
 * paid call.</strong> No wording is here, and none may be: it was written by somebody who had not
 * seen the answers, and that is what makes the result fair.
 */
final class ProductionQuestions implements Contender {

    /** In dollars per million tokens. */
    private record Price(double in, double out) {}

    /** List prices on 23 December 2026. Jev's is halved until the end of that year. */
    private static final Map<String, Price> PRICES =
            Map.of("jev-1.16.0", new Price(0.042, 0), "claude-sonnet-5", new Price(2, 10));

    private static final Path DECISION = Path.of("src/main/java/com/cka/provider/decision");

    private final String name;
    private final String model;
    private final String wording;
    private final Price price;
    private final QuestionDecisionProvider decisions;
    private Answers latest;

    ProductionQuestions(String name, String model, String wording, QuestionProvider questions) {
        this.name = name;
        this.model = model;
        this.wording = wording;
        this.price = PRICES.get(model);
        if (price == null) {
            throw new IllegalArgumentException("Add the price of \"" + model + "\" to ProductionQuestions first");
        }
        this.decisions = new QuestionDecisionProvider((state, asked) -> latest = questions.answer(state, asked));
    }

    /** @param settings what a test changes, such as {@code --cka.jev.url=http://localhost:1234} */
    static ProductionQuestions jev(Path env, String... settings) throws IOException {
        return create("Jev", "cka.jev.model", "JevQuestionProvider", env, "jev", settings);
    }

    static ProductionQuestions llm(Path env) throws IOException {
        return create("LLM fallback", "cka.llm.model", "LlmQuestionProvider", env, "langchain4j");
    }

    /** Wired by Spring from the shipped settings, as the application is. What {@code env} says comes first. */
    private static ProductionQuestions create(
            String name, String model, String asker, Path env, String provider, String... settings) throws IOException {
        if (!Files.exists(env)) {
            throw new IllegalStateException("No keys: copy app/.env.example to app/.env and fill in " + name + "'s");
        }
        var keys = new Properties();
        try (var file = Files.newBufferedReader(env)) {
            keys.load(file);
        }
        var context = new SpringApplicationBuilder(Providers.class)
                .web(WebApplicationType.NONE)
                .initializers(it -> it.getEnvironment()
                        .getPropertySources()
                        .addFirst(new PropertiesPropertySource("app/.env", keys)))
                .lazyInitialization(true) // so that only what answers questions is built
                .run(Stream.concat(
                                Stream.of("--cka.provider.decision=" + provider, "--cka.provider.llm=" + provider),
                                Stream.of(settings))
                        .toArray(String[]::new));
        return new ProductionQuestions(
                name,
                context.getEnvironment().getRequiredProperty(model),
                wording(DECISION, asker),
                context.getBean(QuestionProvider.class));
    }

    /** Changes with any edit to the two files that decide what a model reads. */
    static String wording(Path decision, String asker) throws IOException {
        var code = Files.readString(decision.resolve("QuestionDecisionProvider.java"))
                + Files.readString(decision.resolve("questions/" + asker + ".java"));
        return Key.sha256(code.getBytes(StandardCharsets.UTF_8)).substring(0, 8);
    }

    /** Not a {@code @Configuration}, or the application's own tests would find it and start it. */
    @ComponentScan(basePackageClasses = {QuestionProvider.class, LlmProvider.class})
    private static class Providers {}

    @Override
    public String name() {
        return name;
    }

    @Override
    public String version() {
        return model + "-" + wording;
    }

    @Override
    public boolean calibrated() {
        return true;
    }

    @Override
    public Scores score(String passage, List<WorkItem> tickets) {
        var scores = decisions.scoreMentions(passage, tickets);
        // A vendor may add a date to the name. Anything else is another model's result under this one's name.
        var answeredBy = latest.answeredBy().model();
        if (!answeredBy.equals(model) && !answeredBy.matches(Pattern.quote(model) + "-\\d{8}")) {
            throw new IllegalStateException("Asked " + model + ", but was answered by " + answeredBy);
        }
        return new Scores(scores.byWorkItemId(), scores.notListed(), cost());
    }

    /** Not a number, rather than nothing, if the vendor did not say what it counted. */
    private double cost() {
        return latest.inputTokens() == null || latest.outputTokens() == null
                ? Double.NaN
                : (latest.inputTokens() * price.in() + latest.outputTokens() * price.out()) / 1e6;
    }
}
