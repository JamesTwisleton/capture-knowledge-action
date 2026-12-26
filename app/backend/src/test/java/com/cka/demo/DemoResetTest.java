package com.cka.demo;

import static com.cka.demo.FakeDemoGitHub.REPOSITORY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.core.MentionScores;
import com.cka.core.Provenance;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderSet;
import com.cka.provider.UnknownProvider;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.FolderWatcher;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.eventbus.FailedEvent;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.eventbus.RabbitEventBus;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.knowledge.MarkdownVaultKnowledgeProvider;
import com.cka.provider.triage.TrialStore;
import com.cka.provider.workitem.GitHubException;
import com.cka.provider.workitem.GitHubWorkItemProvider;
import com.cka.provider.workitem.TrialGate;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.NoTrial;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Seeding and reset over real HTTP, against {@link FakeDemoGitHub}. */
@DisplayName("Resetting the demo: its GitHub issues, then its own data (T19)")
class DemoResetTest {

    private static final Provenance SCORER = new Provenance("test", "scorer");

    /** What {@code GitHubComment} writes, spelled out so that a change to it is noticed here. */
    private static final String CKAS_COMMENT = "This item was discussed in `Sprint Refinement`.\n\n<!-- cka-meeting:"
            + "0123456789abcdef".repeat(4) + " cka-chain:019b45f0-0000-7000-8000-000000000000 -->";

    @TempDir
    private Path directory;

    private FakeDemoGitHub github;
    private DemoFolders folders;
    private JdbcTemplate jdbc;

    private final FolderWatcher watcher = mock();
    private final RabbitEventBus bus = mock();
    private final FailedEvents failed = mock();
    private final DecisionProvider decision = mock();
    private final AuditStore audit = mock();

    @BeforeEach
    void start() throws Exception {
        github = new FakeDemoGitHub();
        folders = DemoFolders.in(directory);
        jdbc = DemoFolders.open(folders.database());
        when(decision.scoreMentions(any(), any())).thenReturn(new MentionScores(Map.of("1", 0.5), 0.5, SCORER));
    }

    @AfterEach
    void stop() {
        github.close();
        DemoFolders.close(jdbc);
    }

    @Test
    @DisplayName("An empty repository gets the 40 issues, numbered 1 to 40 in file order, with the closed ones closed")
    void seedsAnEmptyRepository() {
        reset();

        assertThat(github.state()).hasSize(40).isEqualTo(startingState());
        assertThat(github.writes).as("40 created and 9 closed").hasSize(49);
    }

    @Test
    @DisplayName("Reset repairs a changed title, description, state and labels in place, and touches nothing else")
    void repairsInPlace() {
        reset();
        github.writes.clear();
        github.issues.get(37).put("state", "closed");
        github.issues.get(1).put("state", "open");
        github.issues.get(12).put("title", "Changed");
        github.issues.get(20).put("body", "Changed\n\n<!-- cka-demo-seed:20 -->\n");
        github.issues.get(28).put("labels", List.of());
        // What the refusal tells a person to put back, if they cleared the description.
        github.issues.get(30).put("body", "<!-- cka-demo-seed:30 -->");

        reset();

        assertThat(github.state()).isEqualTo(startingState());
        assertThat(github.writes).containsExactly(patch(1), patch(12), patch(20), patch(28), patch(30), patch(37));
    }

    @Test
    @DisplayName("Reset deletes CKA's comments on every page, and nobody else's")
    void deletesOnlyCkasComments() {
        reset();
        github.writes.clear();
        IntStream.rangeClosed(1, 20).forEach(id -> github.comments.put(id, CKAS_COMMENT));
        github.comments.put(5, "From a person");
        github.comments.put(6, null);
        github.comments.put(18, CKAS_COMMENT + "\n\nThat is what CKA wrote");
        github.comments.put(19, "> " + CKAS_COMMENT.replace("\n", "\n> "));

        reset();

        assertThat(github.comments).containsOnlyKeys(5, 6, 18, 19);
        assertThat(github.writes).hasSize(16).allMatch(write -> write.startsWith("DELETE"));
    }

    /** Each is a demo repository that has been seeded, in need of repair, with one thing wrong. */
    static Stream<Arguments> repositoriesThatFailOneCheck() {
        return Stream.of(
                broken("is public", "is not private", github -> github.repository.put("private", false)),
                broken(
                        "does not say if it is private",
                        "Could not read the repository",
                        github -> github.repository.remove("private")),
                broken(
                        "lacks the topic",
                        "the topic",
                        github -> github.repository.put("topics", List.of("cka-demo-resettable-old"))),
                broken("has no topics", "the topic", github -> github.repository.remove("topics")),
                broken(
                        "has somebody's issue",
                        "issue or pull request 41 was not made by CKA's seeding. If CKA seeded",
                        github -> github.addIssue(Map.of("title", "Real work", "body", "Not CKA's"))),
                broken(
                        "has somebody's closed issue",
                        "issue or pull request 41",
                        github ->
                                github.addIssue(Map.of("title", "Real work", "body", "Not CKA's", "state", "closed"))),
                broken(
                        "has an issue with no description",
                        "issue or pull request 41",
                        github -> github.addIssue(Map.of("title", "Real work"))),
                broken(
                        "has a pull request",
                        "issue or pull request 41",
                        github -> github.addIssue(
                                Map.of("title", "Real code", "body", "Fixes a bug", "pull_request", Map.of()))),
                broken(
                        "has a copy of a seeded issue",
                        "issue or pull request 41",
                        github -> github.addIssue(github.issues.get(7).entrySet().stream()
                                .filter(field -> !field.getKey().equals("number"))
                                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)))),
                broken(
                        "has an issue that quotes a marker",
                        "issue or pull request 41",
                        github -> github.addIssue(
                                Map.of("title", "Real work", "body", "Why <!-- cka-demo-seed:41 --> is hidden"))),
                broken(
                        "has a seeded issue whose marker was edited away",
                        "put back the last line, <!-- cka-demo-seed:7 -->",
                        github -> github.issues.get(7).put("body", "Rewritten")),
                broken(
                        "has its last seeded issue's marker edited away",
                        "put back the last line, <!-- cka-demo-seed:40 -->",
                        github -> github.issues.get(40).put("body", "Rewritten")),
                broken(
                        "has an issue that ends by quoting a marker",
                        "issue or pull request 41",
                        github -> github.addIssue(
                                Map.of("title", "Real work", "body", "Why is this hidden? <!-- cka-demo-seed:41 -->"))),
                broken("has lost an issue", "issue 12 is missing", github -> github.issues.remove(12)));
    }

    private static Arguments broken(String name, String reason, Consumer<FakeDemoGitHub> change) {
        return Arguments.of(name, reason, change);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("repositoriesThatFailOneCheck")
    @DisplayName("A repository that fails one check, and passes the others, is never written to")
    void neverWritesToARepositoryThatFailsOneCheck(String name, String reason, Consumer<FakeDemoGitHub> change) {
        needsRepair();
        change.accept(github);

        assertThatThrownBy(this::reset).hasMessageContaining(reason);

        assertThat(github.reads).isNotEmpty();
        assertThat(github.writes).isEmpty();
    }

    /** {@link DemoDataTest} has every way that the data can be the wrong data. */
    @Test
    @DisplayName("With a vault or a database that is not the demo's, no request is sent and nothing is deleted")
    void refusesWithoutTheDemosOwnData() {
        needsRepair();
        var before = folders.realData();

        assertThatThrownBy(() ->
                        demoReset(provider(), folders.data().resolve("vault")).reset(REPOSITORY))
                .hasMessageContaining("the database and the vault");
        DemoFolders.close(jdbc);
        jdbc = DemoFolders.open(folders.data().resolve("db/cka.db"));
        assertThatThrownBy(this::reset).hasMessageContaining("the database and the vault");

        assertThat(github.reads).isEmpty();
        assertThat(github.writes).isEmpty();
        assertThat(folders.realData()).isEqualTo(before);
        verify(decision, times(1)).scoreMentions(any(), any());
    }

    @Test
    @DisplayName("In a trial, no request is sent and nothing is deleted (T28)")
    void refusesInATrial() {
        needsRepair();
        var note = aNoteFromTheDemo();
        when(trial.mode()).thenReturn(new TrialStore.Mode(true, true, null, null));

        assertThatThrownBy(this::reset).hasMessageContaining("Trial mode is on");

        assertThat(github.reads).isEmpty();
        assertThat(note).exists();
    }

    @Test
    @DisplayName("The vault is checked again just before the wipe, so one that became the real one meanwhile is kept")
    void checksTheVaultAgain() {
        var before = folders.realData();
        // Asked after the first check, and before GitHub is.
        when(decision.scoreMentions(any(), any())).thenAnswer(_ -> {
            Files.createSymbolicLink(folders.vault(), folders.data().resolve("vault"));
            return new MentionScores(Map.of("1", 0.5), 0.5, SCORER);
        });

        assertThatThrownBy(this::reset).hasMessageContaining("the database and the vault");

        assertThat(github.writes).isNotEmpty();
        assertThat(folders.realData()).isEqualTo(before);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"none", "misspelled"})
    @DisplayName("Without CKA's own vault for the notes, no request is sent and nothing is deleted")
    void refusesAnotherKnowledgeProvider(String name) {
        needsRepair();
        var note = aNoteFromTheDemo();
        var knowledge = name.equals("none") ? null : UnknownProvider.of(KnowledgeProvider.class, "no such provider");
        var using = new ProviderSet(null, knowledge, decision, provider());

        assertThatThrownBy(() -> demoReset(_ -> using, folders.vault()).reset(REPOSITORY))
                .hasMessageContaining("CKA_PROVIDER_KNOWLEDGE is not markdown-vault");

        assertThat(github.reads).isEmpty();
        assertThat(note).exists();
    }

    private Stream<Runnable> waysToBeBusy() {
        return Stream.of(
                () -> when(watcher.titles()).thenReturn(Set.of("Sprint Refinement")),
                () -> when(watcher.titles()).thenThrow(new IllegalArgumentException("Drive said no")),
                () -> when(bus.isBusy()).thenReturn(true),
                () -> when(bus.isBusy()).thenThrow(new AmqpConnectException(null)),
                () -> when(failed.open("default")).thenReturn(List.of(aStep(FailedEvent.State.RETRYING))));
    }

    private static FailedEvent aStep(FailedEvent.State state) {
        return new FailedEvent(1L, null, null, null, "summarise", "x", false, Instant.EPOCH, state);
    }

    @Test
    @DisplayName("While a recording is in the folder or being worked on, no request is sent and nothing is deleted")
    void refusesWhileBusy() {
        needsRepair();
        waysToBeBusy().forEach(busy -> {
            aNoteFromTheDemo();
            busy.run();

            assertThatThrownBy(this::reset).hasMessageContaining("no notes or history were deleted");

            assertThat(github.reads).isEmpty();
            assertThat(aNoteFromTheDemo()).exists();
            Mockito.reset(watcher, bus, failed);
        });
    }

    @Test
    @DisplayName("A step that failed and waits for a person does not block a reset, which clears it")
    void aFailedStepIsNotBusy() {
        when(failed.open("default")).thenReturn(List.of(aStep(FailedEvent.State.FAILED)));

        reset();

        assertThat(meetings()).isEqualTo(12);
    }

    @Test
    @DisplayName("A recording that arrives while GitHub is being reset keeps local data as it is")
    void refusesWhenItBecomesBusy() {
        needsRepair();
        var note = aNoteFromTheDemo();
        when(watcher.titles()).thenReturn(Set.of()).thenReturn(Set.of("Sprint Refinement"));

        assertThatThrownBy(this::reset).hasMessageContaining("move Sprint Refinement out of the watched folder");

        assertThat(github.writes).isNotEmpty();
        assertThat(note).exists();
        Mockito.reset(watcher);
        reset();
        assertThat(note).doesNotExist();
    }

    @Test
    @DisplayName("If GitHub fails halfway, notes and history are kept until a reset finishes")
    void githubFirst() {
        needsRepair();
        var note = aNoteFromTheDemo();
        jdbc.update("DELETE FROM meeting");
        github.failingWrite = 1;

        assertThat(catchThrowable(this::reset)).isInstanceOf(GitHubException.class);
        assertThat(note).exists();
        assertThat(meetings()).isZero();

        reset();
        assertThat(note).doesNotExist();
        assertThat(meetings()).isEqualTo(12);
    }

    @Test
    @DisplayName("If the history cannot be written, the old rows are kept")
    void historyIsAllOrNothing() {
        needsRepair();
        jdbc.update("UPDATE meeting SET title = 'From the demo'");
        doThrow(new IllegalStateException("disk full")).when(audit).record(any());

        assertThatThrownBy(this::reset).hasMessageContaining("disk full");

        assertThat(jdbc.queryForList("SELECT DISTINCT title FROM meeting", String.class))
                .containsExactly("From the demo");
    }

    private int meetings() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM meeting", Integer.class);
    }

    private Path aNoteFromTheDemo() {
        var note = folders.vault().resolve("From the demo.md");
        try {
            return Files.writeString(note, "x");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"", "acme/shop", "cka-demo", "acme/cka-demo/"})
    @DisplayName("A request that names another repository, or none, sends no request at all")
    void refusesARequestForAnotherRepository(String requested) {
        needsRepair();

        assertThatThrownBy(() -> demoReset().reset(requested)).hasMessageContaining("does not name");

        assertThat(github.reads).isEmpty();
        assertThat(github.writes).isEmpty();
    }

    @Test
    @DisplayName("A provider that is not GitHub's, or none, is refused")
    void refusesAnotherTracker() {
        for (var other : new WorkItemProvider[] {null, UnknownProvider.of(WorkItemProvider.class, "no such name")}) {
            assertThatThrownBy(() -> demoReset(other, folders.vault()).reset(REPOSITORY))
                    .hasMessageContaining("CKA_PROVIDER_WORKITEM is not github");
        }
    }

    @Test
    @DisplayName("A provider changed during a reset is not used: the one that was checked does all of it")
    void keepsTheProviderItChecked() {
        needsRepair();
        var real = new GitHubWorkItemProvider(github.url(), "acme/shop", "github_pat_synthetic", new TrialGate(trial));
        var answers = Stream.concat(Stream.of(provider()), Stream.generate(() -> real))
                .iterator();
        var reset = demoReset(_ -> using(answers.next()), folders.vault());

        reset.reset(REPOSITORY);

        assertThat(github.writes).containsExactly(patch(37));
        assertThatThrownBy(() -> reset.reset(REPOSITORY)).hasMessageContaining("does not name acme/shop");
        assertThat(github.writes).hasSize(1);
    }

    /** Its other checks could all be met by a private repository that holds code and no issues. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"acme/shop", "cka-demo/shop", "acme/not-cka-demo", "acme/cka-demolition"})
    @DisplayName("A repository not named as a demo is refused without a request, even if it is the one configured")
    void refusesARepositoryNotNamedAsADemo(String configured) {
        var provider =
                new GitHubWorkItemProvider(github.url(), configured, "github_pat_synthetic", new TrialGate(trial));

        assertThatThrownBy(() -> demoReset(provider, folders.vault()).reset(configured))
                .hasMessageContaining("is not named cka-demo");

        assertThat(github.reads).isEmpty();
        assertThat(github.writes).isEmpty();
    }

    /** The control for the four tests above: with nothing wrong, the same repository is written to. */
    @Test
    @DisplayName("The same repository with nothing wrong is written to")
    void writesWhenEveryCheckPasses() {
        needsRepair();

        reset();

        assertThat(github.writes).containsExactly(patch(37));
    }

    /** What {@code cka-demo} looked like on 22 December 2026, before it was recreated. */
    @Test
    @DisplayName(
            "A repository that was never seeded and already has issues is refused, and the message says what to do")
    void refusesToSeedOverExistingIssues() {
        IntStream.rangeClosed(1, 3).forEach(i -> github.addIssue(Map.of("title", "Trial", "body", "By hand")));

        assertThatThrownBy(this::reset)
                .hasMessageContaining("issue or pull request 1 was not made by CKA's seeding")
                .hasMessageContaining("seed a new, empty repository");

        assertThat(github.writes).isEmpty();
        assertThat(github.issues).hasSize(3);
    }

    @Test
    @DisplayName("Seeding stops at the first unexpected number, asks for a new repository, and will not go on")
    void stopsAtAnUnexpectedNumber() {
        github.nextNumber = 5;

        assertThatThrownBy(this::reset)
                .hasMessageContaining("numbered an issue 5 that has to be 1")
                .hasMessageContaining("new, empty repository");
        assertThat(github.writes).hasSize(1);

        assertThatThrownBy(this::reset).hasMessageContaining("refused");
        assertThat(github.writes).hasSize(1);
    }

    /**
     * Pressed until it works, failing at each write in turn. A write GitHub refuses has to succeed on
     * the next press before the one after it can fail; one whose answer is lost has already arrived.
     */
    @ParameterizedTest(name = "the failed write arrives: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("Seeding that fails at any write carries on when pressed again, and no number is lost")
    void aSeedingThatStopsHalfwayCarriesOn(boolean arrives) {
        github.failingWriteArrives = arrives;
        var failures = 0;
        for (var finished = false; !finished; ) {
            github.failingWrite = github.writes.size() + (arrives ? 1 : 2);
            var failure = catchThrowable(this::reset);
            finished = failure == null;
            if (!finished) {
                assertThat(failure).isInstanceOf(GitHubException.class);
                assertThat(github.writes).hasSize(github.failingWrite);
                assertThat(++failures)
                        .as("presses, so that no progress is a failure")
                        .isLessThan(100);
            }
        }

        assertThat(failures).isGreaterThan(40);
        assertThat(github.state()).isEqualTo(startingState());
    }

    @Test
    @DisplayName("A reset that fails while deleting comments finishes when pressed again")
    void aResetThatStopsHalfwayCarriesOn() {
        needsRepair();
        IntStream.rangeClosed(1, 3).forEach(id -> github.comments.put(id, CKAS_COMMENT));
        github.failingWrite = 3;

        assertThat(catchThrowable(this::reset)).isInstanceOf(GitHubException.class);
        assertThat(github.comments).hasSize(2);
        reset();

        assertThat(github.comments).isEmpty();
        assertThat(github.state()).isEqualTo(startingState());
    }

    @Test
    @DisplayName("Two presses at the same moment on an empty repository seed it once")
    void twoPressesSeedOnce() {
        var reset = demoReset();

        try (var presses = Executors.newFixedThreadPool(2)) {
            IntStream.range(0, 2).forEach(i -> presses.execute(() -> reset.reset(REPOSITORY)));
        }

        assertThat(github.state()).isEqualTo(startingState());
    }

    @Test
    @DisplayName("Says so if GitHub accepts a change without making it, as it does with labels")
    void noticesWhenGitHubDropsLabels() {
        github.dropsLabels = true;

        assertThatThrownBy(this::reset).hasMessageContaining("did not make them all");
    }

    @Test
    @DisplayName("Waits a second after a creation, a repair and a deletion, as GitHub asks")
    void waitsAfterEveryWrite() {
        needsRepair();
        github.issues.remove(40);
        github.nextNumber = 40;
        github.comments.put(1, CKAS_COMMENT);
        var started = System.nanoTime();

        var reset = withItsPauses(_ -> using(provider()), folders.vault());

        reset.reset(REPOSITORY);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThan(Duration.ofSeconds(3));
        assertThat(github.writes).hasSize(3);
    }

    /** Seeded, then one issue closed, so that a reset has something to write. */
    private void needsRepair() {
        reset();
        github.issues.get(37).put("state", "closed");
        github.reads.clear();
        github.writes.clear();
    }

    private void reset() {
        demoReset().reset(REPOSITORY);
    }

    private DemoReset demoReset() {
        return demoReset(provider(), folders.vault());
    }

    private DemoReset demoReset(WorkItemProvider workItems, Path vault) {
        return demoReset(_ -> using(workItems), vault);
    }

    private DemoReset demoReset(PipelineProviders providers, Path vault) {
        var reset = withItsPauses(providers, vault);
        reset.pauseAfterWriteMillis = 0;
        return reset;
    }

    private final TrialStore trial = NoTrial.store();

    private DemoReset withItsPauses(PipelineProviders providers, Path vault) {
        var beans = new StaticListableBeanFactory(Map.of("watcher", watcher, "bus", bus));
        var reset = new DemoReset(
                providers,
                jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())),
                audit,
                failed,
                beans.getBeanProvider(FolderWatcher.class),
                beans.getBeanProvider(RabbitEventBus.class),
                Clock.systemUTC(),
                trial);
        reset.vault = vault.toString();
        return reset;
    }

    private ProviderSet using(WorkItemProvider workItems) {
        return new ProviderSet(
                null,
                new MarkdownVaultKnowledgeProvider(folders.vault().toString(), Clock.systemUTC()),
                decision,
                workItems);
    }

    private GitHubWorkItemProvider provider() {
        return new GitHubWorkItemProvider(github.url(), REPOSITORY, "github_pat_synthetic", new TrialGate(trial));
    }

    private static List<String> startingState() {
        var seeds = SeedIssue.all();
        return IntStream.rangeClosed(1, seeds.size())
                .mapToObj(number -> {
                    var seed = seeds.get(number - 1);
                    return number + " | " + seed.title() + " | " + seed.body() + "\n\n<!-- cka-demo-seed:" + number
                            + " --> | " + seed.labels().stream().sorted().toList() + " | " + seed.state();
                })
                .toList();
    }

    private static String patch(int number) {
        return "PATCH /repos/" + REPOSITORY + "/issues/" + number;
    }
}
