package com.cka.provider.eventbus;

import com.cka.core.event.PipelineEvent;
import com.cka.provider.ProviderHealth;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Base64UrlNamingStrategy;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
    private static final String ROUTING_PREFIX = "cka.event.";

    private static final int UNUSED_QUEUE_MILLIS = 1_800_000;

    private final RabbitTemplate rabbitTemplate;
    private final AmqpAdmin amqpAdmin;
    private final ConnectionFactory connectionFactory;
    private final MessageConverter messageConverter;
    private final TopicExchange exchange;
    // Written at startup, read by the shutdown thread and by health checks.
    private final List<SimpleMessageListenerContainer> containers = new CopyOnWriteArrayList<>();

    RabbitEventBus(
            RabbitTemplate rabbitTemplate,
            AmqpAdmin amqpAdmin,
            ConnectionFactory connectionFactory,
            MessageConverter messageConverter,
            TopicExchange exchange) {
        this.rabbitTemplate = rabbitTemplate;
        this.amqpAdmin = amqpAdmin;
        this.connectionFactory = connectionFactory;
        this.messageConverter = messageConverter;
        this.exchange = exchange;
        // A queue is gone after an outage longer than its expiry. Without this every subscriber
        // then stayed deaf until the backend restarted, while the watcher went on publishing.
        if (amqpAdmin instanceof RabbitAdmin admin) {
            admin.setRedeclareManualDeclarations(true);
        }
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
        rabbitTemplate.convertAndSend(EXCHANGE, routingKey(event.getClass()), event);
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
        // event published while the app is down is still lost; see AGENTS.md.
        var queue = QueueBuilder.durable(Base64UrlNamingStrategy.DEFAULT.generateName())
                .expires(UNUSED_QUEUE_MILLIS)
                .build();
        amqpAdmin.declareQueue(queue);
        amqpAdmin.declareBinding(BindingBuilder.bind(queue).to(exchange).with(bindingPattern(type)));

        // Declared and bound before the listener starts, deliberately. The binding is what makes
        // the broker keep an event, so anything published from here on is held in the queue even
        // if the consumer is still attaching — without which subscribe() would be racy and every
        // test using it intermittently flaky.
        var container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueues(queue);
        // In memory is enough: the queue is new at every start, so nothing older arrives on it.
        Set<String> started = ConcurrentHashMap.newKeySet();
        container.setMessageListener(message -> {
            // The broker repeats an event whose handler outran its limit. Handling it again could
            // pay for the same summary again, without end. Its own "redelivered" flag cannot tell:
            // that is also set on events sent to a connection nobody was reading, and on
            // everything still waiting after the broker crashes.
            // One published from outside CKA may have no ID, and is handled.
            var id = message.getMessageProperties().getMessageId();
            if (id != null && !started.add(id)) {
                log.warn(
                        "Dropped a {} event delivered a second time; if its meeting has no note, retry it",
                        type.getSimpleName());
                return;
            }
            var event = messageConverter.fromMessage(message);
            if (type.isInstance(event)) {
                handler.accept(type.cast(event));
            } else {
                log.warn("Ignoring {} delivered to a {} subscriber", event.getClass(), type);
            }
        });
        // One at a time. The default hands over 250 at once and each waits unacknowledged behind
        // the ones before it, so a backlog taking longer than the broker's 30-minute limit to
        // summarise had its channel closed and every waiting meeting dropped.
        container.setPrefetchCount(1);
        // A handler that throws has its event dropped, not put back. The container's default is
        // to requeue, and the broker redelivers at once, so a failing summarise was retried back
        // to back — a paid LLM call each time, for as long as the failure lasted. Dropped, the
        // meeting stays captured and never stored, where a person can see it and retry it.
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
