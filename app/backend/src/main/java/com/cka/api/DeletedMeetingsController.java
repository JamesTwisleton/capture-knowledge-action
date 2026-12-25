package com.cka.api;

import com.cka.pipeline.MeetingDeletion;
import com.cka.provider.triage.DeletedMeeting;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Deletes one meeting everywhere CKA can, and lists those deleted. */
@RestController
@RequestMapping("/api/deleted-meetings")
@RequiredArgsConstructor
class DeletedMeetingsController {

    private final MeetingDeletion deletion;

    @GetMapping
    List<DeletedMeeting> list() {
        return deletion.all();
    }

    /** By title and not by chain: one meeting can have several, and an older one has none that is shown. */
    @PostMapping
    MeetingDeletion.Deleted delete(@RequestBody Delete request, Principal person) {
        return deletion.delete(request.title(), request.cannotBeUndone(), person.getName());
    }

    record Delete(String title, boolean cannotBeUndone) {}
}
