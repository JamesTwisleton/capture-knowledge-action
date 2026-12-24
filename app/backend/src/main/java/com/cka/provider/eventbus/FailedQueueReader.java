package com.cka.provider.eventbus;

import lombok.RequiredArgsConstructor;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Moves what RabbitMQ set aside in {@code cka.failed} into {@link FailedEvents}, where people see it (T17).
 * RabbitMQ deletes a message only once its row is saved. Usually the row is there already, with the reason;
 * it is not if RabbitMQ itself gave up on the event, or CKA was stopped before it could save one.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "cka.provider", name = "eventbus", havingValue = "rabbitmq")
public class FailedQueueReader {

    private final AmqpAdmin amqpAdmin;
    private final ConnectionFactory connectionFactory;
    private final FailedEvents failed;
    private volatile SimpleMessageListenerContainer container;

    public void start() {
        amqpAdmin.declareQueue(RabbitEventBus.failedQueue());
        container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(RabbitEventBus.FAILED_QUEUE);
        container.setPrefetchCount(1);
        container.setMessageListener(this::keep);
        container.start();
    }

    void keep(Message message) {
        var queue = message.getMessageProperties().getHeaders().getOrDefault("x-first-death-queue", "unknown");
        var subscriber = queue.toString().replace(RabbitEventBus.QUEUE_PREFIX, "");
        // Waits while the database is locked, and RabbitMQ keeps the message until this returns.
        failed.add(subscriber, message, new IllegalStateException("CKA could not finish this. Its log says why"));
    }

    @EventListener(ContextClosedEvent.class)
    public void stop() {
        if (container != null) {
            container.stop();
        }
    }
}
