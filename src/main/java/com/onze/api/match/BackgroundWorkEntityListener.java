package com.onze.api.match;

import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Hibernate obtains this listener from Spring's bean container. No SQL runs in callbacks. */
@Component
public class BackgroundWorkEntityListener {

    private final BackgroundWorkSignal signal;

    public BackgroundWorkEntityListener(BackgroundWorkSignal signal) {
        this.signal = signal;
    }

    @PostPersist
    @PostUpdate
    @PostRemove
    public void onChange(Object entity) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            signal.changed();
            return;
        }
        // Wake once per committed transaction. Rollbacks cannot invalidate a valid plan.
        if (TransactionSynchronizationManager.getSynchronizations().stream()
                .anyMatch(WorkCommitted.class::isInstance)) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new WorkCommitted(signal));
    }

    private record WorkCommitted(BackgroundWorkSignal signal) implements TransactionSynchronization {
        @Override
        public void afterCommit() {
            signal.changed();
        }
    }
}
