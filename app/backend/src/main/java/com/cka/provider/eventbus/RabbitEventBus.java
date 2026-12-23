package com.cka.provider.eventbus;

import com.cka.core.event.PipelineEvent;
import com.cka.provider.ProviderHealth;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.ImmediateRequeueAmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Base64UrlNamingStrategy;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * The event bus on RabbitMQ (PRD 8.1): the real broker every handoff in the pipeline travels
 * through, so no stage and no provider holds a reference to the next.
 *
 * <p>Routing keys are {@code cka.event.<EventSimpleName>}. A subscriber to one event binds that
 * key exactly; a subscriber to the sealed {@code PipelineEvent} binds {@code cka.event.*} and
 * receives all six, which is what keeps {@code AuditTrail} working against a broker that has
 * no notion of a type hierarchy.
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "cka.provider", name = "eventbus", havingValue = "rabbitmq")
public class RabbitEventBus implements EventBus {

    static final String EXCHANGE = "cka.events";
    /** Events a named subscriber could not handle, kept for a person to look at. */
    static final String FAILED_QUEUE = "cka.failed";

    private static final Duration FAILED_EVENTS_KEPT = Duration.ofDays(14);
    private static final long CONFIRM_TIMEOUT_SECONDS = 10;
    private static final long DATABASE_RETRY_MILLIS = 2_000;
    private static final String QUEUE_PREFIX = "cka.subscriber.";
    private static final String ROUTING_PREFIX = "cka.event.";

    private static final int UNUSED_QUEUE_MILLIS = 1_800_000;

    private final RabbitTemplate rabbitTemplate;
    private final AmqpAdmin amqpAdmin;
    private final ConnectionFactory connectionFactory;
    private final MessageConverter messageConverter;
    private final TopicExchange exchange;
    private final StartedEvents startedEvents;
    // Written at startup, read by the shutdown thread and by health checks.
    private final List<SimpleMessageListenerContainer> containers = new CopyOnWriteArrayList<>();
    private final Set<String> names = ConcurrentHashMap.newKeySet();

    RabbitEventBus(
            RabbitTemplate rabbitTemplate,
            AmqpAdmin amqpAdmin,
            ConnectionFactory connectionFactory,
            MessageConverter messageConverter,
            TopicExchange exchange,
            StartedEvents startedEvents) {
        this.rabbitTemplate = rabbitTemplate;
        this.amqpAdmin = amqpAdmin;
        this.connectionFactory = connectionFactory;
        this.messageConverter = messageConverter;
        this.exchange = exchange;
        this.startedEvents = startedEvents;
        // A queue is gone after an outage longer than its expiry, or if the broker comes back empty.
        // Without this every subscriber then stayed deaf until the backend restarted, while
        // publishing went on working.
        if (amqpAdmin instanceof RabbitAdmin admin) {
            admin.setRedeclareManualDeclarations(true);
        }
        // When its disk or memory runs low, the broker stops reading any connection that publishes.
        // On a shared one it would not read that an event was handled either, and would repeat it.
        rabbitTemplate.setUsePublisherConnection(true);
    }

    /**
     * Declares the exchange at startup rather than waiting for the first subscriber.
     *
     * <p>Two reasons. An event published before anything has subscribed would otherwise go to an
     * exchange that does not exist yet, and AMQP drops that silently — no error at the publisher,
     * no message. And a broker that is unreachable, or credentials that are wrong, should be
     * visible at boot rather than at whatever hour the first recording lands.
     *
     * <p>Failure is logged, not thrown. The backend stays up and reports the problem through
     * {@link #checkHealth()}; taking the whole application down because one provider is
     * unreachable is the same mistake as letting it fail the container healthcheck.
     */
    @PostConstruct
    void declareExchange() {
        try {
            amqpAdmin.declareExchange(exchange);
        } catch (Exception e) {
            log.warn("Could not declare the {} exchange at startup: {}", EXCHANGE, e.getMessage());
        }
    }

    @Override
    public void publish(PipelineEvent event) {
        var confirmation = new CorrelationData();
        rabbitTemplate.convertAndSend(EXCHANGE, routingKey(event.getClass()), event, confirmation);
        // Without the wait, an event sent as the broker fails is gone and the caller never knows.
        // With it, an event reported as failed may still have reached some subscribers, or all.
        if (!confirmed(confirmation)) {
            throw new UnconfirmedException(describeBroker() + " did not confirm a "
                    + event.getClass().getSimpleName() + " [chain " + event.chainId() + "]");
        }
    }

    // Not RabbitTemplate.waitForConfirmsOrDie: when it gives up it closes the channel, which waits
    // for the same silent broker, so a ten-second limit took over two minutes.
    private static boolean confirmed(CorrelationData confirmation) {
        try {
            return confirmation
                    .getFuture()
                    .get(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .ack();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException e) {
            return false;
        }
    }

    @Override
    public <E extends PipelineEvent> void subscribe(Class<E> type, Consumer<? super E> handler) {
        // Each subscriber gets its own queue, which is what makes this publish/subscribe rather
        // than a work queue: sharing one would have the broker hand each event to whichever
        // subscriber was free, so the knowledge provider and the audit trail would see roughly
        // half the pipeline each.
        //
        // Randomly named, so the interface needs no subscriber identity to name one with. It
        // expires once nobody has listened for as long as the broker waits for one event, so a
        // restart does not leave queues behind filling with events nobody will read. Not
        // exclusive: when only this end notices a lost connection, the broker keeps the queue for
        // the old one and refuses the new, and Spring then stops the subscriber for good. Not
        // auto-deleting: a failed channel alone would delete it and what is waiting in it. Durable
        // only because RabbitMQ 4.4 refuses a queue that is neither durable nor exclusive. An
        // event published while the app is down is still lost, which is what the named subscribe
        // below is for.
        var queue = QueueBuilder.durable(Base64UrlNamingStrategy.DEFAULT.generateName())
                .expires(UNUSED_QUEUE_MILLIS)
                .build();
        // In memory is enough: the queue is new at every start, so nothing older arrives on it.
        Set<String> started = ConcurrentHashMap.newKeySet();
        listen(queue, type, started::add, handler);
    }

    @Override
    public <E extends PipelineEvent> void subscribe(String name, Class<E> type, Consumer<? super E> handler) {
        if (!names.add(name)) {
            throw new IllegalArgumentException(
                    "Two subscribers are called " + name + ", so each would get only half the events");
        }
        amqpAdmin.declareQueue(QueueBuilder.durable(FAILED_QUEUE)
                .ttl((int) FAILED_EVENTS_KEPT.toMillis())
                .build());
        // Quorum, so that an event sent again and again to connections that die is set aside in the
        // end: RabbitMQ allows 20. How often one is *started* is counted in the database.
        //
        // The last two settings go together. They keep an event here until the failed queue has
        // confirmed it; by default the broker deletes it first and hopes.
        //
        // The broker refuses to redeclare a queue with different settings, so changing any of
        // these needs the old queues drained and deleted first.
        var queue = QueueBuilder.durable(QUEUE_PREFIX + name)
                .quorum()
                .deadLetterExchange("")
                .deadLetterRoutingKey(FAILED_QUEUE)
                .withArgument("x-dead-letter-strategy", "at-least-once")
                .overflow(QueueBuilder.Overflow.rejectPublish)
                .build();
        try {
            startedEvents.forgetOld();
        } catch (DataAccessException e) {
            // Only tidying, and the next start does it again. Not worth stopping the backend for.
            log.warn("Could not delete old records of started events: {}", e.getMessage());
        }
        listen(queue, type, messageId -> mayStart(name, messageId), handler);
    }

    /** Puts the event back if the database cannot be written: nobody has begun it, so it has not failed. */
    private boolean mayStart(String name, String messageId) {
        try {
            return startedEvents.mayStart(name, messageId);
        } catch (DataAccessException e) {
            // The broker gives it out again at once.
            try {
                Thread.sleep(DATABASE_RETRY_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            throw new ImmediateRequeueAmqpException(
                    "Could not record that " + name + " is starting an event, so it waits", e);
        }
    }

    private <E extends PipelineEvent> void listen(
            Queue queue, Class<E> type, Predicate<String> mayStart, Consumer<? super E> handler) {
        amqpAdmin.declareQueue(queue);
        amqpAdmin.declareBinding(BindingBuilder.bind(queue).to(exchange).with(bindingPattern(type)));

        // Declared and bound before the listener starts, deliberately. The binding is what makes
        // the broker keep an event, so anything published from here on is held in the queue even
        // if the consumer is still attaching — without which subscribe() would be racy and every
        // test using it intermittently flaky.
        var container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueues(queue);
        container.setMessageListener(message -> {
            // An event cut off part-way is given out again, and handling it without end could pay
            // for the same summary each time. RabbitMQ's "redelivered" flag and delivery count
            // cannot tell: both also cover events sent to a connection that nobody was reading.
            // One published from outside CKA may have no ID, and is handled.
            var id = message.getMessageProperties().getMessageId();
            if (id != null && !mayStart.test(id)) {
                throw new AmqpRejectAndDontRequeueException(
                        "A " + type.getSimpleName() + " was cut off too often to try again");
            }
            var event = messageConverter.fromMessage(message);
            if (type.isInstance(event)) {
                handler.accept(type.cast(event));
            } else {
                log.warn("Ignoring {} delivered to a {} subscriber", event.getClass(), type);
            }
        });
        // One at a time. The default hands over 250 at once and each waits unacknowledged behind
        // the ones before it, so a named subscriber's backlog taking longer than the broker's
        // 30-minute limit has events taken back while they wait, then handled twice.
        container.setPrefetchCount(1);
        // A handler that throws has its event rejected, not put back. The container's default is
        // to requeue, and the broker redelivers at once, so a failing summarise was retried back
        // to back — a paid LLM call each time, for as long as the failure lasted. A named
        // subscriber's event goes to the failed queue. Anyone else's is dropped: the meeting
        // stays captured and never stored, where a person can see it and retry it.
        container.setDefaultRequeueRejected(false);
        // start() runs afterPropertiesSet() itself if it has not already run, so there is no
        // manual initialisation to make here.
        container.start();
        containers.add(container);
    }

    /** Down when a subscriber has stopped, too: publishing can work while nobody is listening. */
    @Override
    public ProviderHealth checkHealth() {
        var deaf = containers.stream()
                .filter(container -> container.getActiveConsumerCount() == 0)
                .count();
        if (deaf > 0) {
            return ProviderHealth.down(
                    deaf + " of " + containers.size() + " subscribers are not listening to " + describeBroker());
        }
        try {
            // A channel on the shared connection, rather than opening one of our own: it is the
            // same path publishing uses, so this reports on what the pipeline actually depends on.
            var open = rabbitTemplate.execute(channel -> channel.isOpen());
            return Boolean.TRUE.equals(open)
                    ? ProviderHealth.up("connected to " + describeBroker())
                    : ProviderHealth.down("channel to " + describeBroker() + " is closed");
        } catch (Exception e) {
            return ProviderHealth.down("cannot reach " + describeBroker() + ": " + e.getMessage());
        }
    }

    @PreDestroy
    void stopListening() {
        containers.forEach(SimpleMessageListenerContainer::stop);
    }

    private String describeBroker() {
        return connectionFactory.getHost() + ":" + connectionFactory.getPort();
    }

    /** The key an event is published with. */
    static String routingKey(Class<? extends PipelineEvent> type) {
        return ROUTING_PREFIX + type.getSimpleName();
    }

    /**
     * The pattern a subscriber binds with. {@code *} matches exactly one segment, so the sealed
     * parent matches every event and nothing else on the exchange.
     */
    static String bindingPattern(Class<? extends PipelineEvent> type) {
        return type.equals(PipelineEvent.class) ? ROUTING_PREFIX + "*" : routingKey(type);
    }
}
