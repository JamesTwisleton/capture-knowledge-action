package com.cka.api;

import com.cka.config.PipelineConfiguration;
import com.cka.demo.DemoReset;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderChecks;
import com.cka.provider.capture.FolderWatcher;
import com.cka.provider.capture.PollingStatus;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** What CKA is connected to and whether it is watching. The page asks every few seconds. */
@RestController
@RequiredArgsConstructor
class StatusController {

    private final ProviderChecks checks;
    private final PipelineProviders providers;
    private final ObjectProvider<DemoReset> demo;

    @GetMapping("/api/status")
    Status status() {
        var polling =
                providers.current(PipelineConfiguration.PIPELINE_ID).watcher().map(FolderWatcher::status);
        return new Status(demo.getIfAvailable() != null, polling.orElse(null), checks.latest());
    }

    /**
     * @param demo whether the data is the demo's, and can be reset
     * @param polling {@code null} if nothing is being watched
     */
    record Status(boolean demo, PollingStatus polling, List<ProviderChecks.Status> providers) {}
}
