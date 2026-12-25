package com.cka.provider.llm;

import dev.langchain4j.model.chat.ChatModel;
import org.springframework.core.env.PropertyResolver;

/** Connects to the model that the settings under {@code cka.llm} describe. Nothing is sent until it is asked. */
@FunctionalInterface
public interface ChatModels {

    ChatModel create(PropertyResolver settings);
}
