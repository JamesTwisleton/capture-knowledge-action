package com.cka.testsupport;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cka.provider.triage.TrialStore;
import com.cka.provider.workitem.TrialGate;

/** For a tracker in a test that is not about trial mode (T28). */
public final class NoTrial {

    private NoTrial() {}

    public static TrialGate gate() {
        return new TrialGate(store());
    }

    /** A mock, so that a test can switch it on. */
    public static TrialStore store() {
        var store = mock(TrialStore.class);
        when(store.mode()).thenReturn(new TrialStore.Mode(false, true, null, null));
        return store;
    }
}
