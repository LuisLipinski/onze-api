package com.onze.api.match;

import java.time.Clock;
import java.time.Instant;

import com.onze.api.group.GroupDeletionNotificationProcessor;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class MatchBackgroundTasksTest {

    private final MatchLifecycleService lifecycle = mock(MatchLifecycleService.class);
    private final MatchNotificationProcessor notifications = mock(MatchNotificationProcessor.class);
    private final LiveMatchService live = mock(LiveMatchService.class);
    private final GroupDeletionNotificationProcessor deletions = mock(GroupDeletionNotificationProcessor.class);
    private final BackgroundWorkPlanner planner = mock(BackgroundWorkPlanner.class);
    private final BackgroundWorkSignal signal = new BackgroundWorkSignal();
    private final Clock clock = mock(Clock.class);
    private final Instant now = Instant.parse("2026-12-18T12:00:00Z");
    private MatchBackgroundTasks tasks;

    @BeforeEach
    void setup() {
        when(clock.instant()).thenReturn(now);
        when(planner.nextRunAfter(any())).thenReturn(now.plusSeconds(21600));
        tasks = new MatchBackgroundTasks(lifecycle, notifications, live, deletions, signal, planner, clock);
    }

    @Test
    void idleTicksDoNotCallAnyDatabaseBackedService() {
        tasks.processMatchesAndNotifications();
        clearInvocations(lifecycle, notifications, live, deletions, planner);
        for (int minute = 1; minute < 360; minute++) {
            when(clock.instant()).thenReturn(now.plusSeconds(minute * 60L));
            tasks.processMatchesAndNotifications();
        }
        verifyNoInteractions(lifecycle, notifications, live, deletions, planner);
    }

    @Test
    void plannedDeadlineRunsWithNoUserActivity() {
        when(planner.nextRunAfter(now)).thenReturn(now.plusSeconds(180));
        tasks.processMatchesAndNotifications();
        clearInvocations(lifecycle, notifications, live, deletions, planner);
        when(clock.instant()).thenReturn(now.plusSeconds(180));
        tasks.processMatchesAndNotifications();
        verify(lifecycle).openDueAttendances();
        verify(lifecycle).scheduleDueAttendanceReminders();
        verify(notifications).processPending();
        verify(deletions).processPending();
        verify(live).finishExpiredMatches();
    }

    @Test
    void committedChangeInvalidatesTheIdlePlan() {
        tasks.processMatchesAndNotifications();
        signal.changed();
        tasks.processMatchesAndNotifications();
        verify(notifications, times(2)).processPending();
    }

    @Test
    void changeDuringProcessingIsNotLost() {
        doAnswer(invocation -> { signal.changed(); return 0; })
                .doReturn(0).when(notifications).processPending();
        tasks.processMatchesAndNotifications();
        tasks.processMatchesAndNotifications();
        tasks.processMatchesAndNotifications();
        verify(notifications, times(2)).processPending();
    }

    @Test
    void processingFailureRetriesOnNextTickAndStillProcessesOtherQueues() {
        doThrow(new IllegalStateException("database unavailable")).doNothing()
                .when(live).finishExpiredMatches();
        tasks.processMatchesAndNotifications();
        tasks.processMatchesAndNotifications();
        verify(live, times(2)).finishExpiredMatches();
        verify(notifications, times(2)).processPending();
        verify(deletions, times(2)).processPending();
    }

    @Test
    void plannerFailureRetriesInsteadOfSleeping() {
        when(planner.nextRunAfter(now)).thenThrow(new IllegalStateException("connection lost"))
                .thenReturn(now.plusSeconds(21600));
        tasks.processMatchesAndNotifications();
        tasks.processMatchesAndNotifications();
        verify(notifications, times(2)).processPending();
    }

    @Test
    void restartImmediatelyRecoversPersistedWork() {
        tasks.processMatchesAndNotifications();
        new MatchBackgroundTasks(lifecycle, notifications, live, deletions, signal, planner, clock)
                .processMatchesAndNotifications();
        verify(notifications, times(2)).processPending();
    }
}
