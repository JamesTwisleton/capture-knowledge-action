package com.cka.provider.capture;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Which place is watched, by {@code cka.provider.capture}. A name
 * added here goes into {@code ProvidersConfiguration} too, until T25-3 builds these like the others.
 */
@Configuration
class CaptureConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "cka.provider", name = "capture", havingValue = "google-drive")
    FolderWatcher googleDriveWatcher(
            RecordingFolder folder,
            CapturedItems captured,
            @Value("${cka.capture.notes-wait}") Duration notesWait,
            @Value("${cka.capture.poll-interval}") Duration interval) {
        return new FolderWatcher(new GoogleMeetSource(folder, notesWait), captured, interval);
    }

    @Bean
    @ConditionalOnProperty(prefix = "cka.provider", name = "capture", havingValue = "local-folder")
    FolderWatcher localFolderWatcher(
            CapturedItems captured,
            @Value("${cka.capture.local-folder.path}") String folder,
            @Value("${cka.capture.poll-interval}") Duration interval) {
        return new FolderWatcher(new LocalFolderSource(folder, interval), captured, interval);
    }
}
