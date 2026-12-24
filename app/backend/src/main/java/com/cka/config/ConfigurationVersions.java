package com.cka.config;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    /** @param settings {@code PipelineSettings.values()}, so a secret's name and never the secret */
    record Version(int number, Instant madeAt, String madeBy, Map<String, String> settings) {}

    /** Newest first. */
    List<Version> all(String pipelineId) {
        return jdbc.query(
                "SELECT * FROM pipeline_configuration WHERE pipeline_id = ? ORDER BY version DESC",
                (row, n) -> new Version(
                        row.getInt("version"),
                        Instant.ofEpochMilli(row.getLong("made_at")),
                        row.getString("made_by"),
                        json.readValue(row.getString("settings"), SETTINGS)),
                pipelineId);
    }

    /** Adds a version if these are not the newest one's settings. The log names what changed, and no value. */
    void use(String pipelineId, Map<String, String> settings, String madeBy) {
        var newest = all(pipelineId).stream().findFirst();
        var before = newest.map(Version::settings).orElse(Map.of());
        if (before.equals(settings)) {
            return;
        }
        var number = newest.map(Version::number).orElse(0) + 1;
        jdbc.update(
                "INSERT INTO pipeline_configuration (pipeline_id, version, made_at, made_by, settings)"
                        + " VALUES (?, ?, ?, ?, ?)",
                pipelineId,
                number,
                clock.millis(),
                madeBy,
                json.writeValueAsString(settings));
        var changed = new TreeSet<>(settings.keySet());
        changed.removeIf(name -> settings.get(name).equals(before.get(name)));
        log.info(
                "Settings version {} is in use{}",
                number,
                number == 1 ? "" : ". Changed: " + String.join(", ", changed));
    }

    /**
     * Whether the tickets of an action recorded then are in the tracker that is in use now. One from before
     * there were versions counts as the first tracker's.
     */
    boolean sameTracker(String pipelineId, Instant then) {
        var versions = all(pipelineId);
        var newest = tracker(versions.getFirst());
        // With no tracker, or a misspelt one, nothing can have been proposed.
        var withOne = versions.stream()
                .filter(version ->
                        !List.of("none", "unknown").contains(version.settings().get("cka.provider.workitem")))
                .toList();
        return withOne.stream()
                .filter(version -> !version.madeAt().isAfter(then))
                .findFirst()
                .or(() -> withOne.reversed().stream().findFirst())
                .map(used -> tracker(used).equals(newest))
                .orElse(true);
    }

    /** Its own settings, whose names begin with the tracker's, so two trackers never have the same. */
    private static Map<String, String> tracker(Version version) {
        var own = "cka.workitem." + version.settings().get("cka.provider.workitem") + ".";
        return version.settings().entrySet().stream()
                .filter(setting -> setting.getKey().startsWith(own))
                // GitHub does not mind which case a repository is written in.
                .collect(Collectors.toMap(
                        Map.Entry::getKey, setting -> setting.getValue().toLowerCase(Locale.ROOT)));
    }
}
