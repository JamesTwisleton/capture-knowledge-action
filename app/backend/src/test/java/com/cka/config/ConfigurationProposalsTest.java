package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.config.ConfigurationProposals.State;
import com.cka.core.Decider;
import com.cka.pipeline.AuditTrail;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.ProviderHealth;
import com.cka.provider.ProviderSet;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.capture.SqlCapturedItems;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.TestSettings;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** What ConfigurationControllerTest cannot arrange: connections that hang or break, and CKA stopping halfway. */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Nothing that goes wrong while switching leaves CKA with other settings than it says (T25)")
class ConfigurationProposalsTest {

    private static final String MODEL = "cka.llm.model";

    @TempDir
    private Path directory;

    private final LivePipeline pipeline = mock(LivePipeline.class);
    private final AuditTrail audit = mock(AuditTrail.class);
    private final CapturedItems captured = mock(CapturedItems.class);
    private final ContentListener folder = mock(ContentListener.class);
    private final LlmProvider llm = mock(LlmProvider.class);
    private final WorkItemProvider tracker = mock(WorkItemProvider.class);
    private final DecisionProvider decision = mock(DecisionProvider.class);
    private final ArrayDeque<Runnable> waiting = new ArrayDeque<>();

    private ProviderSet inUse;
    private JdbcTemplate jdbc;
    private ConfigurationVersions versions;
    private ConfigurationProposals proposals;

    @BeforeEach
    void versionOne() {
        var database = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("cka.db"));
        Flyway.configure().dataSource(database).load().migrate();
        jdbc = new JdbcTemplate(database);
        versions = new ConfigurationVersions(jdbc, new JsonMapper(), Clock.systemUTC());
        versions.add("default", Map.of(MODEL, "old"), Map.of(MODEL, "old"), "settings");
        proposals = proposals(audit, Duration.ofSeconds(20));

        for (var provider : List.of(folder, llm, decision, tracker)) {
            when(provider.checkHealth()).thenReturn(ProviderHealth.up("fine"));
        }
        var set = new ProviderSet(folder, llm, null, decision, tracker, TestSettings.rules(10, false));
        inUse = set;
        when(pipeline.current("default")).thenAnswer(_ -> inUse);
        when(pipeline.build(any())).thenReturn(set);
        when(pipeline.choices(any())).thenReturn(null);
        doAnswer(call -> {
                    // As the real one does: the new providers are in use before the change is saved.
                    inUse = call.getArgument(0);
                    call.<Consumer<Runnable>>getArgument(2)
                            .accept(() -> versions.add("default", Map.of(MODEL, "new"), Map.of(), call.getArgument(1)));
                    return null;
                })
                .when(pipeline)
                .use(any(), any(), any());
    }

    private ConfigurationProposals proposals(AuditTrail audit, Duration limit) {
        var worker = mock(ExecutorService.class);
        doAnswer(call -> waiting.add(call.getArgument(0))).when(worker).execute(any());
        return new ConfigurationProposals(
                pipeline,
                versions,
                captured,
                jdbc,
                new JsonMapper(),
                audit,
                Clock.systemUTC(),
                new TransactionTemplate(new JdbcTransactionManager(jdbc.getDataSource())),
                worker,
                limit);
    }

    private long proposed(String model) {
        return proposals.propose(Map.of(MODEL, model), Decider.human("Pat")).id();
    }

    private void approved() {
        proposals.approve(proposed("new"), "Sam", 0);
        waiting.remove().run();
    }

    /** Whatever is proposed next goes to this folder. */
    private ContentListener anotherFolder(String... titles) {
        var another = mock(ContentListener.class);
        when(another.checkHealth()).thenReturn(ProviderHealth.up("fine"));
        when(another.notCaptured()).thenReturn(Stream.of(titles).collect(Collectors.toMap("drive:"::concat, t -> t)));
        when(pipeline.build(any()))
                .thenReturn(new ProviderSet(another, llm, null, decision, tracker, TestSettings.rules(10, false)));
        return another;
    }

    @Test
    @DisplayName("What a new folder holds already is skipped, unless the person who approves asks for it")
    void olderRecordings() {
        anotherFolder("Retro", "Planning");
        var id = proposed("new");
        assertThat(proposals.olderRecordings(id)).isEqualTo(2);
        verify(captured, never()).skip(any());

        proposals.approve(id, "Sam", 0);
        waiting.remove().run();
        verify(captured).skip(Map.of("drive:Retro", "Retro", "drive:Planning", "Planning"));
        verify(audit).settingsChanged(any(), any(), any(), eq("Sam"), eq("2 older recordings were skipped"));
        verify(captured, never()).include(any());

        Mockito.clearInvocations(captured);
        anotherFolder("Retro", "Planning");
        proposals.approve(proposed("newer"), "Sam", 2);
        waiting.remove().run();
        verify(captured).include(Set.of("drive:Retro", "drive:Planning"));
        verify(audit).settingsChanged(any(), any(), any(), eq("Sam"), eq("2 older recordings were included"));
        verify(captured, never()).skip(any());
    }

    @Test
    @DisplayName("If more older recordings are there than the person was shown, CKA does not switch")
    void moreThanWereShown() {
        anotherFolder("Retro", "Planning", "Demo");
        proposals.approve(proposed("new"), "Sam", 2);
        waiting.remove().run();

        assertThat(proposals.find(1).state()).isEqualTo(State.FAILED);
        assertThat(proposals.find(1).reason())
                .isEqualTo("The folder holds 3 older recordings now, and 2 were approved");
        verify(pipeline, never()).use(any(), any(), any());
    }

    @Test
    @DisplayName("If the change cannot be saved, no recording is left marked as skipped")
    void notSkippedByAFailedChange() {
        var real = new SqlCapturedItems("default", jdbc, Clock.systemUTC());
        doAnswer(call -> {
                    real.skip(call.getArgument(0));
                    return null;
                })
                .when(captured)
                .skip(any());
        doThrow(new IllegalStateException("The disk is full"))
                .when(audit)
                .settingsChanged(any(), any(), any(), any(), any());
        anotherFolder("Retro");
        approved();

        assertThat(proposals.find(1).state()).isEqualTo(State.FAILED);
        verify(captured).skip(any());
        assertThat(real.isSkipped("drive:Retro")).isFalse();
    }

    @Test
    @DisplayName("A folder that stays the same is not listed, and nothing in it is skipped")
    void theSameFolder() {
        assertThat(proposals.olderRecordings(proposed("new"))).isZero();
        proposals.approve(1, "Sam", 0);
        waiting.remove().run();

        assertThat(proposals.find(1).state()).isEqualTo(State.SWITCHED);
        verify(folder, never()).notCaptured();
        verify(captured).skip(Map.of());
    }

    @Test
    @DisplayName("If CKA cannot see what a new folder holds, it does not switch")
    void aFolderThatCannotBeListed() {
        when(anotherFolder().notCaptured()).thenThrow(new IllegalStateException("Drive said no"));
        approved();

        assertThat(proposals.find(1).reason()).isEqualTo("capture: The folder cannot be read");
        verify(pipeline, never()).use(any(), any(), any());
        assertThatThrownBy(() -> proposals.olderRecordings(1)).hasMessage("The folder cannot be read");
    }

    @Test
    @DisplayName("Every connection is checked, and each that does not work is named")
    void everyConnection() {
        when(llm.checkHealth()).thenReturn(ProviderHealth.down("the key was refused"));
        when(tracker.checkHealth()).thenThrow(new IllegalStateException("with a secret in it"));

        approved();

        assertThat(proposals.find(1).state()).isEqualTo(State.FAILED);
        assertThat(proposals.find(1).reason())
                .isEqualTo("llm: the key was refused. workitem: The check failed: IllegalStateException");
        verify(decision).checkHealth();
        verify(pipeline, never()).use(any(), any(), any());
    }

    @Test
    @Timeout(10)
    @DisplayName("One that never answers is given up, and the next proposal can be approved")
    void oneThatHangs() {
        var never = new CountDownLatch(1);
        Answer<ProviderHealth> hangs = _ -> {
            never.await();
            return null;
        };
        when(decision.checkHealth()).thenAnswer(hangs);
        when(tracker.checkHealth()).thenAnswer(hangs);
        proposals = proposals(audit, Duration.ofSeconds(2));
        var start = System.nanoTime();

        approved();

        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .as("for both together")
                .isLessThan(Duration.ofSeconds(4));
        assertThat(proposals.find(1).reason())
                .isEqualTo("decision: No answer in 2 seconds. workitem: No answer in 2 seconds");
        assertThat(proposals.approve(proposed("other"), "Sam", 0).state()).isEqualTo(State.CHECKING);
        never.countDown();
    }

    @Test
    @DisplayName("Only one is checked at a time, and that one can be neither approved again nor discarded")
    void oneAtATime() {
        var first = proposed("new");
        var second = proposed("other");
        proposals.approve(first, "Sam", 0);

        assertThatThrownBy(() -> proposals.approve(second, "Sam", 0))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("CKA is checking another proposal");
        assertThatThrownBy(() -> proposals.approve(first, "Sam", 0)).hasMessageContaining("checking this one already");
        assertThatThrownBy(() -> proposals.discard(first, Decider.human("Sam")))
                .hasMessageContaining("CKA is checking this one");
        assertThat(waiting).hasSize(1);

        waiting.remove().run();
        assertThat(proposals.find(first).state()).isEqualTo(State.SWITCHED);
        verify(pipeline).use(any(), eq("Sam"), any());
        verify(audit).settingsChanged(any(), any(), eq("Pat"), eq("Sam"), eq(""));
    }

    @Test
    @DisplayName("If the audit trail cannot be written, no version is saved either")
    void allOrNothing(CapturedOutput log) {
        doThrow(new NoClassDefFoundError("a secret")).when(audit).settingsChanged(any(), any(), any(), any(), any());

        approved();

        assertThat(proposals.find(1).state()).isEqualTo(State.FAILED);
        assertThat(proposals.find(1).reason())
                .isEqualTo("CKA could not switch to these settings: NoClassDefFoundError");
        assertThat(log).contains("NoClassDefFoundError").doesNotContain("a secret");
        assertThat(versions.all("default")).hasSize(1);
    }

    @Test
    @DisplayName("If not even the failure can be saved, the next proposal can still be approved")
    void aFullDisk() {
        jdbc.execute(
                "CREATE TRIGGER full BEFORE UPDATE ON configuration_proposal WHEN NEW.state IN ('FAILED', 'SWITCHED')"
                        + " BEGIN SELECT RAISE(ABORT, 'Disk full'); END");
        assertThatThrownBy(this::approved).hasStackTraceContaining("Disk full");
        jdbc.execute("DROP TRIGGER full");
        assertThat(proposals.find(1).state()).isEqualTo(State.CHECKING);

        approved();
        assertThat(proposals.find(1).reason()).isEqualTo("CKA was cut off while it was checking");
        assertThat(proposals.find(2).state()).isEqualTo(State.SWITCHED);
    }

    @Test
    @DisplayName("One approved in the moment another ends is not taken for one that was cut off")
    void approvedAsAnotherEnds() {
        var first = proposed("new");
        var second = proposed("other");
        when(tracker.checkHealth()).thenReturn(ProviderHealth.down("away"));
        proposals.approve(first, "Sam", 0);
        var endOfFirst = waiting.remove();
        // The page sees that the first failed, and somebody approves the second at once.
        jdbc.update("UPDATE configuration_proposal SET state = 'FAILED' WHERE id = ?", first);
        proposals.approve(second, "Sam", 0);
        endOfFirst.run();

        assertThatThrownBy(() -> proposals.approve(first, "Sam", 0)).hasMessageContaining("checking another");
        assertThat(proposals.find(second).state()).isEqualTo(State.CHECKING);
    }

    @Test
    @DisplayName("What goes wrong after the switch does not make it a failure")
    void afterTheSwitch() {
        doAnswer(call -> {
                    call.<Consumer<Runnable>>getArgument(2)
                            .accept(() -> versions.add("default", Map.of(MODEL, "new"), Map.of(), "Sam"));
                    throw new IllegalStateException("The old folder does not let go");
                })
                .when(pipeline)
                .use(any(), any(), any());
        approved();

        assertThat(proposals.find(1).state()).isEqualTo(State.SWITCHED);
    }

    @Test
    @DisplayName("If the demo is reset during the check, nothing is switched to")
    void aReset() {
        proposals.approve(proposed("new"), "Sam", 0);
        jdbc.update("DELETE FROM configuration_proposal");
        waiting.remove().run();

        assertThat(versions.all("default")).hasSize(1);
    }

    @Test
    @DisplayName("One that was being checked when CKA stopped has failed, and can be approved again")
    void stoppedWhileChecking() {
        proposals.approve(proposed("new"), "Sam", 0);
        proposed("other");

        proposals.failInterrupted();

        assertThat(proposals.newest(10))
                .extracting(ConfigurationProposals.Proposal::state)
                .containsExactly(State.PROPOSED, State.FAILED);
        assertThat(proposals.find(1).reason()).isEqualTo("CKA was cut off while it was checking");
        assertThat(proposals.approve(1, "Sam", 0).reason()).isNull();
    }

    @Test
    @DisplayName("Without an audit trail nothing can be approved, and what was proposed is never edited")
    void unrecordedOrEdited() {
        var id = proposed("new");

        assertThatThrownBy(() -> proposals(null, Duration.ofSeconds(1)).approve(id, "Sam", 0))
                .hasMessageContaining("CKA keeps no audit trail");
        assertThatThrownBy(() -> jdbc.update("UPDATE configuration_proposal SET changes = '{}'"))
                .hasStackTraceContaining("never edited");
        assertThat(waiting).isEmpty();
    }
}
