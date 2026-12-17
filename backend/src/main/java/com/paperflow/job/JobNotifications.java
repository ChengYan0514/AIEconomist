package com.paperflow.job;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class JobNotifications {
    private final ApplicationEventPublisher events;

    public JobNotifications(ApplicationEventPublisher events) {
        this.events = events;
    }

    public void afterCommit(JobKind kind) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                events.publishEvent(new Queued(kind));
            }
        });
    }

    public record Queued(JobKind kind) {}
}
