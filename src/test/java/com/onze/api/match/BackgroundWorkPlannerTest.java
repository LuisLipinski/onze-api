package com.onze.api.match;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import com.onze.api.group.GroupDeletionNoticeRepository;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class BackgroundWorkPlannerTest {

    private final FootballMatchRepository matches = mock(FootballMatchRepository.class);
    private final MatchNotificationJobRepository jobs = mock(MatchNotificationJobRepository.class);
    private final GroupDeletionNoticeRepository notices = mock(GroupDeletionNoticeRepository.class);
    private final BackgroundWorkPlanner planner = new BackgroundWorkPlanner(matches, jobs, notices, Duration.ofHours(6));
    private final Instant now = Instant.parse("2026-12-18T11:59:00Z"); // 08:59 Sao Paulo

    @Test
    void emptyDatabaseOnlyNeedsInfrequentRecoveryScan() {
        assertThat(planner.nextRunAfter(now)).isEqualTo(now.plus(Duration.ofHours(6)));
    }

    @Test
    void pendingRetriesAndUnfinishedBatchesKeepTheirDueTime() {
        when(jobs.findNextPendingAttempt(MatchNotificationStatus.PENDING)).thenReturn(now.plusSeconds(60));
        when(notices.findNextPendingAttempt(MatchNotificationStatus.PENDING)).thenReturn(now.plusSeconds(30));
        assertThat(planner.nextRunAfter(now)).isEqualTo(now.plusSeconds(30));
        when(jobs.findNextPendingAttempt(MatchNotificationStatus.PENDING)).thenReturn(now.minusSeconds(1));
        assertThat(planner.nextRunAfter(now)).isBefore(now);
    }

    @Test
    void weeklyAttendanceOpeningIsScheduledAtItsExactTime() {
        FootballMatch match = scheduledMatch();
        when(match.getAttendanceOpensAt()).thenReturn(now.plusSeconds(60));
        assertThat(planner.nextRunAfter(now)).isEqualTo(now.plusSeconds(60));
    }

    @Test
    void signupAndPaymentDeadlinesRunJustAfterTheBoundary() {
        FootballMatch match = scheduledMatch();
        when(match.getSignupDeadline()).thenReturn(now.plusSeconds(90));
        when(match.getPaymentDeadline()).thenReturn(now.plusSeconds(120));
        assertThat(planner.nextRunAfter(now)).isEqualTo(now.plusSeconds(90).plusMillis(1));
        when(match.getSignupDeadline()).thenReturn(now.minusSeconds(60));
        assertThat(planner.nextRunAfter(now)).isEqualTo(now.plusSeconds(120).plusMillis(1));
        when(match.getPaymentDeadline()).thenReturn(now);
        assertThat(planner.nextRunAfter(now)).isEqualTo(now.plusMillis(1));
    }

    @Test
    void dailyRemindersHonorTheMatchTimeZone() {
        FootballMatch match = scheduledMatch();
        when(match.getAttendanceOpenedAt()).thenReturn(now.minus(Duration.ofDays(1)));
        assertThat(planner.nextRunAfter(now)).isEqualTo(Instant.parse("2026-12-18T12:00:00Z"));
    }

    @Test
    void remindersDoNotRepeatOnOpeningDayOrOnMatchDay() {
        FootballMatch match = scheduledMatch();
        when(match.getAttendanceOpenedAt()).thenReturn(now.minusSeconds(30));
        assertThat(planner.nextRunAfter(now)).isEqualTo(now.plus(Duration.ofHours(6)));
        when(match.getAttendanceOpenedAt()).thenReturn(now.minus(Duration.ofDays(1)));
        when(match.getStartsAt()).thenReturn(now.plusSeconds(3600));
        assertThat(planner.nextRunAfter(now)).isEqualTo(now.plusSeconds(3600));
    }

    @Test
    void legacyLiveMatchExpirationIsPlannedButPeriodGamesAreNotAutoFinished() {
        FootballMatch match = mock(FootballMatch.class);
        when(match.getStartedAt()).thenReturn(now.minus(Duration.ofHours(2)));
        when(matches.findAllByStatusAndStartedAtLessThanEqualOrderByStartedAtAsc(MatchStatus.IN_PROGRESS, now))
                .thenReturn(List.of(match));
        assertThat(planner.nextRunAfter(now)).isEqualTo(now.plus(Duration.ofHours(1)));
        when(match.isPeriodsEnabled()).thenReturn(true);
        assertThat(planner.nextRunAfter(now)).isEqualTo(now.plus(Duration.ofHours(6)));
    }

    private FootballMatch scheduledMatch() {
        FootballMatch match = mock(FootballMatch.class);
        when(match.getStartsAt()).thenReturn(now.plus(Duration.ofDays(3)));
        when(match.getTimeZone()).thenReturn("America/Sao_Paulo");
        when(matches.findAllByStatusAndStartsAtAfterOrderByStartsAtAsc(MatchStatus.SCHEDULED, now))
                .thenReturn(List.of(match));
        return match;
    }
}
