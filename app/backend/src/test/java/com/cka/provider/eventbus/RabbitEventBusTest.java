package com.cka.provider.eventbus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.event.ActionApplied;
import com.cka.core.event.ActionFailed;
import com.cka.core.event.ActionProposed;
import com.cka.core.event.ContentCaptured;
import com.cka.core.event.ContentSummarised;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.ChannelCallback;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * T07's acceptance criterion: a test publishes a fake event and a subscriber receives it via
 * the real broker.
 *
 * <p>Against a real RabbitMQ, not the in-memory bus, because the three things that can differ
 * between them are exactly the three things worth proving — the event survives being
 * serialised and read back, routing delivers it to the right subscribers and no others, and
 * delivery is asynchronous rather than finished by the time {@code publish} returns.
 *
 * <p>One container is shared by every test here: starting a broker costs seconds, and nothing
 * below depends on a clean one, since each test subscribes to its own fresh queue. That holds
 * only while these run sequentially, which is JUnit's default and is not overridden anywhere —
 * a wildcard subscriber would otherwise collect events published by whatever ran beside it.
 */
// No production pipeline stage may run here. This test publishes one of every event through a
// real broker, and a wired stage is a second subscriber it did not ask for: KnowledgeStage
// consumes a content-summarised event, writes a note into the repository's vault, and publishes
// a knowledge-stored event of its own — which a wildcard subscriber then collects, failing
// whenever delivery wins the race. The providers that start stages are switched off by name
// rather than relying on their shipped defaults, so a ticket that turns another one on by
// default does not quietly reintroduce it.
@SpringBootTest(
        properties = {
            "cka.provider.capture=none",
            "cka.provider.knowledge=none",
            "cka.provider.llm=none",
            "cka.provider.decision=none",
            "cka.provider.audit=none"
        })
@Testcontainers
@DisplayName("Events reach their subscribers through a real broker")
class RabbitEventBusTest {

    @Container
    @ServiceConnection
    static final RabbitMQContainer BROKER = new RabbitMQContainer("rabbitmq:3-management-alpine");

    /** Generous: it covers a cold broker and a container still attaching its consumer. */
    private static final int WAIT_SECONDS = 15;

    private static final Provenance LLM =
            Provenance.builder().provider("test-llm").model("test-model").build();
    private static final CapturedContent REFINEMENT = CapturedContent.builder()
            .sourceUri("memory://recordings/refinement.mp4")
            .title("Sprint Refinement 2026-10-08")
            .contentType("Sprint Refinement")
            .transcript("We agreed the login bug is a duplicate.")
            .platformSummary("Login bug closed as duplicate.")
            .build();
    private static final Summary SUMMARY = Summary.builder()
            .text("Decided: a duplicate.")
            .producedBy(LLM)
            .promptVersion(1)
            .build();
    private static final Knowledge KNOWLEDGE = Knowledge.builder()
            .page(PageReference.builder()
                    .id("refinement.md")
                    .location("memory://vault/refinement.md")
                    .build())
            .content(REFINEMENT)
            .summary(SUMMARY)
            .build();
    private static final Action ACTION = Action.builder()
            .type(ActionType.CLOSE)
            .workItemId("CKA-42")
            .excerpt("We agreed the login bug is a duplicate.")
            .confidence(0.92)
            .threshold(0.9)
            .decidedBy(LLM)
            .build();

    /**
     * One populated example of every event {@link PipelineEvent} permits, in the order the
     * pipeline produces them. Declared after the records above because static initialisers run
     * in declaration order.
     *
     * <p>Both the round trip and the wildcard test are driven from this list rather than from a
     * hand-picked event or two, because the converter maps types one at a time: a record whose
     * shape Jackson cannot handle breaks only its own kind, and the five that still work say
     * nothing about the sixth. {@link #everyKindOfEventHasAnExample()} is what keeps the list
     * honest when a seventh event is added.
     */
    private static final List<PipelineEvent> EVERY_KIND_OF_EVENT = List.of(
            ContentCaptured.builder()
                    .pipelineId("default")
                    .chainId(ChainId.next())
                    .content(REFINEMENT)
                    .build(),
            ContentSummarised.builder()
                    .pipelineId("default")
                    .chainId(ChainId.next())
                    .content(REFINEMENT)
                    .summary(SUMMARY)
                    .build(),
            KnowledgeStored.builder()
                    .pipelineId("default")
                    .chainId(ChainId.next())
                    .knowledge(KNOWLEDGE)
                    .build(),
            ActionProposed.builder()
                    .pipelineId("default")
                    .chainId(ChainId.next())
                    .action(ACTION)
                    .build(),
            ActionApplied.builder()
                    .pipelineId("default")
                    .chainId(ChainId.next())
                    .action(ACTION)
                    .build(),
            ActionFailed.builder()
                    .pipelineId("default")
                    .chainId(ChainId.next())
                    .action(ACTION)
                    .error("the tracker rejected the transition")
                    .build());

    @Autowired
    private EventBus bus;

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
    private ApplicationContext applicationContext;

    /** Named by type, because a record's {@code toString} is the whole payload. */
    static Stream<Named<PipelineEvent>> everyKindOfEvent() {
        return EVERY_KIND_OF_EVENT.stream()
                .map(event -> Named.of(event.getClass().getSimpleName(), event));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("everyKindOfEvent")
    @DisplayName("An event published to the broker comes back to a subscriber unchanged")
    void anEventPublishedToTheBrokerComesBackToASubscriberUnchanged(PipelineEvent published) throws Exception {
        // Its own concrete type, so this proves the exact routing key as well as the round trip.
        var inbox = subscribeTo(published.getClass());

        bus.publish(published);

        // Equality across the whole record is the point: it only holds if every field survived
        // the round trip through JSON, including the nested records and the chain id.
        assertThat(next(inbox)).isEqualTo(published);
    }

    @Test
    @DisplayName("Every kind of event the pipeline can publish has an example above")
    void everyKindOfEventHasAnExample() {
        // The guard that makes "every kind" true rather than a claim about whichever events
        // happened to be written here first. The class mapper derives its type ids from the
        // permitted subclasses, so a seventh event is published and routed the moment it
        // compiles — and would reach the broker having never been serialised by a test.
        assertThat(EVERY_KIND_OF_EVENT.stream().<Class<?>>map(Object::getClass))
                .as("add an example to EVERY_KIND_OF_EVENT for every event PipelineEvent permits")
                .containsExactlyInAnyOrder(PipelineEvent.class.getPermittedSubclasses());
    }

    @Test
    @DisplayName("Subscribing to the sealed parent receives every kind of event")
    void subscribingToTheSealedParentReceivesEveryKindOfEvent() throws Exception {
        // What AuditTrail depends on. In memory it falls out of Class.isInstance; a broker has
        // no type hierarchy, so it has to be a wildcard binding — and since one pattern stands
        // in for all six, publishing every kind is what proves the pattern matches every kind.
        var inbox = subscribeTo(PipelineEvent.class);

        EVERY_KIND_OF_EVENT.forEach(bus::publish);

        // In publish order, which one publishing thread, one channel, one queue and one consumer
        // is the arrangement AMQP guarantees.
        var received = new ArrayList<PipelineEvent>();
        for (var _ : EVERY_KIND_OF_EVENT) {
            received.add(next(inbox));
        }
        assertThat(received).containsExactlyElementsOf(EVERY_KIND_OF_EVENT);
    }

    @Test
    @DisplayName("A subscriber is not sent events of other kinds")
    void aSubscriberIsNotSentEventsOfOtherKinds() throws Exception {
        var contentInbox = subscribeTo(ContentCaptured.class);
        // Subscribed second and published to second, so that receiving this one proves the
        // broker got that far — leaving an empty content inbox as evidence of filtering rather
        // than of a message still in flight.
        var parentInbox = subscribeTo(PipelineEvent.class);
        var stored = KnowledgeStored.builder()
                .pipelineId("default")
                .chainId(ChainId.next())
                .knowledge(KNOWLEDGE)
                .build();

        bus.publish(stored);

        assertThat(next(parentInbox)).isEqualTo(stored);
        assertThat(contentInbox).isEmpty();
    }

    @Test
    @DisplayName("Every subscriber gets its own copy of an event")
    void everySubscriberGetsItsOwnCopyOfAnEvent() throws Exception {
        // Publish/subscribe, not a work queue: two subscribers of the same type must each get
        // the event, rather than the broker handing it to whichever is free.
        var first = subscribeTo(ContentCaptured.class);
        var second = subscribeTo(ContentCaptured.class);
        var published = ContentCaptured.builder()
                .pipelineId("default")
                .chainId(ChainId.next())
                .content(REFINEMENT)
                .build();

        bus.publish(published);

        assertThat(next(first)).isEqualTo(published);
        assertThat(next(second)).isEqualTo(published);
    }

    @Test
    @DisplayName("An event its subscriber throws on is dropped, not delivered again")
    void anEventItsSubscriberThrowsOnIsDroppedNotDeliveredAgain() throws Exception {
        // A summarise that fails would otherwise be retried by the broker as fast as it can
        // redeliver: a paid LLM call each time, back to back, for as long as the failure lasts.
        // Dropped instead, the meeting is left captured and never stored, which is the list a
        // person retries from (UnstoredCapturesController).
        BlockingQueue<ContentCaptured> inbox = new LinkedBlockingQueue<>();
        bus.subscribe(ContentCaptured.class, event -> {
            inbox.add(event);
            throw new IllegalStateException("the LLM is down");
        });
        var failing = ContentCaptured.builder()
                .pipelineId("default")
                .chainId(ChainId.next())
                .content(REFINEMENT)
                .build();

        bus.publish(failing);

        assertThat(next(inbox)).isEqualTo(failing);
        // A redelivery to a handler that fails at once is back within milliseconds — over a
        // thousand a second before the fix — so a second of silence is not a race.
        assertThat(inbox.poll(1, TimeUnit.SECONDS)).isNull();
    }

    @Test
    @DisplayName("An event published from outside CKA, with no ID of its own, is still handled")
    void anEventWithNoIdIsStillHandled() throws Exception {
        // RabbitMQ's own console sends one like this, and so does the vault's acceptance check.
        var inbox = subscribeTo(ContentCaptured.class);
        // Two, because the first would be handled even if every missing ID counted as the same one.
        for (var published : List.of(aCapture(), aCapture())) {
            rabbitTemplate.convertAndSend(
                    exchange.getName(), RabbitEventBus.routingKey(ContentCaptured.class), published, message -> {
                        message.getMessageProperties().setMessageId(null);
                        return message;
                    });

            assertThat(next(inbox)).isEqualTo(published);
        }
    }

    @Test
    @DisplayName("A backlog that outlasts the broker's patience is still handled, once each")
    void aBacklogThatOutlastsTheBrokersPatienceIsStillHandled() throws Exception {
        // RabbitMQ closes a channel holding a message unacknowledged for 30 minutes, which a
        // folder of old meetings reaches when all are handed over at once and summarised one by
        // one. The limit is cut to two seconds here, and the backlog takes four.
        setBrokerPatience(2_000);
        try {
            BlockingQueue<ContentCaptured> inbox = new LinkedBlockingQueue<>();
            bus.subscribe(ContentCaptured.class, event -> {
                inbox.add(event);
                sleep(800);
            });
            var backlog = Stream.generate(RabbitEventBusTest::aCapture).limit(5).toList();

            backlog.forEach(bus::publish);

            var handled = new ArrayList<ContentCaptured>();
            for (var _ : backlog) {
                handled.add(next(inbox));
            }
            assertThat(handled).containsExactlyElementsOf(backlog);
            assertThat(inbox.poll(3, TimeUnit.SECONDS)).as("nothing twice").isNull();
        } finally {
            setBrokerPatience(1_800_000);
        }
    }

    @Test
    @DisplayName("One event that takes too long does not lose the ones waiting behind it")
    void oneSlowEventDoesNotLoseTheOnesBehindIt() throws Exception {
        // The broker closes the channel under the slow one. A queue that is deleted with its
        // consumer would take the second event with it, and nothing would subscribe again.
        setBrokerPatience(1_000);
        try {
            BlockingQueue<ContentCaptured> inbox = new LinkedBlockingQueue<>();
            var slow = aCapture();
            var waiting = aCapture();
            var slowOnes = new AtomicInteger();
            bus.subscribe(ContentCaptured.class, event -> {
                if (event.equals(slow)) {
                    slowOnes.incrementAndGet();
                    sleep(5_000);
                }
                inbox.add(event);
            });

            bus.publish(slow);
            bus.publish(waiting);

            assertThat(next(inbox)).isEqualTo(slow);
            // The broker hands the slow one out again first. Handled again, it would outrun the
            // limit again, and be paid for each time without end.
            assertThat(next(inbox)).isEqualTo(waiting);
            assertThat(inbox.poll(7, TimeUnit.SECONDS)).isNull();
            assertThat(slowOnes).hasValue(1);
        } finally {
            setBrokerPatience(1_800_000);
        }
    }

    @Test
    @DisplayName("Subscribers hear events again after the connection to the broker is lost")
    void subscribersHearEventsAgainAfterTheConnectionIsLost() throws Exception {
        // A broker restart, or a laptop asleep long enough. Publishing always recovered, so the
        // watcher went on handing meetings to nobody.
        var inbox = subscribeTo(ContentCaptured.class);

        broker("rabbitmqctl", "close_all_connections", "test");

        // Published until one arrives: those sent while the connection is down are lost, which
        // is known. Staying deaf afterwards is what this is about.
        ContentCaptured heard = null;
        for (int attempt = 0; attempt < 30 && heard == null; attempt++) {
            try {
                bus.publish(aCapture());
            } catch (AmqpException stillDown) {
                // Tried again on the next turn.
            }
            heard = inbox.poll(1, TimeUnit.SECONDS);
        }
        assertThat(heard).as("an event after the connection was lost").isNotNull();
        healthIsUpWithin(WAIT_SECONDS);
    }

    @Test
    @DisplayName("Nothing is lost when only this end notices the connection is gone")
    void nothingIsLostWhenTheBrokerHasNotNoticed() throws Exception {
        // A network change. The broker still counts the old connection as alive, so it would
        // refuse a queue belonging to that connection alone, and it hands an event to the dead
        // consumer first, which comes back marked as redelivered though nobody has seen it.
        try (var link = new OwnConnection()) {
            link.proxy.closeClientSideOnly();
            await().atMost(Duration.ofSeconds(40))
                    .untilAsserted(() -> assertThat(link.bus.checkHealth().up()).isTrue());

            var published =
                    Stream.generate(RabbitEventBusTest::aCapture).limit(4).toList();
            published.forEach(bus::publish);

            var heard = new ArrayList<ContentCaptured>();
            for (var _ : published) {
                // What went to the dead consumer comes back only when the broker gives up on it.
                var event = link.inbox.poll(40, TimeUnit.SECONDS);
                assertThat(event).as("one of the four events").isNotNull();
                heard.add(event);
            }
            assertThat(heard).containsExactlyInAnyOrderElementsOf(published);
        }
    }

    @Test
    @DisplayName("Subscribers hear events again when their queue expired during a long outage")
    void subscribersHearEventsAgainWhenTheirQueueExpired() throws Exception {
        var before = queues();
        try (var link = new OwnConnection()) {
            var own = queues().stream().filter(queue -> !before.contains(queue)).toList();
            assertThat(own).singleElement().asString().contains("x-expires");
            link.proxy.refuse(true);
            link.proxy.closeClientSideOnly();
            // Stands in for thirty minutes of nobody listening.
            assertThat(amqpAdmin.deleteQueue(own.getFirst().split("\t")[0])).isTrue();
            link.proxy.refuse(false);

            ContentCaptured heard = null;
            for (int attempt = 0; attempt < 40 && heard == null; attempt++) {
                bus.publish(aCapture());
                heard = link.inbox.poll(1, TimeUnit.SECONDS);
            }
            assertThat(heard).as("an event after the queue was gone").isNotNull();
        }
    }

    /** Each queue as its name, a tab, and its arguments. */
    private static List<String> queues() throws Exception {
        return BROKER.execInContainer("rabbitmqctl", "-q", "--no-table-headers", "list_queues", "name", "arguments")
                .getStdout()
                .lines()
                .toList();
    }

    /** One subscriber whose connection a test can break without touching the shared one. */
    private final class OwnConnection implements AutoCloseable {
        private final HalfClosingProxy proxy = new HalfClosingProxy(BROKER.getHost(), BROKER.getAmqpPort());
        private final CachingConnectionFactory connection = new CachingConnectionFactory("localhost", proxy.port());
        private final BlockingQueue<ContentCaptured> inbox = new LinkedBlockingQueue<>();
        private final RabbitEventBus bus;

        OwnConnection() throws Exception {
            connection.setUsername(BROKER.getAdminUsername());
            connection.setPassword(BROKER.getAdminPassword());
            // The broker gives up on the dead connection after two of these, not two minutes. Long
            // enough that Spring would first give up on a queue the broker refuses, at 15 seconds.
            connection.setRequestedHeartBeat(12);
            // What Spring does for the bean. Without it nothing is declared again on reconnecting.
            var admin = new RabbitAdmin(connection);
            admin.setApplicationContext(applicationContext);
            admin.afterPropertiesSet();
            bus = new RabbitEventBus(new RabbitTemplate(connection), admin, connection, messageConverter, exchange);
            bus.subscribe(ContentCaptured.class, inbox::add);
        }

        @Override
        public void close() throws Exception {
            bus.stopListening();
            connection.destroy();
            proxy.close();
        }
    }

    @Test
    @DisplayName("The health check reports down when a subscriber has stopped listening")
    void theHealthCheckReportsDownWhenASubscriberHasStopped() {
        // Its own bus, because stopping the shared one would deafen every other test.
        var own = new RabbitEventBus(rabbitTemplate, amqpAdmin, connectionFactory, messageConverter, exchange);
        own.subscribe(ContentCaptured.class, _ -> {});
        assertThat(own.checkHealth().up()).isTrue();
        own.stopListening();

        // One stage still working must not hide the one that is not.
        own.subscribe(ContentSummarised.class, _ -> {});

        assertThat(own.checkHealth().up()).isFalse();
        assertThat(own.checkHealth().detail()).contains("1 of 2 subscribers");
        own.stopListening();
    }

    @Test
    @DisplayName("When the broker cannot be asked, what the failure says is not passed on")
    void aBrokerErrorIsNotQuoted() {
        var refused = mock(RabbitTemplate.class);
        when(refused.execute(any(ChannelCallback.class))).thenThrow(new AmqpException("refused cka:s3cret"));
        var own = new RabbitEventBus(refused, amqpAdmin, connectionFactory, messageConverter, exchange);

        assertThat(own.checkHealth().detail()).startsWith("cannot reach ").endsWith(": AmqpException");
    }

    @Test
    @DisplayName("The health check reports up while the broker is reachable")
    void theHealthCheckReportsUpWhileTheBrokerIsReachable() {
        healthIsUpWithin(WAIT_SECONDS);
    }

    /** Not at once: down is the right answer while subscribers reconnect after an earlier test. */
    private void healthIsUpWithin(int seconds) {
        await().atMost(Duration.ofSeconds(seconds))
                .untilAsserted(() -> assertThat(bus.checkHealth().up()).isTrue());
    }

    private static ContentCaptured aCapture() {
        return ContentCaptured.builder()
                .pipelineId("default")
                .chainId(ChainId.next())
                .content(REFINEMENT)
                .build();
    }

    /** How long the broker waits for an acknowledgement. */
    private void setBrokerPatience(int millis) throws Exception {
        broker("rabbitmqctl", "eval", "application:set_env(rabbit, consumer_timeout, " + millis + ").");
        // How often it looks. A minute by default, which this test cannot wait for.
        broker(
                "rabbitmqctl",
                "eval",
                "application:set_env(rabbit, channel_tick_interval, " + Math.min(millis, 60_000) / 4 + ").");
        // Both are read when a channel opens, and an idle one would otherwise be used again.
        ((CachingConnectionFactory) connectionFactory).resetConnection();
    }

    private static void broker(String... command) throws Exception {
        var result = BROKER.execInContainer(command);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private <E extends PipelineEvent> BlockingQueue<E> subscribeTo(Class<E> type) {
        BlockingQueue<E> inbox = new LinkedBlockingQueue<>();
        bus.subscribe(type, inbox::add);
        return inbox;
    }

    /** Fails the test rather than returning null when nothing arrives in time. */
    private <E extends PipelineEvent> E next(BlockingQueue<E> inbox) throws InterruptedException {
        var event = inbox.poll(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(event)
                .as("no event arrived within %ds".formatted(WAIT_SECONDS))
                .isNotNull();
        return event;
    }
}
