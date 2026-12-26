package com.cka.provider.eventbus;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cka.core.event.KnowledgeStored;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/** Apart from {@link RabbitEventBusTest}, which needs a broker that answers. */
@DisplayName("Subscribing while the broker is away")
class SubscribeAgainTest {

    @Test
    @DisplayName("One that failed can be tried again, because settings can change while CKA runs (T25)")
    void canBeTriedAgain() {
        var broker = mock(AmqpAdmin.class);
        when(broker.declareQueue(any())).thenThrow(new IllegalStateException("No broker"));
        var bus = new RabbitEventBus(
                mock(RabbitTemplate.class), broker, null, null, new TopicExchange("cka"), null, null);

        for (var attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> bus.subscribe("action", KnowledgeStored.class, _ -> {}))
                    .hasMessage("No broker");
        }

        // Declared, and then the listener cannot start: it was given no connections.
        var unconnected = new RabbitEventBus(
                mock(RabbitTemplate.class), mock(AmqpAdmin.class), null, null, new TopicExchange("cka"), null, null);
        for (var attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> unconnected.subscribe("action", KnowledgeStored.class, _ -> {}))
                    .hasMessageContaining("ConnectionFactory");
        }
    }
}
