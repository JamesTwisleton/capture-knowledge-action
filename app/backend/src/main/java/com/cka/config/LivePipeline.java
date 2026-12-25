package com.cka.config;

import com.cka.pipeline.MeetingRules;
import com.cka.provider.PipelineProviders;
import com.cka.provider.PipelineSettings;
import com.cka.provider.Provider;
import com.cka.provider.ProviderFactory;
import com.cka.provider.ProviderSet;
import com.cka.provider.UnknownProvider;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.workitem.WorkItemProvider;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The one pipeline's providers and the settings they were built from, which can change while CKA runs
 * (T25). An event takes the set once, so it finishes with the set it began with. An old set needs no
 * closing: only capture runs by itself, and that is stopped.
 */
@Slf4j
@Component
class LivePipeline implements PipelineProviders {

    private static final String ID = PipelineConfiguration.PIPELINE_ID;

    private final ConfigurationVersions versions;
    private final ObjectProvider<ProviderFactory<ContentListener>> capture;
    private final ObjectProvider<ProviderFactory<LlmProvider>> llm;
    private final ObjectProvider<ProviderFactory<KnowledgeProvider>> knowledge;
    private final ObjectProvider<ProviderFactory<DecisionProvider>> decision;
    private final ObjectProvider<ProviderFactory<WorkItemProvider>> workItems;

    /** What can be chosen for each capability, besides none. */
    private final Map<String, List<String>> names;

    private final PipelineSettings file;
    private volatile ProviderSet inUse;
    private Runnable beforeSaving = () -> {};
    private Runnable afterSaving = () -> {};

    LivePipeline(
            Environment installation,
            ConfigurationVersions versions,
            ObjectProvider<ProviderFactory<ContentListener>> capture,
            ObjectProvider<ProviderFactory<LlmProvider>> llm,
            ObjectProvider<ProviderFactory<KnowledgeProvider>> knowledge,
            ObjectProvider<ProviderFactory<DecisionProvider>> decision,
            ObjectProvider<ProviderFactory<WorkItemProvider>> workItems) {
        this.versions = versions;
        this.capture = capture;
        this.llm = llm;
        this.knowledge = knowledge;
        this.decision = decision;
        this.workItems = workItems;
        names = Map.of(
                "capture", names(capture),
                "llm", names(llm),
                "knowledge", names(knowledge),
                "decision", names(decision),
                "workitem", names(workItems));
        file = PipelineSettings.from(installation, names);
        inUse = build(versions.toStartWith(ID, file.values()));
        // Not before: with settings that build no provider, CKA does not start.
        versions.add(ID, inUse.settings().values(), file.values(), ConfigurationVersions.FROM_SETTINGS);
    }

    @Override
    public ProviderSet current(String pipelineId) {
        if (!pipelineId.equals(ID)) {
            throw new IllegalStateException("There is no pipeline called " + pipelineId);
        }
        return inUse;
    }

    @Override
    public synchronized void onEachChange(Runnable before, Runnable after) {
        before.run();
        beforeSaving = before;
        after.run();
        afterSaving = after;
    }

    /**
     * Builds what these settings describe, and leaves what is in use alone.
     *
     * @throws IllegalStateException saying what to set, if a provider cannot be built from them
     */
    ProviderSet build(Map<String, String> values) {
        var settings = file.with(values);
        MeetingRules.from(settings); // Fails now, and not for each meeting.
        return new ProviderSet(
                capture(settings),
                chosen(LlmProvider.class, "llm", llm, settings),
                chosen(KnowledgeProvider.class, "knowledge", knowledge, settings),
                chosen(DecisionProvider.class, "decision", decision, settings),
                chosen(WorkItemProvider.class, "workitem", workItems, settings),
                settings);
    }

    /**
     * The one in use unless its own settings change, because another would start waiting for each meeting's notes
     * from the beginning.
     */
    private ContentListener capture(PipelineSettings settings) {
        return inUse != null && ofCapture(settings).equals(ofCapture(inUse.settings()))
                ? inUse.capture()
                : chosen(ContentListener.class, "capture", capture, settings);
    }

    private static Map<String, String> ofCapture(PipelineSettings settings) {
        var own = new TreeMap<>(settings.values());
        own.keySet().removeIf(name -> !name.startsWith("cka.capture.") && !name.equals("cka.provider.capture"));
        return own;
    }

    /** The values this setting can have, or {@code null} if it does not choose a provider. */
    List<String> choices(String setting) {
        var known = names.get(setting.replace("cka.provider.", ""));
        return known == null
                ? null
                : Stream.concat(Stream.of("none"), known.stream()).toList();
    }

    /**
     * Uses these from now on, and records them as a new version. If anything fails, what was in use still is.
     *
     * @param madeBy who approved them
     * @param saving runs what it is given, which saves the version, together with whatever else has to be saved
     */
    synchronized void use(ProviderSet next, String madeBy, Consumer<Runnable> saving) {
        var before = inUse;
        inUse = next;
        try {
            beforeSaving.run();
            saving.accept(() -> versions.add(ID, next.settings().values(), file.values(), madeBy));
        } catch (RuntimeException | Error e) {
            inUse = before;
            try {
                beforeSaving.run();
            } catch (RuntimeException again) {
                e.addSuppressed(again);
            }
            throw e;
        }
        afterSaving.run();
    }

    private static <P extends Provider> List<String> names(ObjectProvider<ProviderFactory<P>> factories) {
        return factories.stream().map(ProviderFactory::name).sorted().toList();
    }

    /**
     * {@code null} for none. A provider that is known but cannot be built stops CKA from starting, or a change from
     * being made, because a missing credential is the likely reason and the person who left it out is there to read it.
     */
    private static <P extends Provider> P chosen(
            Class<P> type, String capability, ObjectProvider<ProviderFactory<P>> factories, PipelineSettings settings) {
        var name = settings.getProperty("cka.provider." + capability);
        if (ProviderFactory.isNone(name)) {
            return null;
        }
        return factories.stream()
                .filter(factory -> factory.name().equalsIgnoreCase(name))
                .findFirst()
                .map(factory -> factory.create().apply(settings))
                .orElseGet(() -> {
                    // Not what it does say: a key pasted on the wrong line would be in every log and failure.
                    var reason = "CKA_PROVIDER_" + capability.toUpperCase(Locale.ROOT)
                            + " names a provider that CKA does not have. It can be none, or one of: "
                            + String.join(", ", names(factories));
                    log.warn("Every meeting that reaches this step will fail: {}", reason);
                    return UnknownProvider.of(type, reason);
                });
    }
}
