package com.cka.core;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.core.event.PipelineEvent;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("Nothing is filed under a pipeline by default (T30)")
class PipelineIdRequiredTest {

    @ParameterizedTest
    @DisplayName("Every event, and every audit entry, is refused without a pipeline ID")
    @MethodSource("whatBelongsToAPipeline")
    void isRefusedWithoutAPipelineId(Class<?> type) {
        var constructor = type.getDeclaredConstructors()[0];

        // The ID comes first, so with nothing filled in it is the one complained about.
        assertThatThrownBy(() -> constructor.newInstance(new Object[constructor.getParameterCount()]))
                .hasRootCauseMessage("pipelineId is marked non-null but is null");
    }

    static Stream<Class<?>> whatBelongsToAPipeline() {
        return Stream.concat(Stream.of(PipelineEvent.class.getPermittedSubclasses()), Stream.of(AuditEntry.class));
    }
}
