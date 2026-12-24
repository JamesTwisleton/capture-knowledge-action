package com.cka.provider.eventbus;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.ImmediateRequeueAmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Moves what RabbitMQ set aside in {@code cka.failed} into {@link FailedEvents}, where people see it (T17).
 * RabbitMQ deletes a message only once its row is saved. Usually the row is there already, with the reason;
 * it is not if the database could not be written, or if RabbitMQ itself gave up on the event.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "cka.provider", name = "eventbus", havingValue = "rabbitmq")
public class FailedQueueReader {

    private static final long DATABASE_RETRY_MILLIS = 2_000;

    private final AmqpAdmin amqpAdmin;
    private final ConnectionFactory connectionFactory;
    private final FailedEvents failed;
    private volatile SimpleMessageListenerContainer container;

    public void start() {
        amqpAdmin.declareQueue(RabbitEventBus.failedQueue());
        container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(RabbitEventBus.FAILED_QUEUE);
        // Somebody deleting the queue must not end this for good.
        container.setMissingQueuesFatal(false);
        container.setPrefetchCount(1);
        container.setMessageListener(this::keep);
        container.start();
    }

    void keep(Message message) {
        var queue = message.getMessageProperties().<String>getHeader("x-first-death-queue");
        var subscriber = queue == null ? "unknown" : queue.replace(RabbitEventBus.QUEUE_PREFIX, "");
        try {
            failed.add(subscriber, message, new IllegalStateException("CKA could not finish this. Its log says why"));
        } catch (DataAccessException e) {
            log.warn(
                    "Could not save a failed event, so it stays in {}: {}",
                    RabbitEventBus.FAILED_QUEUE,
                    e.getMessage());
            // The broker gives it out again at once.
            try {
                Thread.sleep(DATABASE_RETRY_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            throw new ImmediateRequeueAmqpException("The failed event is not saved yet", e);
        }
    }

    @EventListener(ContextClosedEvent.class)
    public void stop() {
        if (container != null) {
            container.stop();
        }
    }
}
