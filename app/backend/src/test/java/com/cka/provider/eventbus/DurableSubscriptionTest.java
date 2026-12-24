package com.cka.provider.eventbus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.event.ContentCaptured;
import com.cka.core.event.KnowledgeStored;
import com.cka.provider.ProviderChecks;
import com.github.dockerjava.api.DockerClient;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * T27: events survive the restarts, crashes and failures that used to lose them.
 *
 * <p>Each test makes its own {@link RabbitEventBus}, so that stopping one and making another is a
 * backend restart, and its own subscriber name, so that no test finds another's queue.
 */
@SpringBootTest(
        properties = {
            "cka.provider.capture=none",
            "cka.provider.knowledge=none",
            "cka.provider.llm=none",
            "cka.provider.decision=none"
        })
@Testcontainers
@MockitoBean(types = ProviderChecks.class) // Its check can open a second channel, and one test needs exactly one.
@DisplayName("A named subscriber does not lose events")
class DurableSubscriptionTest {

    @Container
    @ServiceConnection
    static final RabbitMQContainer BROKER = brokerThatKeepsItsPort();

    /** Covers a broker restart and the five seconds a subscriber waits between attempts. */
    private static final int WAIT_SECONDS = 40;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private ConnectionFactory connectionFactory;

    @Autowired
    private MessageConverter messageConverter;

    @Autowired
    private TopicExchange exchange;

    @Autowired
    private StartedEvents startedEvents;

    @Autowired
    private FailedEvents failedEvents;

    /** Never started here, or it would empty the failed queue before a test had looked. */
    @MockitoBean
    private FailedQueueReader failedQueueReader;

    @Autowired
    private JdbcOperations jdbc;

    @Value("${spring.datasource.url}")
    private String databaseUrl;

    private final String name = "test-" + UUID.randomUUID();
    private final BlockingQueue<ContentCaptured> inbox = new LinkedBlockingQueue<>();
    private final Semaphore finish = new Semaphore(0, true);
    private RabbitEventBus backend;

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-durable-subscription").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void startBackend() {
        backend = newBackend();
    }

    @AfterEach
    void cleanUp() throws Exception {
        finish.release(100);
        backend.stopListening();
        jdbc.update("DELETE FROM failed_event");
        amqpAdmin.deleteQueue("cka.subscriber." + name);
        amqpAdmin.deleteQueue(RabbitEventBus.FAILED_QUEUE);
        setDeadLetterRetry(180_000);
    }

    enum Outage {
        RESTARTED,
        KILLED
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource
    @DisplayName("An event waiting while the backend and the broker are both down is delivered")
    void anEventWaitingThroughABrokerOutageIsDelivered(Outage outage) throws Exception {
        backend.subscribe(name, ContentCaptured.class, inbox::add);
        backend.stopListening();
        var waiting = aCapture();
        backend.publish(waiting);
        // The broker writes a new queue to its index a moment after creating it. Killed inside
        // that moment, it loses the queue: a gap once in a queue's life, not once per event.
        Thread.sleep(3_000);

        if (outage == Outage.KILLED) {
            killBroker();
        } else {
            restartBroker();
        }
        awaitBroker();
        backend = newBackend();
        backend.subscribe(name, ContentCaptured.class, inbox::add);

        assertThat(next()).isEqualTo(waiting);
    }

    @Test
    @DisplayName("An event cut off by a restart is repeated once, then set aside")
    void anEventCutOffIsRepeatedOnceThenSetAside() throws Exception {
        Consumer<ContentCaptured> handler = event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
        };
        backend.subscribe(name, ContentCaptured.class, handler);
        var cutOff = aCapture();
        backend.publish(cutOff);

        for (int delivery = 1; delivery <= 2; delivery++) {
            assertThat(next()).as("delivery " + delivery).isEqualTo(cutOff);
            backend.stopListening();
            backend = newBackend();
            backend.subscribe(name, ContentCaptured.class, handler);
        }

        assertThat(messageConverter.fromMessage(nextFailed())).isEqualTo(cutOff);
        assertThat(failedEvents.open("default"))
                .extracting(FailedEvent::error)
                .containsExactly("CKA stopped twice before this finished");
        assertThat(inbox).as("a third delivery").isEmpty();
    }

    @Test
    @DisplayName("An event whose handler fails because CKA is stopping is repeated, not set aside")
    void anEventInterruptedByAShutdownIsRepeated() throws Exception {
        backend.subscribe(name, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
            throw new IllegalStateException("interrupted");
        });
        var interrupted = aCapture();
        backend.publish(interrupted);
        assertThat(next()).isEqualTo(interrupted);

        var stopping = CompletableFuture.runAsync(backend::stopListening);
        // Well inside the five seconds a handler is given.
        Thread.sleep(2_000);
        finish.release();
        stopping.get(WAIT_SECONDS, TimeUnit.SECONDS);
        backend = newBackend();
        backend.subscribe(name, ContentCaptured.class, inbox::add);

        assertThat(next()).isEqualTo(interrupted);
        assertThat(rabbitTemplate.receive(RabbitEventBus.FAILED_QUEUE)).isNull();
    }

    @Test
    @DisplayName("Busy subscribers are all stopped before Docker would kill the process")
    void busySubscribersStopTogether() throws Exception {
        var names = Stream.of("-1", "-2", "-3", "-4").map(name::concat).toList();
        names.forEach(each -> backend.subscribe(each, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
        }));
        backend.publish(aCapture());
        for (var _ : names) {
            next();
        }

        try {
            // Five seconds for one. Docker allows ten for everything.
            assertTimeoutPreemptively(Duration.ofSeconds(8), backend::stopListening);
        } finally {
            names.forEach(each -> amqpAdmin.deleteQueue("cka.subscriber." + each));
        }
    }

    enum Interruption {
        BROKER_RESTARTED,
        CONNECTION_LOST,
        BROKER_OUT_OF_PATIENCE;

        void happen() throws Exception {
            switch (this) {
                case BROKER_RESTARTED -> restartBroker();
                case CONNECTION_LOST -> broker("rabbitmqctl", "close_all_connections", "test");
                case BROKER_OUT_OF_PATIENCE -> Thread.sleep(4_000);
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource
    @DisplayName("An event given out again because its answer was lost is not begun again")
    void anEventGivenOutAgainIsNotBegunAgain(Interruption interruption) throws Exception {
        if (interruption == Interruption.BROKER_OUT_OF_PATIENCE) {
            setPolicy("{\"consumer-timeout\":1000}");
        }
        backend.subscribe(name, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
        });
        var interrupted = aCapture();
        var behind = aCapture();
        backend.publish(interrupted);
        backend.publish(behind);
        assertThat(next()).isEqualTo(interrupted);

        // More often than one may be begun again after a restart.
        for (int i = 0; i < 3; i++) {
            interruption.happen();
            awaitBroker();
            Thread.sleep(6_000);
        }
        assertThat(inbox).as("anything begun meanwhile").isEmpty();
        finish.release(100);

        assertThat(next()).isEqualTo(behind);
        assertThat(rabbitTemplate.receive(RabbitEventBus.FAILED_QUEUE)).isNull();
    }

    @Test
    @DisplayName("An event is begun again when the broker was away as its handler finished, and what it did was lost")
    void anEventIsBegunAgainWhenTheBrokerWasAwayAsItFinished() throws Exception {
        backend.subscribe(name, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
            // As every stage does with its result.
            rabbitTemplate.execute(channel -> channel.isOpen());
        });
        var interrupted = aCapture();
        backend.publish(interrupted);
        assertThat(next()).isEqualTo(interrupted);

        broker("rabbitmqctl", "stop_app");
        finish.release(100);
        Thread.sleep(2_000);
        broker("rabbitmqctl", "start_app");

        assertThat(next()).isEqualTo(interrupted);
        assertThat(rabbitTemplate.receive(RabbitEventBus.FAILED_QUEUE)).isNull();
    }

    @Test
    @DisplayName("A handler that throws an Error costs its own event, and not the whole process")
    void anErrorCostsOnlyItsOwnEvent() throws Exception {
        backend.subscribe(name, ContentCaptured.class, event -> {
            if (inbox.isEmpty()) {
                inbox.add(event);
                throw new NoClassDefFoundError("something");
            }
            inbox.add(event);
        });
        var first = aCapture();
        var second = aCapture();
        backend.publish(first);
        backend.publish(second);

        assertThat(messageConverter.fromMessage(nextFailed())).isEqualTo(first);
        assertThat(List.of(next(), next())).containsExactly(first, second);
    }

    @Test
    @DisplayName("Events still waiting when the broker crashes are all handled, not set aside")
    void eventsWaitingWhenTheBrokerCrashesAreAllHandled() throws Exception {
        backend.subscribe(name, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
        });
        var sent = Stream.generate(DurableSubscriptionTest::aCapture).limit(5).toList();
        sent.forEach(backend::publish);
        assertThat(next()).isEqualTo(sent.getFirst());
        Thread.sleep(3_000);

        killBroker();
        finish.release(100);

        var waiting = sent.subList(1, sent.size());
        var handled = new ArrayList<ContentCaptured>();
        for (var _ : waiting) {
            handled.add(next());
        }
        assertThat(handled).containsExactlyInAnyOrderElementsOf(waiting);
        assertThat(inbox.poll(2, TimeUnit.SECONDS)).as("a repeat").isNull();
        assertThat(rabbitTemplate.receive(RabbitEventBus.FAILED_QUEUE)).isNull();
    }

    @Test
    @DisplayName("An event sent only to connections that had died is still handled")
    void anEventSentOnlyToDeadConnectionsIsStillHandled() throws Exception {
        backend.subscribe(name, ContentCaptured.class, inbox::add);
        backend.stopListening();
        var unseen = aCapture();
        backend.publish(unseen);
        // More often than a started event may be repeated.
        for (int i = 0; i < 3; i++) {
            takeWithoutHandling();
        }

        backend = newBackend();
        backend.subscribe(name, ContentCaptured.class, inbox::add);

        assertThat(next()).isEqualTo(unseen);
    }

    @Test
    @DisplayName("A subscriber can start while the database is locked, and its events wait until it is not")
    void eventsWaitWhileTheDatabaseIsLocked() throws Exception {
        var sent = Stream.generate(DurableSubscriptionTest::aCapture).limit(3).toList();

        // As a person's SQL client does with a change it has not saved.
        try (var other = DriverManager.getConnection(databaseUrl);
                var statement = other.createStatement()) {
            statement.execute("BEGIN IMMEDIATE");
            backend.subscribe(name, ContentCaptured.class, inbox::add);
            sent.forEach(backend::publish);
            // Longer than the driver itself waits for a lock.
            Thread.sleep(8_000);
            assertThat(inbox).isEmpty();
            statement.execute("ROLLBACK");
        }

        assertThat(List.of(next(), next(), next())).containsExactlyInAnyOrderElementsOf(sent);
        assertThat(rabbitTemplate.receive(RabbitEventBus.FAILED_QUEUE)).isNull();
    }

    @Test
    @DisplayName("What was made is handed on, and not made again, when the broker was away as it was finished (T17)")
    void whatWasMadeIsHandedOnWhenTheBrokerComesBack() throws Exception {
        var made = aCapture();
        var arrived = new LinkedBlockingQueue<ContentCaptured>();
        backend.subscribe(name, ContentCaptured.class, event -> {
            if (event.equals(made)) {
                arrived.add(event);
                return;
            }
            inbox.add(event);
            finish.acquireUninterruptibly();
            EventBus.handOver(backend, made);
        });
        var cutOff = aCapture();
        backend.publish(cutOff);
        assertThat(next()).isEqualTo(cutOff);

        broker("rabbitmqctl", "stop_app");
        finish.release(100);
        Thread.sleep(2_000);
        broker("rabbitmqctl", "start_app");

        assertThat(arrived.poll(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(made);
        assertThat(inbox.poll(2, TimeUnit.SECONDS)).as("made again").isNull();
        await().untilAsserted(() -> assertThat(failedEvents.open("default")).isEmpty());
        assertThat(rabbitTemplate.receive(RabbitEventBus.FAILED_QUEUE)).isNull();
    }

    @Test
    @DisplayName(
            "A note announced twice reaches the subscriber that missed it, and no other, also after a restart (T17)")
    void aRepeatedAnnouncementReachesOnlyWhoMissedIt() throws Exception {
        var note = aNote();
        var first = new LinkedBlockingQueue<KnowledgeStored>();
        backend.subscribe(name, KnowledgeStored.class, first::add);
        backend.publish(note);
        assertThat(first.poll(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(note);
        await().until(() -> startedEvents.isFinished(name, "KnowledgeStored " + note.chainId()));
        backend.stopListening();
        // However long ago: a person may retry a step months later.
        jdbc.update("UPDATE started_event SET started_at = 0");
        backend = newBackend();
        var second = new LinkedBlockingQueue<KnowledgeStored>();
        backend.subscribe(name, KnowledgeStored.class, first::add);
        backend.subscribe(name + "-missed", KnowledgeStored.class, second::add);
        try {
            backend.publish(note);

            assertThat(second.poll(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(note);
            assertThat(first.poll(2, TimeUnit.SECONDS)).as("handled again").isNull();
        } finally {
            amqpAdmin.deleteQueue("cka.subscriber." + name + "-missed");
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(names = {"DISMISSED", "DONE", "RETRYING"})
    @DisplayName("An event given out again after a person dealt with it is not handled, and their entry stands (T17)")
    void whatAPersonDealtWithIsLeftAlone(FailedEvent.State dealtWith) throws Exception {
        for (var starts : List.of(1, 2)) {
            var id = UUID.randomUUID().toString();
            var message = messageConverter.toMessage(aCapture(), new MessageProperties());
            message.getMessageProperties().setMessageId(id);
            failedEvents.add(name, message, new IllegalStateException("the LLM is down"));
            jdbc.update("UPDATE failed_event SET state = ? WHERE message_id = ?", dealtWith.name(), id);
            for (var start = 0; start < starts; start++) {
                startedEvents.mayStart(name, id);
            }
            if (starts == 1) {
                backend.subscribe(name, ContentCaptured.class, inbox::add);
            }

            rabbitTemplate.send("", "cka.subscriber." + name, message);

            assertThat(inbox.poll(2, TimeUnit.SECONDS)).as("handled again").isNull();
            assertThat(jdbc.queryForObject(
                            "SELECT state || ' ' || error FROM failed_event WHERE message_id = ?", String.class, id))
                    .isEqualTo(dealtWith + " the LLM is down");
        }
    }

    @Test
    @DisplayName("Work that finished while the database was locked is not done again, nor left on the list (T17)")
    void whatFinishedWhileTheDatabaseWasLockedIsNotDoneAgain() throws Exception {
        var message = messageConverter.toMessage(aCapture(), new MessageProperties());
        failedEvents.add(name, message, new IllegalStateException("the LLM is down"));
        backend.subscribe(name, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
        });
        rabbitTemplate.send("", "cka.subscriber." + name, message);
        next();
        finishWhileTheDatabaseIsLocked();

        await().atMost(Duration.ofSeconds(WAIT_SECONDS))
                .untilAsserted(() -> assertThat(failedEvents.open("default")).isEmpty());
        assertThat(inbox).as("done again").isEmpty();
    }

    @Test
    @DisplayName("One that fails again while the database is locked can still be retried or dismissed (T17)")
    void whatFailsAgainWhileTheDatabaseIsLockedIsNotStuck() throws Exception {
        var message = messageConverter.toMessage(aCapture(), new MessageProperties());
        failedEvents.add(name, message, new IllegalStateException("the LLM is down"));
        backend.subscribe(name, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
            throw new IllegalStateException("still down");
        });
        rabbitTemplate.send("", "cka.subscriber." + name, message);
        next();
        finishWhileTheDatabaseIsLocked();

        await().atMost(Duration.ofSeconds(WAIT_SECONDS))
                .untilAsserted(() -> assertThat(failedEvents.open("default"))
                        .extracting(FailedEvent::state, FailedEvent::error)
                        .containsExactly(tuple(FailedEvent.State.FAILED, "still down")));
        assertThat(inbox).as("done again").isEmpty();
    }

    @Test
    @DisplayName("What a step had made is kept, though the database was locked when it could not be handed on (T17)")
    void whatWasMadeIsKeptThoughTheDatabaseWasLocked() throws Exception {
        var made = aNote();
        backend.subscribe(name, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
            throw new EventBus.HandoverException(made, new IllegalStateException("the broker is away"));
        });
        // Only to this subscriber: the application's own would fail during the lock too.
        rabbitTemplate.send(
                "", "cka.subscriber." + name, messageConverter.toMessage(aCapture(), new MessageProperties()));
        next();

        finishWhileTheDatabaseIsLocked();

        await().atMost(Duration.ofSeconds(WAIT_SECONDS))
                .until(() -> failedEvents.open("default").size() == 1);
        assertThat(failedEvents.unsent(failedEvents.open("default").getFirst().id()))
                .contains(made);
    }

    @Test
    @DisplayName("A failure listed while another copy of the event is being handled ends with it (T17)")
    void aFailureListedDuringASuccess() throws Exception {
        backend.subscribe(name, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
        });
        var message = messageConverter.toMessage(aCapture(), new MessageProperties());
        message.getMessageProperties().setMessageId("a");
        rabbitTemplate.send("", "cka.subscriber." + name, message);
        next();
        failedEvents.add(name, message, new IllegalStateException("late"));

        finish.release(100);

        await().untilAsserted(() -> assertThat(failedEvents.open("default")).isEmpty());
    }

    @Test
    @DisplayName("Killed between saving that a step is done and that its event is finished, it stays done (T17)")
    void killedBetweenTheTwoRecords() throws Exception {
        var id = UUID.randomUUID().toString();
        var message = messageConverter.toMessage(aCapture(), new MessageProperties());
        message.getMessageProperties().setMessageId(id);
        failedEvents.add(name, message, new IllegalStateException("the LLM is down"));
        jdbc.execute("CREATE TRIGGER killed BEFORE UPDATE OF finished ON started_event"
                + " BEGIN SELECT RAISE(ABORT, 'killed'); END");
        try {
            backend.subscribe(name, ContentCaptured.class, inbox::add);
            rabbitTemplate.send("", "cka.subscriber." + name, message);
            next();
            await().untilAsserted(() -> assertThat(failedEvents.open("default")).isEmpty());
        } finally {
            backend.stopListening();
            jdbc.execute("DROP TRIGGER killed");
        }
        failedEvents.failInterrupted("CKA stopped");
        backend = newBackend();
        backend.subscribe(name, ContentCaptured.class, inbox::add);

        assertThat(inbox.poll(3, TimeUnit.SECONDS)).as("handled again").isNull();
        assertThat(failedEvents.open("default")).isEmpty();
    }

    @Test
    @DisplayName("A failure that reaches the list after another copy of the event was handled is not listed (T17)")
    void aFailureThatArrivesAfterASuccess() {
        var message = messageConverter.toMessage(aCapture(), new MessageProperties());
        message.getMessageProperties().setMessageId("a");
        startedEvents.mayStart(name, "a");
        startedEvents.finished(name, "a");

        failedEvents.add(name, message, new IllegalStateException("late"));

        assertThat(failedEvents.open("default")).isEmpty();
    }

    @Test
    @DisplayName("A message published by hand, with anything in its headers, is listed and not lost (T17)")
    void aMessagePublishedByHandIsListed() {
        amqpAdmin.declareQueue(RabbitEventBus.failedQueue());
        var properties = new MessageProperties();
        properties.setHeader("__TypeId__", 7);
        properties.setHeader("x-first-death-queue", 7);
        rabbitTemplate.send("", RabbitEventBus.FAILED_QUEUE, new Message("hello".getBytes(), properties));
        var reader = new FailedQueueReader(amqpAdmin, connectionFactory, failedEvents);
        try {
            reader.start();
            await().atMost(Duration.ofSeconds(WAIT_SECONDS))
                    .until(() -> failedEvents.open("default").size() == 1);
        } finally {
            reader.stop();
        }
    }

    @Test
    @DisplayName("A failed event stays in the broker until its row is saved, and is listed once (T17)")
    void aFailedEventStaysUntilItsRowIsSaved() throws Exception {
        backend.subscribe(name, ContentCaptured.class, this::fail);
        backend.publish(aCapture());
        next();
        await().until(() -> failedEvents.open("default").size() == 1);
        // The audit trail and triage hear it too. Locked out part-way, they would fail and be listed as well.
        await().until(() -> jdbc.queryForObject("""
                        SELECT count(*) FROM started_event JOIN failed_event USING (message_id)
                        WHERE started_event.subscriber IN ('audit', 'triage') AND finished = 1""", Integer.class) == 2);
        // As if the database could not be written when it failed.
        jdbc.update("DELETE FROM failed_event");
        var reader = new FailedQueueReader(amqpAdmin, connectionFactory, failedEvents);
        try {
            try (var other = DriverManager.getConnection(databaseUrl);
                    var statement = other.createStatement()) {
                statement.execute("BEGIN IMMEDIATE");
                reader.start();
                Thread.sleep(8_000);
                statement.execute("ROLLBACK");
            }
            await().atMost(Duration.ofSeconds(WAIT_SECONDS))
                    .until(() -> failedEvents.open("default").size() == 1);
            assertThat(failedEvents.open("default").getFirst().subscriber()).isEqualTo(name);
        } finally {
            reader.stop();
        }
        assertThat(rabbitTemplate.receive(RabbitEventBus.FAILED_QUEUE)).isNull();
    }

    @Test
    @DisplayName("Every named subscriber to an event receives it")
    void everyNamedSubscriberReceivesTheEvent() throws Exception {
        // More of them than one subscriber may start an event, in case they share a count.
        var others = List.of(name + "-second", name + "-third");
        backend.subscribe(name, ContentCaptured.class, inbox::add);
        others.forEach(other -> backend.subscribe(other, ContentCaptured.class, inbox::add));
        var event = aCapture();
        try {
            backend.publish(event);

            assertThat(List.of(next(), next(), next())).containsOnly(event);
        } finally {
            backend.stopListening();
            others.forEach(other -> amqpAdmin.deleteQueue("cka.subscriber." + other));
        }
    }

    @Test
    @DisplayName("An event its subscriber throws on is kept, readable, and not tried again")
    void aFailedEventIsKeptAndReadable() throws Exception {
        backend.subscribe(name, ContentCaptured.class, this::fail);
        var failed = aCapture();

        backend.publish(failed);
        assertThat(next()).isEqualTo(failed);
        Thread.sleep(1_000);
        restartBroker();

        var kept = nextFailed();
        assertThat(messageConverter.fromMessage(kept)).isEqualTo(failed);
        // Which subscriber failed is what a retry needs, to avoid running the others again.
        assertThat(kept.getMessageProperties().<String>getHeader("x-first-death-queue"))
                .isEqualTo("cka.subscriber." + name);
        assertThat(inbox.poll(1, TimeUnit.SECONDS)).as("a retry").isNull();
        // Fourteen days cannot be waited for, so this one reads the setting back.
        assertThat(broker("rabbitmqctl", "list_queues", "name", "arguments"))
                .containsPattern("cka\\.failed.*\"x-message-ttl\",1209600000");
    }

    @Test
    @DisplayName("A failed event waits for the failed queue if that is missing")
    void aFailedEventWaitsForTheFailedQueue() throws Exception {
        // How often the queue tries again, read as it starts. Three minutes by default.
        setDeadLetterRetry(500);
        backend.subscribe(name, ContentCaptured.class, this::fail);
        amqpAdmin.deleteQueue(RabbitEventBus.FAILED_QUEUE);
        var failed = aCapture();

        backend.publish(failed);
        assertThat(next()).isEqualTo(failed);
        Thread.sleep(1_000);
        backend.stopListening();
        backend = newBackend();
        backend.subscribe(name, ContentCaptured.class, this::fail);

        assertThat(messageConverter.fromMessage(nextFailed())).isEqualTo(failed);
    }

    @Test
    @DisplayName("Publishing fails when the broker takes an event and never confirms it")
    void publishingFailsWhenTheBrokerNeverConfirms() {
        // Closes the channels earlier tests left open, so that the publish below leaves exactly one:
        // enough for the first frozen publish to be sent, and none for the second.
        ((CachingConnectionFactory) connectionFactory.getPublisherConnectionFactory()).resetConnection();
        backend.subscribe(name, ContentCaptured.class, inbox::add);
        backend.publish(aCapture());

        // Frozen, not stopped: the connection stays up and accepts what is written to it.
        docker().pauseContainerCmd(BROKER.getContainerId()).exec();
        try {
            // The limit is ten seconds. Without a ceiling here, one that took two minutes passed.
            assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
                assertThatThrownBy(() -> backend.publish(aCapture())).isInstanceOf(EventBus.UnconfirmedException.class);
                // Known not to have been sent, so whoever publishes can safely try again.
                assertThatThrownBy(() -> backend.publish(aCapture())).isInstanceOf(AmqpException.class);
            });
        } finally {
            docker().unpauseContainerCmd(BROKER.getContainerId()).exec();
        }
    }

    @Test
    @DisplayName("Publishing fails when the broker refuses an event")
    void publishingFailsWhenTheBrokerRefuses() throws Exception {
        setPolicy("{\"max-length\":1}");
        backend.subscribe(name, ContentCaptured.class, inbox::add);
        backend.stopListening();

        // The limit is approximate, so a few are let through before the first refusal.
        assertThatThrownBy(() -> Stream.generate(DurableSubscriptionTest::aCapture)
                        .limit(10)
                        .forEach(backend::publish))
                .isInstanceOf(EventBus.UnconfirmedException.class);
    }

    @Test
    @DisplayName("A subscriber takes one event at a time, and leaves the rest with the broker")
    void aSubscriberTakesOneEventAtATime() throws Exception {
        // Any it held while they waited would be taken back after the broker's 30 minutes, and set
        // aside after 20 times, though nobody had begun them.
        backend.subscribe(name, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
        });

        Stream.generate(DurableSubscriptionTest::aCapture).limit(3).forEach(backend::publish);
        next();

        await().atMost(Duration.ofSeconds(WAIT_SECONDS))
                .untilAsserted(() -> assertThat(broker(
                                "rabbitmqctl", "list_queues", "name", "messages_ready", "messages_unacknowledged"))
                        .contains("cka.subscriber." + name + "\t2\t1"));
    }

    @Test
    @DisplayName("Nothing is lost when only this end notices the connection is gone")
    void nothingIsLostWhenTheBrokerHasNotNoticed() throws Exception {
        // A network change. The broker goes on handing events to the old connection, and gives them
        // out again only once it misses that connection's heartbeats: a minute or two by default.
        try (var proxy = new HalfClosingProxy(BROKER.getHost(), BROKER.getAmqpPort())) {
            var throughProxy = new CachingConnectionFactory("localhost", proxy.port());
            throughProxy.setUsername(BROKER.getAdminUsername());
            throughProxy.setPassword(BROKER.getAdminPassword());
            throughProxy.setRequestedHeartBeat(2);
            backend = new RabbitEventBus(
                    rabbitTemplate,
                    new RabbitAdmin(throughProxy),
                    throughProxy,
                    messageConverter,
                    exchange,
                    startedEvents,
                    failedEvents);
            backend.subscribe(name, ContentCaptured.class, inbox::add);
            try {
                proxy.closeClientSideOnly();
                var sent = Stream.generate(DurableSubscriptionTest::aCapture)
                        .limit(3)
                        .toList();
                sent.forEach(backend::publish);

                assertThat(List.of(next(), next(), next())).containsExactlyInAnyOrderElementsOf(sent);
            } finally {
                backend.stopListening();
                throughProxy.destroy();
            }
        }
    }

    @Test
    @DisplayName("A subscriber hears events again when the broker comes back empty")
    void aSubscriberHearsEventsAgainWhenTheBrokerComesBackEmpty() throws Exception {
        backend.subscribe(name, ContentCaptured.class, inbox::add);

        broker("rabbitmqctl", "stop_app");
        broker("rabbitmqctl", "reset");
        broker("rabbitmqctl", "start_app");

        await().atMost(Duration.ofSeconds(WAIT_SECONDS)).ignoreExceptions().until(() -> {
            backend.publish(aCapture());
            return inbox.poll(1, TimeUnit.SECONDS) != null;
        });
    }

    @Test
    @DisplayName("An event handled while the broker is short of disk is not handled again after a restart")
    void anEventHandledWhileTheBrokerIsShortOfDiskIsNotHandledAgain() throws Exception {
        backend.subscribe(name, ContentCaptured.class, event -> {
            inbox.add(event);
            finish.acquireUninterruptibly();
        });
        var handled = aCapture();
        var published = aCapture();
        backend.publish(handled);
        assertThat(next()).isEqualTo(handled);

        broker("rabbitmqctl", "set_disk_free_limit", "1000000000000000");
        try {
            // It is a connection that publishes which the broker stops reading.
            var publishing = CompletableFuture.runAsync(() -> backend.publish(published));
            Thread.sleep(500);
            finish.release(100);
            Thread.sleep(1_000);
            backend.stopListening();
            backend = newBackend();
            backend.subscribe(name, ContentCaptured.class, inbox::add);
            broker("rabbitmqctl", "set_disk_free_limit", "50000000");
            publishing.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            broker("rabbitmqctl", "set_disk_free_limit", "50000000");
        }

        assertThat(next()).isEqualTo(published);
        assertThat(inbox.poll(2, TimeUnit.SECONDS)).as("a repeat").isNull();
    }

    @Test
    @DisplayName("Two subscribers cannot share a name")
    void twoSubscribersCannotShareAName() {
        backend.subscribe(name, ContentCaptured.class, inbox::add);

        assertThatThrownBy(() -> backend.subscribe(name, ContentCaptured.class, inbox::add))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(name);
    }

    private RabbitEventBus newBackend() {
        return new RabbitEventBus(
                rabbitTemplate, amqpAdmin, connectionFactory, messageConverter, exchange, startedEvents, failedEvents);
    }

    private void fail(ContentCaptured event) {
        inbox.add(event);
        throw new IllegalStateException("the LLM is down");
    }

    private static ContentCaptured aCapture() {
        return ContentCaptured.builder()
                .pipelineId("default")
                .chainId(ChainId.next())
                .content(CapturedContent.builder()
                        .sourceUri("memory://recordings/refinement.mp4")
                        .title("Sprint Refinement 2026-10-08")
                        .contentType("Sprint Refinement")
                        .transcript("We agreed the login bug is a duplicate.")
                        .platformSummary("Login bug closed as duplicate.")
                        .build())
                .build();
    }

    /** For longer than SQLite waits by itself. */
    private void finishWhileTheDatabaseIsLocked() throws Exception {
        try (var other = DriverManager.getConnection(databaseUrl);
                var statement = other.createStatement()) {
            statement.execute("BEGIN IMMEDIATE");
            finish.release(100);
            Thread.sleep(8_000);
            statement.execute("ROLLBACK");
        }
    }

    private static KnowledgeStored aNote() {
        var captured = aCapture();
        return KnowledgeStored.builder()
                .pipelineId("default")
                .chainId(captured.chainId())
                .knowledge(Knowledge.builder()
                        .page(PageReference.builder().id("a.md").location("a").build())
                        .content(captured.content())
                        .summary(Summary.builder()
                                .text("Fixed.")
                                .producedBy(new Provenance("test", "test"))
                                .promptVersion(1)
                                .build())
                        .build())
                .build();
    }

    private ContentCaptured next() throws InterruptedException {
        var event = inbox.poll(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(event).as("no event arrived within " + WAIT_SECONDS + "s").isNotNull();
        return event;
    }

    private Message nextFailed() {
        return await().atMost(Duration.ofSeconds(WAIT_SECONDS))
                .ignoreExceptionsInstanceOf(AmqpException.class)
                .until(() -> rabbitTemplate.receive(RabbitEventBus.FAILED_QUEUE), message -> message != null);
    }

    /** Reaches only this test's queue. Set before subscribing: it is read as a consumer attaches. */
    private void setPolicy(String definition) throws Exception {
        broker("rabbitmqctl", "set_policy", name, "^cka.subscriber." + name + "$", definition);
    }

    private static void setDeadLetterRetry(int millis) throws Exception {
        broker(
                "rabbitmqctl",
                "eval",
                "application:set_env(rabbit, dead_letter_worker_publisher_confirm_timeout, " + millis + ").");
    }

    /** The broker hands the next event over, and the connection goes before anything reads it. */
    private void takeWithoutHandling() throws Exception {
        var dying = new CachingConnectionFactory(BROKER.getHost(), BROKER.getAmqpPort());
        dying.setUsername(BROKER.getAdminUsername());
        dying.setPassword(BROKER.getAdminPassword());
        try (var channel = dying.createConnection().createChannel(false)) {
            await().atMost(Duration.ofSeconds(WAIT_SECONDS))
                    .until(() -> channel.basicGet("cka.subscriber." + name, false) != null);
        } finally {
            dying.destroy();
        }
    }

    private void killBroker() {
        docker().killContainerCmd(BROKER.getContainerId()).exec();
        docker().startContainerCmd(BROKER.getContainerId()).exec();
    }

    private static void restartBroker() {
        docker().restartContainerCmd(BROKER.getContainerId()).exec();
    }

    private void awaitBroker() {
        await().atMost(Duration.ofSeconds(WAIT_SECONDS))
                .ignoreExceptions()
                .until(() -> rabbitTemplate.execute(channel -> channel.isOpen()));
    }

    private static DockerClient docker() {
        return BROKER.getDockerClient();
    }

    private static String broker(String... command) throws Exception {
        var result = BROKER.execInContainer(command);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        return result.getStdout();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Docker gives a restarted container a new random port, and the backend would never find it. */
    private static RabbitMQContainer brokerThatKeepsItsPort() {
        try (var free = new ServerSocket(0)) {
            var broker = new RabbitMQContainer("rabbitmq:4.4-management-alpine");
            broker.setPortBindings(List.of(free.getLocalPort() + ":5672"));
            return broker;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
