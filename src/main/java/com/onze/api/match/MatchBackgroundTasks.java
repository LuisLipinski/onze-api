package com.onze.api.match;

import java.time.Clock;
import java.time.Instant;

import com.onze.api.group.GroupDeletionNotificationProcessor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MatchBackgroundTasks {

    private static final Logger LOGGER = LoggerFactory.getLogger(MatchBackgroundTasks.class);

    private final MatchLifecycleService lifecycleService;
    private final MatchNotificationProcessor notificationProcessor;
    private final LiveMatchService liveMatchService;
    private final GroupDeletionNotificationProcessor groupDeletionNotificationProcessor;
    private final BackgroundWorkSignal signal;
    private final BackgroundWorkPlanner planner;
    private final Clock clock;
    private Instant nextRun = Instant.MIN;
    private long plannedRevision = -1;

    public MatchBackgroundTasks(
            MatchLifecycleService lifecycleService,
            MatchNotificationProcessor notificationProcessor,
            LiveMatchService liveMatchService,
            GroupDeletionNotificationProcessor groupDeletionNotificationProcessor,
            BackgroundWorkSignal signal,
            BackgroundWorkPlanner planner,
            Clock clock) {
        this.lifecycleService = lifecycleService;
        this.notificationProcessor = notificationProcessor;
        this.liveMatchService = liveMatchService;
        this.groupDeletionNotificationProcessor = groupDeletionNotificationProcessor;
        this.signal = signal;
        this.planner = planner;
        this.clock = clock;
    }

    @Scheduled(
            fixedDelayString = "${matches.processing.delay-ms:60000}",
            initialDelayString = "${matches.processing.initial-delay-ms:5000}")
    public synchronized void processMatchesAndNotifications() {
        Instant now = clock.instant();
        if (signal.revision() == plannedRevision && now.isBefore(nextRun)) {
            return;
        }
        long revision = signal.revision();
        boolean succeeded = true;
        try {
            liveMatchService.finishExpiredMatches();
        } catch (RuntimeException exception) {
            succeeded = false;
            LOGGER.error("Could not finish expired live matches", exception);
        }
        try {
            lifecycleService.openDueAttendances();
            lifecycleService.scheduleDueAttendanceReminders();
        } catch (RuntimeException exception) {
            succeeded = false;
            LOGGER.error("Could not open due match attendances", exception);
        }

        try {
            notificationProcessor.processPending();
        } catch (RuntimeException exception) {
            succeeded = false;
            LOGGER.error("Could not process match notifications", exception);
        }
        try {
            groupDeletionNotificationProcessor.processPending();
        } catch (RuntimeException exception) {
            succeeded = false;
            LOGGER.error("Could not process group deletion notifications", exception);
        }
        if (!succeeded) {
            // The next tick retries failed work; a failed scan must never put the worker to sleep.
            nextRun = Instant.MIN;
            return;
        }
        try {
            // The revision captured before processing also detects commits made during the work.
            nextRun = planner.nextRunAfter(now);
            plannedRevision = revision;
            LOGGER.info("Background work completed; next database scan scheduled for {}", nextRun);
        } catch (RuntimeException exception) {
            nextRun = Instant.MIN;
            LOGGER.error("Could not plan background work", exception);
        }
    }
}
