package com.cka.provider.workitem;

import com.cka.provider.triage.TrialStore;
import java.io.IOException;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;

/**
 * The one place every change to a tracker passes, and where trial mode stops it (T28). It belongs in the HTTP client
 * of every work item provider, because there no caller and no operation added later can go round it.
 *
 * <p>It asks the database before each change, so a step that began earlier is stopped too. If that cannot be
 * read, nothing is sent.
 */
@Component
@RequiredArgsConstructor
public class TrialGate implements ClientHttpRequestInterceptor {

    private final TrialStore trial;

    /** Changes share it, and switching waits for those on their way. */
    private final ReadWriteLock onTheirWay = new ReentrantReadWriteLock();

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        if (request.getMethod().equals(HttpMethod.GET)) {
            return execution.execute(request, body);
        }
        onTheirWay.readLock().lock();
        try {
            requireOff();
            return execution.execute(request, body);
        } finally {
            onTheirWay.readLock().unlock();
        }
    }

    private void requireOff() {
        TrialStore.Mode mode;
        try {
            mode = trial.mode();
        } catch (RuntimeException e) {
            // Not HeldBack: one failed read must not put a meeting in a trial for good.
            throw new IllegalStateException(
                    "CKA cannot tell whether trial mode is on, so nothing was sent to the ticket", e);
        }
        if (mode.on()) {
            throw new HeldBack(mode.why());
        }
    }

    /** Runs this once CKA is waiting for no change, so that none is sent after the mode is said to be on. */
    public void whileNothingIsSent(Runnable switching) {
        onTheirWay.writeLock().lock();
        try {
            switching.run();
        } finally {
            onTheirWay.writeLock().unlock();
        }
    }

    /** Nothing was sent. */
    public static class HeldBack extends RuntimeException {
        HeldBack(String why) {
            super(why + ", so nothing was sent to the ticket");
        }
    }
}
