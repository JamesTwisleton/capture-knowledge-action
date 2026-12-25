package com.cka.config;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Every version of each pipeline's settings. The database refuses an UPDATE or a DELETE of one. */
@Slf4j
@Component
@RequiredArgsConstructor
class ConfigurationVersions {

    /** Who made a version that CKA found in its settings as it started. */
    static final String FROM_SETTINGS = "settings";

    private static final TypeReference<Map<String, String>> SETTINGS = new TypeReference<>() {};

    private final JdbcOperations jdbc;
    private final JsonMapper json;
    private final Clock clock;

    /**
     * @param settings {@code PipelineSettings.values()}, so a secret's name and never the secret
     * @param file     what the settings file said then, in the same form
     */
    record Version(int number, Instant madeAt, String madeBy, Map<String, String> settings, Map<String, String> file) {}

    /** Newest first. */
    List<Version> all(String pipelineId) {
        return jdbc.query(
                "SELECT * FROM pipeline_configuration WHERE pipeline_id = ? ORDER BY version DESC",
                (row, n) -> {
                    var settings = row.getString("settings");
                    var file = Objects.requireNonNullElse(row.getString("settings_file"), settings);
                    return new Version(
                            row.getInt("version"),
                            Instant.ofEpochMilli(row.getLong("made_at")),
                            row.getString("made_by"),
                            json.readValue(settings, SETTINGS),
                            json.readValue(file, SETTINGS));
                },
                pipelineId);
    }

    /**
     * What CKA should start with: the newest version, with whatever changed in the settings file since that
     * version was made. So a start keeps what a person approved, and a line changed in the file still counts.
     */
    Map<String, String> toStartWith(String pipelineId, Map<String, String> file) {
        return newest(pipelineId)
                .map(newest -> {
                    var settings = new TreeMap<>(newest.settings());
                    changed(newest.file(), file).forEach(name -> {
                        if (file.containsKey(name)) {
                            settings.put(name, file.get(name));
                        } else {
                            settings.remove(name);
                        }
                    });
                    return (Map<String, String>) settings;
                })
                .orElse(file);
    }

    /** Adds a version, unless the newest one says all of this. The log names what changed, and no value. */
    void add(String pipelineId, Map<String, String> settings, Map<String, String> file, String madeBy) {
        var newest = newest(pipelineId);
        var before = newest.map(Version::settings).orElse(Map.of());
        if (before.equals(settings) && newest.orElseThrow().file().equals(file)) {
            return;
        }
        var number = newest.map(Version::number).orElse(0) + 1;
        jdbc.update(
                "INSERT INTO pipeline_configuration (pipeline_id, version, made_at, made_by, settings, settings_file)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                pipelineId,
                number,
                clock.millis(),
                madeBy,
                json.writeValueAsString(settings),
                json.writeValueAsString(file));
        log.info(
                "Settings version {} is in use{}",
                number,
                number == 1 || before.equals(settings)
                        ? ""
                        : ". Changed: " + String.join(", ", changed(before, settings)));
    }

    /** The one in use. */
    Optional<Version> newest(String pipelineId) {
        return all(pipelineId).stream().findFirst();
    }

    /** The names of those added, removed or given another value. */
    static Set<String> changed(Map<String, String> before, Map<String, String> after) {
        var names = new TreeSet<>(before.keySet());
        names.addAll(after.keySet());
        names.removeIf(name -> Objects.equals(before.get(name), after.get(name)));
        return names;
    }

    /**
     * Whether the tickets of an action recorded then are in the tracker these settings name, for an action
     * from before each said so itself. One from before there were versions counts as the first tracker's.
     *
     * @param using what the request goes by, which during a change is not yet, or no longer, the newest version
     */
    boolean sameTracker(String pipelineId, Map<String, String> using, Instant then) {
        // With no tracker, or a misspelt one, nothing can have been proposed.
        var withOne = all(pipelineId).stream()
                .filter(version ->
                        !List.of("none", "unknown").contains(version.settings().get("cka.provider.workitem")))
                .toList();
        return withOne.stream()
                .filter(version -> !version.madeAt().isAfter(then))
                .findFirst()
                .or(() -> withOne.reversed().stream().findFirst())
                .map(used -> tracker(used.settings()).equals(tracker(using)))
                .orElse(true);
    }

    /** Its own settings, whose names begin with the tracker's, so two trackers never have the same. */
    private static Map<String, String> tracker(Map<String, String> settings) {
        var own = "cka.workitem." + settings.get("cka.provider.workitem") + ".";
        return settings.entrySet().stream()
                .filter(setting -> setting.getKey().startsWith(own))
                // GitHub does not mind which case a repository is written in.
                .collect(Collectors.toMap(
                        Map.Entry::getKey, setting -> setting.getValue().toLowerCase(Locale.ROOT)));
    }
}
