package com.cka.config;

import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.SqlCapturedItems;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcOperations;

/**
 * The capture record of the one pipeline. Not in {@link PipelineConfiguration}, whose tests supply
 * their own.
 */
@Configuration
class CapturedItemsConfiguration {

    @Bean
    CapturedItems capturedItems(JdbcOperations jdbc, Clock clock) {
        return new SqlCapturedItems(PipelineConfiguration.PIPELINE_ID, jdbc, clock);
    }
}
