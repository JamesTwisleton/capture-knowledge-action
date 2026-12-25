package com.cka.pipeline;

import com.cka.core.ChainId;
import com.cka.core.event.PipelineEvent;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderHealth;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.triage.DeletedMeeting;
import com.cka.provider.triage.DeletedMeetings;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Deletes one meeting from every place CKA controls, and keeps it out afterwards.
 *
 * <p>A meeting is its title, as it is for the folder watcher. One captured more than once has several
 * chains, and all of them go.
 */
@Slf4j
@RequiredArgsConstructor
public class MeetingDeletion {

    /** What a person must be told, because CKA cannot do it for them. */
    static final List<String> NOT_DELETED = List.of(
            "The recording, transcript and notes in the source folder. CKA will not capture them again, unless"
                    + " somebody renames them",
            "Comments already on tickets. CKA names the tickets it knows of",
            "Backups made before now, for as long as they are kept",
            "RabbitMQ's files. They can hold the whole transcript for months after CKA has finished with it",
            "What was sent to the companies that run the models and people's assistants",
            "CKA's logs, which can hold the title and error texts, and copies of the notes elsewhere, such as those"
                    + " Obsidian keeps for itself");

    private final String pipelineId;
    private final DeletedMeetings deleted;
    private final PipelineProviders providers;

    /** {@code null} when no audit store is configured, and then nothing can be deleted. */
    private final AuditTrail audit;

    private final TransactionOperations transaction;

    /** What the steps are working on now. Also the lock: a step begins either before a deletion or after it. */
    private final List<PipelineEvent> working = new ArrayList<>();

    /** The same bus, except that no step is given an event about a deleted meeting. */
    public EventBus guarding(EventBus real) {
        return new EventBus() {
            @Override
            public void publish(PipelineEvent event) {
                real.publish(event);
            }

            @Override
            public <E extends PipelineEvent> void subscribe(String name, Class<E> type, Consumer<? super E> handler) {
                real.subscribe(name, type, event -> {
                    if (!begins(event)) {
                        log.info("Threw away an event about a deleted meeting [chain {}]", event.chainId());
                        return;
                    }
                    try {
                        handler.accept(event);
                    } finally {
                        ends(event);
                    }
                });
            }

            @Override
            public ProviderHealth checkHealth() {
                return real.checkHealth();
            }
        };
    }

    private boolean begins(PipelineEvent event) {
        synchronized (working) {
            if (deleted.contains(event.pipelineId(), event.chainId(), FailedEvents.title(event))) {
                return false;
            }
            return working.add(event);
        }
    }

    private void ends(PipelineEvent event) {
        synchronized (working) {
            working.remove(event);
        }
    }

    /**
     * Deletes a meeting. Doing it again is harmless, and finishes one that could not be completed.
     *
     * @param title          exactly as CKA shows it
     * @param cannotBeUndone whether the person confirmed that they know
     */
    public Deleted delete(String title, boolean cannotBeUndone, String person) {
        if (audit == null) {
            throw new Refused(Refused.Why.NOT_CONFIGURED, "Nothing can be deleted while CKA_PROVIDER_AUDIT is none");
        }
        if (title == null || !cannotBeUndone) {
            throw new Refused(
                    Refused.Why.INVALID,
                    "Deleting a meeting cannot be undone. Send its exact title, and \"cannotBeUndone\": true to"
                            + " confirm. Nothing was deleted. This would stay: " + String.join("; ", NOT_DELETED));
        }
        synchronized (working) {
            Rows rows;
            try {
                rows = transaction.execute(_ -> deleteRows(title, person));
            } catch (DataAccessException | TransactionException e) {
                log.warn("Could not delete a meeting", e);
                throw new Refused(
                        Refused.Why.CONFLICT,
                        "Nothing was deleted, because the database refused it. CKA's log says why");
            }
            // Only now: with the deletion recorded, a missing note does not make CKA capture the meeting again.
            var toCheck = new ArrayList<String>();
            writeFile().ifPresent(toCheck::add);
            toCheck.addAll(deleteNotes(title));
            compact().ifPresent(toCheck::add);
            log.info("Deleted a meeting {}", rows.chains);
            return new Deleted(List.copyOf(rows.chains), rows.tickets, toCheck, NOT_DELETED);
        }
    }

    private Rows deleteRows(String title, String person) {
        var chains = deleted.chains(pipelineId, title, AuditTrail.captured(title));
        if (chains.isEmpty()) {
            if (!deleted.isCaptured(pipelineId, title) && !notesInVault().contains(title)) {
                throw new Refused(Refused.Why.UNKNOWN, "There is no meeting with exactly this title");
            }
            // So that there is a chain to say who deleted it. Its own may be on an event still waiting.
            chains.add(ChainId.next());
        }
        if (deleted.isBeingWorkedOn(chains) || isBeingWorkedOn(title, chains)) {
            throw new Refused(
                    Refused.Why.CONFLICT,
                    "CKA is working on this meeting now. Nothing was deleted. Try again when it has finished."
                            + " If this does not change, restart CKA first");
        }
        chains.forEach(chain -> audit.meetingDeleted(pipelineId, chain, person));
        deleted.delete(pipelineId, title, chains, person);
        var tickets = chains.stream()
                .flatMap(chain -> audit.commentedOn(chain).stream())
                .distinct()
                .toList();
        return new Rows(chains, tickets);
    }

    private List<String> deleteNotes(String title) {
        var knowledge = providers.current(pipelineId).knowledge();
        if (knowledge == null) {
            return List.of("CKA_PROVIDER_KNOWLEDGE is none, so CKA did not look for the meeting's note");
        }
        try {
            var pages = knowledge.delete(pipelineId, title);
            var toCheck = new ArrayList<String>();
            if (pages.deleted() == 0) {
                toCheck.add("CKA found no note with this title. If an earlier try did not delete it,"
                        + " look for one whose title somebody changed");
            }
            pages.left().forEach(page -> toCheck.add("CKA did not delete " + page + ", which may be its note"));
            return toCheck;
        } catch (UncheckedIOException e) {
            log.warn("Could not delete the note of a deleted meeting", e);
            return List.of(
                    "CKA could not look for the meeting's note, or delete it. Send this again when the vault can be written to");
        }
    }

    private Optional<String> writeFile() {
        try {
            deleted.writeFile();
            return Optional.empty();
        } catch (UncheckedIOException e) {
            log.warn("Could not record deletions outside the database", e);
            return Optional.of("CKA could not record this outside the database, so it would not notice if a restored"
                    + " backup brought the meeting back. Send this again");
        }
    }

    /** Not in the transaction, where SQLite refuses it. */
    private Optional<String> compact() {
        try {
            deleted.compact();
            return Optional.empty();
        } catch (DataAccessException e) {
            log.warn("Could not write the database again after a deletion", e);
            return Optional.of("The words may still be in unused parts of the database file. Send this again");
        }
    }

    private record Rows(Set<UUID> chains, List<String> tickets) {}

    private boolean isBeingWorkedOn(String title, Set<UUID> chains) {
        return working.stream()
                .anyMatch(event -> chains.contains(event.chainId()) || title.equals(FailedEvents.title(event)));
    }

    /**
     * For startup: a database restored from a backup may hold a meeting that was deleted since. Nobody may act on
     * it by accident, so what waited for a person goes at once. The rest is for an administrator to delete again.
     */
    public void start() {
        try {
            deleted.readFile();
        } catch (UncheckedIOException e) {
            log.warn("CKA would not notice if a restored backup brought a deleted meeting back", e);
        }
        writeFile();
        deleted.deleteWaiting();
        var back = all().stream()
                .map(DeletedMeeting::cameBackAs)
                .filter(Objects::nonNull)
                .distinct()
                .count();
        if (back > 0) {
            log.warn(
                    "{} deleted meetings are back, probably from a backup. GET /api/deleted-meetings lists them, and"
                            + " an administrator can delete them again",
                    back);
        }
    }

    /** Newest first. */
    public List<DeletedMeeting> all() {
        var titles = new HashSet<>(notesInVault());
        deleted.capturesInAudit(pipelineId).stream()
                .map(AuditTrail::titleIn)
                .flatMap(Optional::stream)
                .forEach(titles::add);
        return deleted.all(pipelineId, titles);
    }

    /** None if the vault cannot be read. There is no vault before the first note. */
    private Set<String> notesInVault() {
        var knowledge = providers.current(pipelineId).knowledge();
        try {
            return knowledge == null ? Set.of() : knowledge.writtenTitles(pipelineId);
        } catch (UncheckedIOException e) {
            log.warn("Could not look for deleted meetings in the vault", e);
            return Set.of();
        }
    }

    /**
     * @param ticketsCommentedOn those that carry this meeting's comment, or may, as far as the audit chain knows
     * @param toCheck            what may be left, in words for a person. Empty if all of it went
     * @param notDeleted         what CKA cannot delete, in words for a person
     */
    public record Deleted(
            List<UUID> chainIds, List<String> ticketsCommentedOn, List<String> toCheck, List<String> notDeleted) {}
}
