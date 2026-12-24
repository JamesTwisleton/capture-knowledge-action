package com.cka.api;

import com.cka.core.WorkItem;
import com.cka.provider.workitem.WorkItemProvider;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The open tickets, by name. Every call reads them all from the tracker, so this is not for polling. */
@RestController
@RequestMapping("/api/work-items")
@CrossOrigin(origins = "${cka.api.allowed-origin}")
@RequiredArgsConstructor
class WorkItemsController {

    private final ObjectProvider<WorkItemProvider> workItems;

    /** Empty when no tracker is configured. */
    @GetMapping
    List<Ticket> list() {
        var tracker = workItems.getIfAvailable();
        if (tracker == null) {
            return List.of();
        }
        try {
            return tracker.candidatePool().stream()
                    .filter(item -> !item.closed())
                    .map(Ticket::of)
                    .toList();
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage(), e);
        }
    }

    record Ticket(String id, String title, String url) {

        static Ticket of(WorkItem item) {
            return new Ticket(item.id(), item.title(), item.url());
        }
    }
}
