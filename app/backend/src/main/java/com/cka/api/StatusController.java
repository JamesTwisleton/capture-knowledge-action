package com.cka.api;

import com.cka.provider.ProviderChecks;
import com.cka.provider.capture.FolderWatcher;
import com.cka.provider.capture.PollingStatus;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** What CKA is connected to and whether it is watching. The page asks every few seconds. */
@RestController
@CrossOrigin(origins = "${cka.api.allowed-origin}")
@RequiredArgsConstructor
class StatusController {

    private final ProviderChecks checks;
    private final ObjectProvider<FolderWatcher> watcher;

    @GetMapping("/api/status")
    Status status() {
        var watching = watcher.getIfAvailable();
        // Demo mode is T19's.
        return new Status(false, watching == null ? null : watching.status(), checks.latest());
    }

    /** @param polling {@code null} if nothing is being watched */
    record Status(boolean demo, PollingStatus polling, List<ProviderChecks.Status> providers) {}
}
