package com.cka.provider.workitem;

import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.cka.pipeline.AuditTrail;
import com.cka.pipeline.Trial;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.triage.TrialStore;
import com.cka.testsupport.NoTrial;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import lombok.SneakyThrows;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.transaction.support.TransactionOperations;

@DisplayName("Switching trial mode waits for a change that is on its way (T28)")
class TrialGateTest {

    private final TrialStore store = NoTrial.store();
    private final TrialGate gate = new TrialGate(store);
    private final Trial trial = new Trial(
            "default",
            store,
            gate,
            new AuditTrail(mock(AuditStore.class), null, Clock.systemUTC()),
            TransactionOperations.withoutTransaction());
    private final CountDownLatch sent = new CountDownLatch(1);
    private final CountDownLatch answered = new CountDownLatch(1);

    @Test
    @DisplayName("It switches only once GitHub has answered")
    void waits() throws Exception {
        var change = new MockClientHttpRequest(HttpMethod.POST, URI.create("https://github.example"));
        CompletableFuture.runAsync(() -> send(change));
        sent.await();

        var switched = CompletableFuture.runAsync(() -> trial.switchTo(true, "Sam"));
        await().during(Duration.ofMillis(300)).until(() -> !switched.isDone());
        verify(store, never()).set(anyBoolean(), any());
        answered.countDown();

        await().until(switched::isDone);
    }

    @SneakyThrows(IOException.class)
    private void send(MockClientHttpRequest change) {
        gate.intercept(change, new byte[0], (_, _) -> slowly());
    }

    @SneakyThrows(InterruptedException.class)
    private ClientHttpResponse slowly() {
        sent.countDown();
        answered.await();
        return new MockClientHttpResponse(new byte[0], HttpStatus.CREATED);
    }
}
