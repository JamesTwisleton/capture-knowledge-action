package com.cka.security;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("A metrics key that is easy to guess, or cannot be sent, stops the start")
class MetricsKeyTest {

    @ParameterizedTest
    @ValueSource(strings = {"short", "0123456789012345678901234567890", "0123456789 0123456789 0123456789 01"})
    @DisplayName("It is named, and not repeated")
    void isRefused(String key) {
        assertThatThrownBy(() -> new MetricsKey(key))
                .hasMessageStartingWith("The metrics key, cka.metrics.key, must be")
                .hasMessageNotContaining(key);
    }
}
