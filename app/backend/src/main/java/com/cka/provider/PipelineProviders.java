package com.cka.provider;

/** Which providers a pipeline uses now. */
public interface PipelineProviders {

    /**
     * Asked once for each event or request, and the answer kept until that is finished: the providers can
     * change while CKA runs (T25), and one event must not be handled by two sets.
     *
     * @throws IllegalStateException if there is no such pipeline
     */
    ProviderSet current(String pipelineId);

    /**
     * Runs both now and with every change, one at a time.
     *
     * @param before run before the change counts as made: if it throws, there is no change, and it is run once more
     *               with the settings from before
     * @param after  run once the change is saved, for what cannot be taken back
     */
    default void onEachChange(Runnable before, Runnable after) {
        before.run();
        after.run();
    }
}
