package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

import com.cka.core.WorkItem;
import com.cka.provider.ProviderHealth;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * What the pipeline relies on from any tracker (T24). A provider's test extends this and says how to set up a
 * stand-in for its tracker, which must be a server, page its lists by two and remember what is changed.
 */
@ExtendWith(OutputCaptureExtension.class)
abstract class WorkItemContract {

    /** What the provider signs in with. */
    static final String TOKEN = "synthetic_token_for_tests";

    static final UUID CHAIN = UUID.fromString("019b45f0-0000-7000-8000-000000000000");

    abstract WorkItemProvider provider();

    /** {@link #TOKEN} as the provider sends it, which may be encoded. */
    abstract String credential();

    /** Adds an open ticket and returns its id. */
    abstract String addTicket(String title);

    /** Somebody else closes it, or opens it again. */
    abstract void setClosed(String id, boolean closed);

    abstract void commentFromAPerson(String id);

    /** Every comment on the ticket, with only what the tracker would act on: no text it shows as it is. */
    abstract List<String> commentsWithoutPlainText(String id);

    /** The requests so far that asked for a change. */
    abstract List<String> changes();

    /** From now on each change is made and its answer lost, or no longer. */
    abstract void loseAnswers(boolean lose);

    abstract void failWith(int status, String body);

    abstract void failChangesWith(int status, String body);

    abstract void stopTheTracker();

    @Test
    @DisplayName("Every page of tickets is read, and each says whether it is closed")
    void readsEveryPage() {
        var ids = IntStream.rangeClosed(1, 5)
                .mapToObj(number -> addTicket("Ticket " + number))
                .toList();
        setClosed(ids.get(4), true);

        assertThat(provider().candidatePool())
                .extracting(WorkItem::id, WorkItem::title, WorkItem::closed)
                .containsExactlyInAnyOrder(
                        tuple(ids.get(0), "Ticket 1", false),
                        tuple(ids.get(1), "Ticket 2", false),
                        tuple(ids.get(2), "Ticket 3", false),
                        tuple(ids.get(3), "Ticket 4", false),
                        tuple(ids.get(4), "Ticket 5", true));
    }

    @Test
    @DisplayName("Every id it lists can be commented on and closed")
    void acceptsTheIdsItLists() {
        IntStream.rangeClosed(1, 3).forEach(number -> addTicket("Ticket " + number));

        for (var item : provider().candidatePool()) {
            provider().comment(item.id(), about("Sprint Refinement"));
            assertThat(provider().close(item.id(), false)).isTrue();
            assertThat(commentsWithoutPlainText(item.id())).hasSize(1);
        }
        assertThat(provider().candidatePool()).hasSize(3).allMatch(WorkItem::closed);
    }

    /** A retry, a duplicate after a crash and a recapture all mint a new chain for the same meeting. */
    @Test
    @DisplayName(
            "One meeting comments once on a ticket, whichever chain it comes from and however many comments are there")
    void oneCommentForEachMeetingAndTicket() {
        var first = addTicket("Discussed often");
        var second = addTicket("Discussed too");
        IntStream.range(0, 3).forEach(_ -> commentFromAPerson(first));
        var comment = about("Sprint Refinement");

        provider().comment(first, comment);
        provider().comment(first, comment);
        provider().comment(first, comment.toBuilder().chainId(UUID.randomUUID()).build());
        assertThat(commentsWithoutPlainText(first)).hasSize(4);

        provider().comment(first, about("Retrospective"));
        provider().comment(second, comment);
        assertThat(commentsWithoutPlainText(first)).hasSize(5);
        assertThat(commentsWithoutPlainText(second)).hasSize(1);
    }

    @Test
    @DisplayName("Two meetings with one title each get a comment, and a meeting that is renamed gets no second one")
    void theSourceIdSaysWhichMeeting() {
        var id = addTicket("Discussed every week");
        var monday = about("Weekly");

        provider().comment(id, monday);
        provider()
                .comment(id, monday.toBuilder().sourceId("google-drive:tuesday").build());
        assertThat(commentsWithoutPlainText(id)).hasSize(2);

        provider().comment(id, monday.toBuilder().meeting("Weekly, renamed").build());
        assertThat(commentsWithoutPlainText(id)).hasSize(2);
    }

    @Test
    @DisplayName("Only a comment that was posted is counted, not one that was there already (T27)")
    void postedCommentsAreCounted() {
        var counted = new SimpleMeterRegistry();
        Metrics.addRegistry(counted);
        try {
            var id = addTicket("To do");
            provider().comment(id, about("Sprint Refinement"));
            provider().comment(id, about("Sprint Refinement"));

            assertThat(counted.get("cka.comments.posted").counter().count()).isEqualTo(1);
        } finally {
            Metrics.removeRegistry(counted);
        }
    }

    @Test
    @DisplayName("Two deliveries at the same moment leave one comment")
    void simultaneousDeliveriesLeaveOneComment() {
        var id = addTicket("Discussed once");

        // Threads of its own, as a broker has. The JDK's client finishes requests on the common pool,
        // so filling that with threads waiting for the lock would stop the one that holds it.
        try (var deliveries = Executors.newFixedThreadPool(8)) {
            IntStream.range(0, 8)
                    .forEach(_ -> deliveries.execute(() -> provider().comment(id, about("Sprint Refinement"))));
        }

        assertThat(commentsWithoutPlainText(id)).hasSize(1);
    }

    @Test
    @DisplayName("After a lost answer, a retry finds the change made and does not make it again")
    void aRetryAfterALostAnswerChangesNothing() {
        var id = addTicket("Discussed once");
        loseAnswers(true);
        assertThatThrownBy(() -> provider().comment(id, about("Sprint Refinement")))
                .hasMessageContaining(WorkItemProvider.MAY_BE_DONE);
        assertThatThrownBy(() -> provider().close(id, false)).hasMessageContaining(WorkItemProvider.MAY_BE_DONE);
        loseAnswers(false);
        var made = changes().size();

        provider().comment(id, about("Sprint Refinement"));
        assertThat(provider().close(id, true)).isFalse();

        assertThat(changes()).hasSize(made);
        assertThat(commentsWithoutPlainText(id)).hasSize(1);
    }

    @Test
    @DisplayName("A gateway's error may hide a change that was made, and says so. A refusal does not")
    void onlyAnUncertainFailureSaysSo() {
        var id = addTicket("One");
        for (var status : List.of(504, 403)) {
            failChangesWith(status, "No");
            for (var failure : List.of(
                    catchThrowable(() -> provider().comment(id, about("Sprint Refinement"))),
                    catchThrowable(() -> provider().close(id, false)))) {
                assertThat(failure).hasMessageContaining(String.valueOf(status));
                assertThat(failure.getMessage().contains(WorkItemProvider.MAY_BE_DONE))
                        .as(failure.getMessage())
                        .isEqualTo(status == 504);
            }
        }
    }

    @Test
    @DisplayName("Closing changes that ticket only, and one already closed is left alone")
    void closesOnlyThatTicket() {
        addTicket("Before");
        var id = addTicket("Done");
        addTicket("After");

        assertThat(provider().close(id, false)).isTrue();
        assertThat(provider().close(id, false)).isFalse();

        assertThat(changes()).hasSize(1);
        assertThat(provider().candidatePool())
                .filteredOn(WorkItem::closed)
                .extracting(WorkItem::id)
                .containsExactly(id);
    }

    @Test
    @DisplayName("A ticket closed since it was listed gets no comment, unless it has this meeting's already")
    void aClosedTicketGetsNoNewComment() {
        var id = addTicket("Finished");
        provider().comment(id, about("Sprint Refinement"));
        setClosed(id, true);

        provider().comment(id, about("Sprint Refinement"));
        assertThatThrownBy(() -> provider().comment(id, about("Retrospective")))
                .hasMessageContaining("it has been closed");

        assertThat(changes()).hasSize(1);
    }

    @Test
    @DisplayName("A retry never closes a ticket somebody has reopened. A person who agrees to close it now can")
    void aRetryLeavesAReopenedTicketOpen() {
        var id = addTicket("Reopened");
        var neverClosed = addTicket("Never closed");
        setClosed(id, true);
        setClosed(id, false);

        assertThatThrownBy(() -> provider().close(id, true)).hasMessageContaining("somebody has reopened it");
        assertThat(changes()).isEmpty();

        assertThat(provider().close(id, false)).isTrue();
        assertThat(provider().close(neverClosed, true)).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(ints = {301, 400, 401, 403, 404, 410, 422, 429, 500, 503})
    @DisplayName("Every answer that is not a success is an exception with the tracker's status and words")
    void everyRefusalIsThrown(int status) {
        var id = addTicket("One");
        failWith(status, "{\"message\":\"the tracker's reason\"}");

        for (var failure : List.of(
                catchThrowable(() -> provider().candidatePool()),
                catchThrowable(() -> provider().comment(id, about("Sprint Refinement"))),
                catchThrowable(() -> provider().close(id, false)))) {
            assertThat(failure)
                    .hasMessageContaining(String.valueOf(status))
                    .hasMessageContaining("the tracker's reason");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "<html>Sign in</html>"})
    @DisplayName("A success that makes no sense is a failure, not an empty list")
    void aSenselessAnswerIsAFailure(String body) {
        var id = addTicket("One");
        failWith(200, body);

        assertThat(catchThrowable(() -> provider().candidatePool())).hasMessageStartingWith("Could not ");
        assertThat(catchThrowable(() -> provider().close(id, false))).hasMessageStartingWith("Could not ");
    }

    /** An identifier may come from a model or a person. */
    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"", " ", "#1", "1/../2", "../1", "1?x=y", "1/comments", "%31"})
    @DisplayName("What cannot be a ticket's id never becomes a change")
    void onlyAnIdBecomesAChange(String identifier) {
        addTicket("One");

        assertThat(catchThrowable(() -> provider().close(identifier, false))).isNotNull();
        assertThat(catchThrowable(() -> provider().comment(identifier, about("Sprint Refinement"))))
                .isNotNull();

        assertThat(changes()).isEmpty();
    }

    @Test
    @DisplayName("A meeting's name, its notes' address and what was said cannot mention anybody or format anything")
    void otherPeoplesWordsStayWords() {
        var id = addTicket("One");
        var hostile =
                "--> `@octocat` [~accountid:5b1]\n```\n@octocat <!-- x --> *b* {noformat} [a|https://x.example]\n~~~";

        provider()
                .comment(
                        id,
                        about(hostile).toBuilder()
                                .excerpt(hostile)
                                .pageLocation(hostile)
                                .build());

        assertThat(commentsWithoutPlainText(id).getFirst())
                .isNotBlank()
                .doesNotContain("octocat", "accountid", "noformat", "x.example", "*b*");
    }

    @Test
    @DisplayName("Health reports and never throws, and shows none of the tracker's words")
    void healthNeverThrows() {
        assertThat(provider().checkHealth().up()).isTrue();

        for (var status : List.of(301, 401, 403, 404, 500)) {
            failWith(status, "words from the tracker " + TOKEN);
            assertThat(provider().checkHealth())
                    .matches(health -> !health.up())
                    .extracting(ProviderHealth::detail)
                    .asString()
                    .contains(String.valueOf(status))
                    .doesNotContain("words", TOKEN, credential());
        }
        stopTheTracker();
        assertThat(provider().checkHealth().up()).isFalse();
    }

    @Test
    @DisplayName("The token is in no log line and no error, with every logger at TRACE, even if the tracker repeats it")
    void theTokenIsNeverLoggedOrThrown(CapturedOutput output) {
        var logging = LoggingSystem.get(getClass().getClassLoader());
        logging.setLogLevel("ROOT", LogLevel.TRACE);
        var thrown = new StringWriter();
        try {
            var id = addTicket("One");
            provider().comment(id, about("Sprint Refinement"));
            provider().close(id, false);
            failWith(401, "{\"message\":\"Bad credentials\"}");
            catchThrowable(() -> provider().candidatePool()).printStackTrace(new PrintWriter(thrown));
            failWith(502, "x".repeat(290) + TOKEN);
            catchThrowable(() -> provider().candidatePool()).printStackTrace(new PrintWriter(thrown));
            failWith(200, TOKEN);
            catchThrowable(() -> provider().candidatePool()).printStackTrace(new PrintWriter(thrown));
            stopTheTracker();
            catchThrowable(() -> provider().candidatePool()).printStackTrace(new PrintWriter(thrown));
        } finally {
            logging.setLogLevel("ROOT", LogLevel.INFO);
        }

        // Proves the capture was listening, without which the next line would pass on silence.
        assertThat(output.getAll()).contains("Writing [").doesNotContain(TOKEN, credential());
        assertThat(thrown.toString())
                .contains("Bad credentials", "502")
                .doesNotContain(TOKEN.substring(0, 10), credential());
    }

    static MeetingComment about(String meeting) {
        return comment(meeting, null);
    }

    static MeetingComment comment(String meeting, String excerpt) {
        return MeetingComment.builder()
                .chainId(CHAIN)
                .sourceId("google-drive:" + meeting)
                .meeting(meeting)
                .capturedAt(Instant.parse("2026-12-22T23:30:00Z"))
                .pageLocation("file:///data/vault/Sprint%20Refinement.md")
                .excerpt(excerpt)
                .build();
    }
}
