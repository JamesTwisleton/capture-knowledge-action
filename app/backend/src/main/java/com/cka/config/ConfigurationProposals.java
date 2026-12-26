package com.cka.config;

import static java.util.Map.entry;

import com.cka.core.Decider;
import com.cka.pipeline.AuditTrail;
import com.cka.pipeline.TriageService.Refused;
import com.cka.pipeline.TriageService.Refused.Why;
import com.cka.provider.ProviderHealth;
import com.cka.provider.ProviderSet;
import com.cka.provider.capture.CapturedItems;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Changing the pipeline's settings while CKA runs (T25): somebody proposes, a person approves, CKA checks every
 * connection but the note store, and only then uses them. Until that last step nothing has changed.
 */
@Slf4j
@RequiredArgsConstructor
public class ConfigurationProposals {

    private static final String ID = PipelineConfiguration.PIPELINE_ID;
    private static final TypeReference<Map<String, String>> CHANGES = new TypeReference<>() {};

    /** Letters and marks that Unicode has shown as nothing at all. */
    private static final String INVISIBLE =
            "\\u034F\\u115F\\u1160\\u17B4\\u17B5\\u180B-\\u180F\\u3164\\uFE00-\\uFE0F\\uFFA0\\x{E0100}-\\x{E01EF}";

    private static final String MODEL = "a model's name";
    private static final String SECONDS = "a number of seconds from 10 to 9999";

    /**
     * What can be proposed. Not here, on purpose: a secret; an address, which could be sent a key CKA holds; and where
     * notes are kept, which has one choice until T24 adds Confluence.
     */
    private static final Map<String, Allowed> ALLOWED = Map.ofEntries(
            entry("cka.provider.capture", new Allowed(".*", null)),
            entry(
                    "cka.capture.google-drive.folder-id",
                    new Allowed("[\\w-]{10,100}", "the last part of the folder's address in Google Drive")),
            entry("cka.provider.llm", new Allowed(".*", null)),
            entry("cka.provider.decision", new Allowed(".*", null)),
            entry("cka.provider.workitem", new Allowed(".*", null)),
            entry("cka.llm.model", new Allowed("[\\w.:-]{1,100}", MODEL)),
            entry("cka.llm.max-tokens", new Allowed("[1-9]\\d{3,5}", "a number from 1000 to 999999")),
            entry("cka.llm.timeout-seconds", new Allowed("[1-9]\\d{1,3}", SECONDS)),
            entry("cka.jev.model", new Allowed("[\\w.:-]{1,100}", MODEL)),
            entry("cka.jev.timeout-seconds", new Allowed("[1-9]\\d{1,3}", SECONDS)),
            entry(
                    "cka.workitem.github.repository",
                    new Allowed("(?!\\.\\.?/)[\\w.-]{1,100}/(?!\\.\\.?$)[\\w.-]{1,100}", "owner/name")),
            entry("cka.comment.include-excerpt", new Allowed("true|false", "true or false")),
            // Without the letters and marks that show as nothing, or a person approves more than they see.
            entry(
                    "cka.decision.trigger-phrase",
                    new Allowed(
                            "[\\p{L}\\p{M}\\p{N}\\p{P} &&[^" + INVISIBLE + "]]{0,100}",
                            "up to 100 letters, digits and punctuation, without symbols such as + or $")),
            entry("cka.decision.max-automatic-comments", new Allowed("\\d{1,4}", "a number from 0 to 9999")));

    /** From assistants, waiting for a person. More would only bury the one that matters. */
    private static final int MOST_WAITING = 5;

    private final LivePipeline pipeline;
    private final ConfigurationVersions versions;
    private final CapturedItems captured;
    private final JdbcOperations jdbc;
    private final JsonMapper json;
    /** {@code null} if CKA keeps no audit trail, and then nothing can be approved. */
    private final AuditTrail audit;

    private final Clock clock;
    private final TransactionOperations transaction;
    /** Runs one approval at a time. */
    private final ExecutorService worker;
    /** For all the connections together. */
    private final Duration limit;

    /** How many are really being checked, whatever the database says. */
    private int checking;

    /** @param expected in words, or {@code null} for a choice, whose refusal lists what there is to choose from */
    private record Allowed(String pattern, String expected) {}

    /** SWITCHED means that CKA did go over to it, and perhaps to another since. */
    public enum State {
        PROPOSED,
        CHECKING,
        SWITCHED,
        FAILED,
        DISCARDED
    }

    /** @param settings by name, and in that order */
    public record InUse(int version, Instant since, String approvedBy, List<Setting> settings) {}

    /**
     * @param value   {@code null} for a secret
     * @param isSet   whether it has a value, which is all CKA says about a secret
     * @param choices the values it can have, or {@code null} if it is not a choice
     */
    public record Setting(
            String name, String value, boolean secret, boolean isSet, boolean canBeProposed, List<String> choices) {}

    /**
     * @param outOfDate whether the settings in use have changed since, so that it can no longer be approved
     * @param decidedBy who approved or discarded it
     * @param reason    why it failed
     */
    public record Proposal(
            long id,
            State state,
            List<Change> changes,
            boolean outOfDate,
            String proposedBy,
            Instant proposedAt,
            String decidedBy,
            Instant decidedAt,
            String reason) {}

    /** @param from {@code null} if it had no value */
    public record Change(String setting, String from, String to) {}

    /** What was being checked when CKA stopped, or when the database could not be written, was not switched to. */
    void failInterrupted() {
        jdbc.update(
                "UPDATE configuration_proposal SET state = 'FAILED', reason = 'CKA was cut off while it was checking'"
                        + " WHERE state = 'CHECKING'");
    }

    void stop() {
        worker.shutdownNow();
    }

    public InUse inUse() {
        var newest = versions.newest(ID).orElseThrow();
        var settings = pipeline.current(ID).settings();
        return new InUse(
                newest.number(),
                newest.madeAt(),
                newest.madeBy(),
                newest.settings().entrySet().stream()
                        .map(setting -> {
                            var name = setting.getKey();
                            var secret = settings.isSecret(name);
                            return new Setting(
                                    name,
                                    secret ? null : setting.getValue(),
                                    secret,
                                    !(secret ? settings.getProperty(name, "") : setting.getValue()).isBlank(),
                                    ALLOWED.get(name) != null,
                                    ALLOWED.get(name) == null ? null : pipeline.choices(name));
                        })
                        .toList());
    }

    /** What a setting has to look like, in words, or {@code null} if there are choices instead. */
    public static String expected(String setting) {
        return ALLOWED.get(setting).expected();
    }

    /**
     * Changes nothing, so an assistant may call it.
     *
     * @param changes the new value of each setting that should change, by the setting's name
     */
    public synchronized Proposal propose(Map<String, String> changes, Decider by) {
        if (by.isAssistant() && waitingFrom(by) >= MOST_WAITING) {
            throw new Refused(
                    Why.CONFLICT,
                    MOST_WAITING
                            + " proposals from assistants wait for a person already. Discard one that is not needed");
        }
        var newest = versions.newest(ID).orElseThrow();
        var checked = new TreeMap<String, String>();
        changes.forEach((name, value) -> {
            var valid = valid(name, value);
            if (!valid.equals(newest.settings().get(name))) {
                checked.put(name, valid);
            }
        });
        if (checked.isEmpty()) {
            throw new Refused(Why.INVALID, "That changes nothing: CKA uses these settings already");
        }
        try {
            pipeline.build(with(newest.settings(), checked));
        } catch (IllegalStateException e) {
            throw new Refused(
                    Why.INVALID,
                    "CKA could not work with these settings. " + e.getMessage(),
                    // The message can name a file, and an assistant's answer leaves this machine.
                    "CKA could not work with these settings. Perhaps a key is not set, or a setting they need is"
                            + " missing: get_settings lists both. If a person proposes the same in CKA, it says why");
        }
        var id = jdbc.queryForObject(
                "INSERT INTO configuration_proposal (pipeline_id, based_on, changes, proposed_by, proposed_at, state)"
                        + " VALUES (?, ?, ?, ?, ?, 'PROPOSED') RETURNING id",
                Long.class,
                ID,
                newest.number(),
                json.writeValueAsString(checked),
                by.inWords(),
                clock.millis());
        return find(id);
    }

    private int waitingFrom(Decider by) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM configuration_proposal"
                        + " WHERE pipeline_id = ? AND state = 'PROPOSED' AND proposed_by = ?",
                Integer.class,
                ID,
                by.inWords());
    }

    /** The refusals name the setting and never repeat the value, which may be a key on the wrong line. */
    private String valid(String name, String value) {
        var allowed = ALLOWED.get(name);
        if (allowed == null) {
            throw new Refused(
                    Why.INVALID,
                    "That includes a setting that cannot be proposed. These can: "
                            + String.join(
                                    ", ", ALLOWED.keySet().stream().sorted().toList()));
        }
        var choices = pipeline.choices(name);
        var stripped = value == null ? null : value.strip();
        var chosen = stripped == null || choices == null
                ? stripped
                : choices.stream()
                        .filter(stripped::equalsIgnoreCase)
                        .findFirst()
                        .orElse(null);
        if (chosen == null || !chosen.matches(allowed.pattern())) {
            throw new Refused(
                    Why.INVALID,
                    name + " has to be "
                            + (choices == null ? allowed.expected() : "one of: " + String.join(", ", choices)));
        }
        if (pipeline.current(ID).settings().looksLikeAKey(chosen)) {
            throw new Refused(Why.INVALID, name + " holds what looks like a key, which may not be proposed");
        }
        return chosen;
    }

    /** Newest first. */
    public List<Proposal> newest(int limit) {
        return select("pipeline_id = ? ORDER BY id DESC LIMIT ?", ID, limit);
    }

    public Proposal find(long id) {
        return select("pipeline_id = ? AND id = ?", ID, id).stream()
                .findFirst()
                .orElseThrow(() -> new Refused(Why.UNKNOWN, "There is no proposal " + id));
    }

    /**
     * Starts checking the connections, and switches if they all answer. {@link #find} says how it went. One that
     * failed can be approved again, once whatever was wrong has been put right.
     *
     * @param person       never an assistant: this is the one step it must not take
     * @param includeOlder whether to capture what is in a new folder already, which costs a summary each
     */
    public synchronized Proposal approve(long id, String person, boolean includeOlder) {
        if (audit == null) {
            throw new Refused(Why.NOT_CONFIGURED, "CKA keeps no audit trail, so it cannot record who approved this");
        }
        if (checking == 0) {
            failInterrupted(); // Or one whose end could not be saved would block every other until a restart.
        }
        // One at a time, or two could each be based on the version the other replaces.
        var claimed = jdbc.update("""
                UPDATE configuration_proposal SET state = 'CHECKING', decided_by = ?, decided_at = ?, reason = NULL
                WHERE pipeline_id = ? AND id = ? AND state IN ('PROPOSED', 'FAILED')
                    AND based_on = (SELECT max(version) FROM pipeline_configuration
                        WHERE pipeline_id = configuration_proposal.pipeline_id)
                    AND NOT EXISTS (SELECT 1 FROM configuration_proposal other
                        WHERE other.pipeline_id = configuration_proposal.pipeline_id AND other.state = 'CHECKING')""", person, clock.millis(), ID, id);
        var proposal = find(id);
        if (claimed == 0) {
            throw new Refused(
                    Why.CONFLICT,
                    switch (proposal.state()) {
                        case PROPOSED, FAILED ->
                            proposal.outOfDate()
                                    ? "The settings have changed since this was proposed. Propose it again"
                                    : "CKA is checking another proposal. Wait until it has finished";
                        case CHECKING -> "CKA is checking this one already";
                        case SWITCHED -> "This was approved already";
                        case DISCARDED -> "This was discarded. Propose it again";
                    });
        }
        checking++;
        worker.execute(() -> {
            try {
                checkAndSwitch(proposal, person, includeOlder);
            } finally {
                finished();
            }
        });
        return proposal;
    }

    private synchronized void finished() {
        checking--;
    }

    /** Withdraws one that is not in use. An assistant may, if an assistant for the same person proposed it. */
    public Proposal discard(long id, Decider by) {
        if (by.isAssistant() && !by.inWords().equals(find(id).proposedBy())) {
            throw new Refused(Why.NEEDS_A_PERSON, "Only a person can discard this proposal, on CKA's settings page");
        }
        var discarded = jdbc.update(
                "UPDATE configuration_proposal SET state = 'DISCARDED', decided_by = ?, decided_at = ?"
                        + " WHERE pipeline_id = ? AND id = ? AND state IN ('PROPOSED', 'FAILED')",
                by.inWords(),
                clock.millis(),
                ID,
                id);
        var proposal = find(id);
        if (discarded == 0 && proposal.state() != State.DISCARDED) {
            throw new Refused(
                    Why.CONFLICT,
                    proposal.state() == State.SWITCHED
                            ? "This was approved already. To go back, propose the old settings"
                            : "CKA is checking this one. Wait until it has finished");
        }
        return proposal;
    }

    /**
     * How many recordings a new folder holds already, which CKA only captures if whoever approves this asks for it.
     * Asks the folder, so only a person may call it.
     *
     * @return 0 if the proposal changes nothing about capture
     */
    public int olderRecordings(long id) {
        try {
            return older(withChangesOf(find(id))).size();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Refused(Why.CONFLICT, "CKA is stopping");
        }
    }

    /** The titles by source ID. */
    private Map<String, String> older(ProviderSet next) throws InterruptedException {
        if (next.capture() == null || next.capture() == pipeline.current(ID).capture()) {
            return Map.of();
        }
        var listing = new FutureTask<>(next.capture()::notCaptured);
        Thread.ofPlatform().daemon().name("older-recordings").start(listing);
        try {
            return listing.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw new Refused(Why.CONFLICT, "The folder did not answer in " + limit.toSeconds() + " seconds");
        } catch (ExecutionException e) {
            throw new Refused(Why.CONFLICT, "The folder cannot be read");
        }
    }

    private ProviderSet withChangesOf(Proposal proposal) {
        var changes = new TreeMap<String, String>();
        proposal.changes().forEach(change -> changes.put(change.setting(), change.to()));
        return pipeline.build(with(versions.newest(ID).orElseThrow().settings(), changes));
    }

    private void checkAndSwitch(Proposal proposal, String person, boolean includeOlder) {
        try {
            var next = withChangesOf(proposal);
            var problems = problems(next);
            if (!problems.isEmpty()) {
                fail(proposal.id(), String.join(". ", problems));
                return;
            }
            // Listed before the switch: whatever arrives from here on is new.
            Map<String, String> older;
            try {
                older = older(next);
            } catch (Refused e) {
                fail(proposal.id(), "capture: " + e.getMessage());
                return;
            }
            pipeline.use(
                    next,
                    person,
                    saveVersion -> transaction.executeWithoutResult(_ -> {
                        saveVersion.run();
                        var saved = jdbc.update(
                                "UPDATE configuration_proposal SET state = 'SWITCHED' WHERE id = ? AND state = 'CHECKING'",
                                proposal.id());
                        if (saved == 0) { // The demo was reset meanwhile.
                            throw new IllegalStateException("There is no such proposal any more");
                        }
                        if (includeOlder) {
                            captured.include(older.keySet());
                        } else {
                            captured.skip(older);
                        }
                        audit.settingsChanged(
                                ID,
                                proposal.changes().stream().map(Change::setting).toList(),
                                proposal.proposedBy(),
                                person,
                                older.isEmpty()
                                        ? ""
                                        : older.size() + " older recordings were "
                                                + (includeOlder ? "included" : "skipped"));
                    }));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // CKA is stopping. The next start says so.
        } catch (Throwable e) { // An Error too, or it would say CHECKING for ever and block every other.
            // Without the message, which can come from any library and quote a key.
            log.warn(
                    "Could not switch to proposal {}: {}",
                    proposal.id(),
                    e.getClass().getName());
            fail(
                    proposal.id(),
                    "CKA could not switch to these settings: " + e.getClass().getSimpleName());
        }
    }

    private void fail(long id, String reason) {
        // Not one that was switched to: what follows the switch can go wrong too.
        jdbc.update(
                "UPDATE configuration_proposal SET state = 'FAILED', reason = ? WHERE id = ? AND state = 'CHECKING'",
                reason,
                id);
    }

    /** What is wrong with each connection that does not work. All are asked at once. */
    private List<String> problems(ProviderSet next) throws InterruptedException {
        var asked = new LinkedHashMap<String, FutureTask<ProviderHealth>>();
        var connections = next.byCapability();
        // No proposal changes it, and a new vault is only there from the first note on.
        connections.remove("knowledge");
        connections.forEach((capability, provider) -> {
            if (provider != null) {
                var check = new FutureTask<>(provider::checkHealth);
                asked.put(capability, check);
                Thread.ofPlatform().daemon().name("check-" + capability).start(check);
            }
        });
        var end = System.nanoTime() + limit.toNanos();
        var problems = new ArrayList<String>();
        for (var check : asked.entrySet()) {
            var health = answer(check.getValue(), end - System.nanoTime());
            if (!health.up()) {
                problems.add(check.getKey() + ": " + health.detail());
            }
        }
        return problems;
    }

    private ProviderHealth answer(FutureTask<ProviderHealth> check, long nanos) throws InterruptedException {
        try {
            return check.get(Math.max(0, nanos), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            return ProviderHealth.down("No answer in " + limit.toSeconds() + " seconds");
        } catch (ExecutionException e) {
            return ProviderHealth.down("The check failed", e.getCause());
        }
    }

    private static Map<String, String> with(Map<String, String> settings, Map<String, String> changes) {
        var all = new TreeMap<>(settings);
        all.putAll(changes);
        return all;
    }

    private List<Proposal> select(String where, Object... values) {
        var byNumber = new TreeMap<Integer, Map<String, String>>();
        versions.all(ID).forEach(version -> byNumber.put(version.number(), version.settings()));
        return jdbc.query(
                "SELECT * FROM configuration_proposal WHERE " + where, (row, _) -> proposal(row, byNumber), values);
    }

    private Proposal proposal(ResultSet row, TreeMap<Integer, Map<String, String>> versions) throws SQLException {
        var state = State.valueOf(row.getString("state"));
        var basedOn = row.getInt("based_on");
        var before = versions.get(basedOn);
        var decidedAt = row.getLong("decided_at");
        return new Proposal(
                row.getLong("id"),
                state,
                json.readValue(row.getString("changes"), CHANGES).entrySet().stream()
                        .map(change -> new Change(change.getKey(), before.get(change.getKey()), change.getValue()))
                        .toList(),
                (state == State.PROPOSED || state == State.FAILED) && basedOn != versions.lastKey(),
                row.getString("proposed_by"),
                Instant.ofEpochMilli(row.getLong("proposed_at")),
                row.getString("decided_by"),
                decidedAt == 0 ? null : Instant.ofEpochMilli(decidedAt),
                row.getString("reason"));
    }
}
