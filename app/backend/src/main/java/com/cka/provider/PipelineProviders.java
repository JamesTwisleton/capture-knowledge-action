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

    /** Has this run after every change, before the change counts as made: if it throws, there is no change. */
    default void afterChange(Runnable listener) {}
}
