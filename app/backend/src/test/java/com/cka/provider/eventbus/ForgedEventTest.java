package com.cka.provider.eventbus;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

/** Somebody who has the broker's password can name any type in a message. */
class ForgedEventTest {

    @ParameterizedTest
    @DisplayName("A message can become one of CKA's own events, and no other object")
    @ValueSource(
            strings = {
                "org.springframework.context.support.FileSystemXmlApplicationContext",
                "com.cka.core.WorkItem",
                "javax.sql.DataSource"
            })
    void onlyCkasOwnEvents(String type) {
        var configuration = new RabbitEventBusConfiguration();
        var mapper = configuration.pipelineEventClassMapper();
        mapper.afterPropertiesSet();
        var forged = new MessageProperties();
        forged.setContentType("application/json");
        forged.setHeader("__TypeId__", type);

        assertThatThrownBy(() -> configuration
                        .pipelineEventMessageConverter(mapper)
                        .fromMessage(new Message("{}".getBytes(), forged)))
                .hasMessageContaining("not in the trusted packages");
    }
}
