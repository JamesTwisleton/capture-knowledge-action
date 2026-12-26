package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.cka.core.ActionType;
import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.CapturedContent;
import com.cka.core.Decider;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.capture.SqlCapturedItems;
import com.cka.provider.capture.UnstoredCapture;
import com.cka.provider.knowledge.KnowledgeProvider;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The application starts here on a database and a vault that were in use before pipelines had IDs,
 * so its own startup does the upgrade.
 */
@SpringBootTest(properties = {"cka.provider.eventbus=none", "cka.provider.knowledge=markdown-vault"})
@DisplayName("What was recorded before pipelines had IDs belongs to the first one, and two do not mix (T30)")
class PipelineIdTest {

    private static final UUID CHAIN = UUID.fromString("0193f0c2-0000-7000-8000-000000000001");
    private static final Instant DECIDED = Instant.parse("2026-11-08T14:32:05Z");

    @Autowired
    private AuditStore audit;

    @Autowired
    private CapturedItems captured;

    private KnowledgeProvider vault;

    @Autowired
    void theConfiguredVault(PipelineProviders providers) {
        vault = providers.current("default").knowledge();
    }

    @Autowired
    private JdbcOperations jdbc;

    private static Path vaultFolder;

    @DynamicPropertySource
    static void aDatabaseAndVaultAlreadyInUse(DynamicPropertyRegistry registry) throws Exception {
        var folder = Files.createTempDirectory("cka-pipeline-id-test");
        var url = "jdbc:sqlite:" + folder.resolve("cka.db");
        Flyway.configure()
                .dataSource(url, null, null)
                .locations("classpath:db/migration")
                .target("5")
                .load()
                .migrate();
        try (var connection = DriverManager.getConnection(url);
                var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO captured_item (title, captured_at, stored_at)"
                    + " VALUES ('Stored', 1000, 2000), ('Never stored', 3000, NULL)");
            statement.executeUpdate("INSERT INTO audit_entry (chain_id, step, recorded_at, detail, action_type,"
                    + " provider, model, confidence, threshold, decider_kind, decider_name)"
                    + " VALUES ('" + CHAIN + "', 'ACTION_ACCEPTED', " + DECIDED.toEpochMilli() + ", 'Accepted',"
                    + " 'CLOSE', 'jev', 'typesafe-1', 0.81, 0.9, 'HUMAN', 'james')");
        }
        vaultFolder = Files.createDirectory(folder.resolve("vault"));
        Files.writeString(vaultFolder.resolve("Stored.md"), "---\ntitle: \"Stored\"\n---\n\nBody.");
        registry.add("spring.datasource.url", () -> url);
        registry.add("cka.vault.path", vaultFolder::toString);
    }

    @Test
    @DisplayName("Rows and notes from before read back whole, as the first pipeline's")
    void whatWasRecordedBeforeIsTheFirstPipelines() {
        var decision = AuditEntry.builder()
                .pipelineId("default")
                .chainId(CHAIN)
                .step(AuditStep.ACTION_ACCEPTED)
                .recordedAt(DECIDED)
                .detail("Accepted")
                .actionType(ActionType.CLOSE)
                .producedBy(
                        Provenance.builder().provider("jev").model("typesafe-1").build())
                .confidence(0.81)
                .threshold(0.9)
                .decider(Decider.human("james"))
                .build();
        assertThat(audit.chain(CHAIN)).containsExactly(decision);
        assertThat(audit.decisions("default", ActionType.CLOSE, Instant.EPOCH)).containsExactly(decision);

        assertThat(List.of("Stored", "Never stored")).allMatch(captured::alreadyCaptured);
        // The times themselves, because the other test would confirm a meeting that had lost its own.
        assertThat(jdbc.queryForMap("SELECT captured_at, stored_at FROM captured_item WHERE title = 'Stored'"))
                .hasToString("{captured_at=1000, stored_at=2000}");
        assertThat(captured.unstored())
                .contains(new UnstoredCapture("Never stored", "Never stored", Instant.ofEpochMilli(3000)));
        assertThat(vault.read("default", "Stored.md", "Stored")).contains("Body.\n");
    }

    @Test
    @DisplayName("Deleting one pipeline's note asks for its meeting again, and leaves the other's alone")
    void deletingOnePipelinesNoteLeavesTheOthersAlone() throws Exception {
        var others = new SqlCapturedItems("team-b", jdbc, Clock.systemUTC());
        var ours = noteOf("default", captured);
        noteOf("team-b", others);
        var ourCheck = new RecaptureDeletedNotes(
                "default",
                captured,
                _ -> new ProviderSet(mock(ContentListener.class), null, vault, null, null, null),
                Duration.ofMinutes(1));
        var theirCheck = new RecaptureDeletedNotes(
                "team-b",
                others,
                _ -> new ProviderSet(mock(ContentListener.class), null, vault, null, null, null),
                Duration.ofMinutes(1));

        Files.delete(Path.of(URI.create(ours.location())));
        // A note has to be missing twice before it counts as deleted.
        for (var time = 1; time <= 2; time++) {
            ourCheck.reconcileOnce();
            theirCheck.reconcileOnce();
        }

        assertThat(captured.alreadyCaptured("Stand-up")).isFalse();
        assertThat(others.alreadyCaptured("Stand-up")).isTrue();
    }

    /** Captures and stores a meeting both pipelines have, and says where its note is. */
    private PageReference noteOf(String pipelineId, CapturedItems items) {
        items.remember("Stand-up", "Stand-up");
        var page = vault.store(
                pipelineId,
                CapturedContent.builder()
                        .sourceUri("memory://stand-up")
                        .title("Stand-up")
                        .contentType("Stand-up")
                        .transcript("Tom: hello.")
                        .build(),
                Summary.builder()
                        .text("Hello.")
                        .producedBy(Provenance.builder()
                                .provider("test")
                                .model("test")
                                .build())
                        .promptVersion(1)
                        .build());
        items.confirmStored("Stand-up", page);
        return page;
    }
}
