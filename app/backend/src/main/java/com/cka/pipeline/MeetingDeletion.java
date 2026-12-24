package com.cka.pipeline;

import com.cka.core.ChainId;
import com.cka.core.event.PipelineEvent;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderHealth;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.triage.DeletedMeeting;
import com.cka.provider.triage.DeletedMeetings;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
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
            "The recording, transcript and notes in the source folder. CKA will not capture them again",
            "Comments already on tickets",
            "Backups made before now. They are kept for 14 days",
            "What was sent to the companies that run the models and people's assistants",
            "CKA's logs, which can hold the title, and copies of the notes that people made elsewhere");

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
                            + " confirm. Nothing was deleted");
        }
        Deleted result;
        synchronized (working) {
            try {
                result = transaction.execute(_ -> deleteNow(title, person));
            } catch (UncheckedIOException e) {
                throw new Refused(
                        Refused.Why.CONFLICT,
                        "The meeting is not deleted, though its note may be. Try again: " + e.getMessage());
            }
        }
        try {
            // Not in the transaction, where SQLite refuses it.
            deleted.compact();
        } catch (DataAccessException e) {
            throw new Refused(
                    Refused.Why.CONFLICT,
                    "The meeting is deleted, but its words may still be in the database file. Send this again: "
                            + e.getMessage());
        }
        log.info("Deleted a meeting {}", result.chainIds());
        return result;
    }

    private Deleted deleteNow(String title, String person) {
        var knowledge = providers.current(pipelineId).knowledge();
        var chains = deleted.chains(pipelineId, title, AuditTrail.captured(title));
        var hadNote = deleted.hadNote(pipelineId, title, chains);
        // There is no vault before the first note, and that must not stop a deletion.
        var canHaveNote =
                hadNote || knowledge != null && knowledge.checkHealth().up();
        if (hadNote && knowledge == null) {
            throw new Refused(
                    Refused.Why.NOT_CONFIGURED,
                    "This meeting has a note, which CKA cannot delete while CKA_PROVIDER_KNOWLEDGE is none");
        }
        if (chains.isEmpty()) {
            if (!deleted.isCaptured(pipelineId, title) && !(canHaveNote && hasNote(knowledge, title))) {
                throw new Refused(Refused.Why.UNKNOWN, "There is no meeting with exactly this title");
            }
            // So that there is a chain to say who deleted it. Its own may be on an event still waiting.
            chains.add(ChainId.next());
        }
        if (deleted.isBeingWorkedOn(chains) || isBeingWorkedOn(title, chains)) {
            throw new Refused(
                    Refused.Why.CONFLICT,
                    "CKA is working on this meeting now. Nothing was deleted. Try again when it has finished,"
                            + " which can take up to 25 minutes");
        }
        var tickets = deleted.ticketsCommentedOn(chains);
        deleted.delete(pipelineId, title, chains, person);
        chains.forEach(chain -> audit.meetingDeleted(pipelineId, chain, person));
        // Last, because files do not come back if the rest fails.
        var notRead = canHaveNote ? knowledge.delete(pipelineId, title) : List.<String>of();
        return new Deleted(List.copyOf(chains), tickets, notRead, NOT_DELETED);
    }

    private boolean hasNote(KnowledgeProvider knowledge, String title) {
        return knowledge.storedTitles(pipelineId).titles().contains(title);
    }

    private boolean isBeingWorkedOn(String title, Set<UUID> chains) {
        return working.stream()
                .anyMatch(event -> chains.contains(event.chainId()) || title.equals(FailedEvents.title(event)));
    }

    /** For startup: a database restored from a backup may hold a meeting that was deleted since. */
    public void start() {
        deleted.readFile();
        var back =
                all().stream().filter(meeting -> meeting.cameBackAs() != null).count();
        if (back > 0) {
            log.warn(
                    "{} deleted meetings are back, probably from a backup. GET /api/deleted-meetings lists them, and"
                            + " an administrator can delete them again",
                    back);
        }
    }

    /** Newest first. */
    public List<DeletedMeeting> all() {
        var knowledge = providers.current(pipelineId).knowledge();
        return deleted.all(
                pipelineId,
                knowledge != null && knowledge.checkHealth().up()
                        ? knowledge.storedTitles(pipelineId).titles()
                        : Set.of());
    }

    /**
     * @param ticketsCommentedOn those that carry this meeting's comment, or may. Empty if it was deleted before
     * @param notesNotRead       files in the vault that CKA could not read, so one may be this meeting's
     * @param notDeleted         what CKA cannot delete, in words for a person
     */
    public record Deleted(
            List<UUID> chainIds, List<String> ticketsCommentedOn, List<String> notesNotRead, List<String> notDeleted) {}
}
