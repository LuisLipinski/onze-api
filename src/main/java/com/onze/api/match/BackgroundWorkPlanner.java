package com.onze.api.match;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import com.onze.api.group.GroupDeletionNoticeRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BackgroundWorkPlanner {

    private final FootballMatchRepository matches;
    private final MatchNotificationJobRepository notifications;
    private final GroupDeletionNoticeRepository deletionNotices;
    private final Duration reconciliationInterval;

    public BackgroundWorkPlanner(
            FootballMatchRepository matches,
            MatchNotificationJobRepository notifications,
            GroupDeletionNoticeRepository deletionNotices,
            @Value("${matches.processing.reconciliation-interval:PT6H}") Duration reconciliationInterval) {
        if (reconciliationInterval.isNegative() || reconciliationInterval.isZero()) {
            throw new IllegalArgumentException("Reconciliation interval must be positive");
        }
        this.matches = matches;
        this.notifications = notifications;
        this.deletionNotices = deletionNotices;
        this.reconciliationInterval = reconciliationInterval;
    }

    /** Called after processing, on startup, or after a committed domain change, never per idle tick. */
    @Transactional(readOnly = true)
    public Instant nextRunAfter(Instant processedAt) {
        List<Instant> deadlines = new ArrayList<>();
        deadlines.add(processedAt.plus(reconciliationInterval));
        add(deadlines, notifications.findNextPendingAttempt(MatchNotificationStatus.PENDING));
        add(deadlines, deletionNotices.findNextPendingAttempt(MatchNotificationStatus.PENDING));

        for (FootballMatch match : matches.findAllByStatusAndStartsAtAfterOrderByStartsAtAsc(
                MatchStatus.SCHEDULED, processedAt)) {
            // Starting a round replenishes the weekly window and releases unused credit reservations.
            add(deadlines, match.getStartsAt());
            if (match.getAttendanceOpenedAt() == null) {
                addFuture(deadlines, match.getAttendanceOpensAt(), processedAt);
            } else {
                addNextReminder(deadlines, match, processedAt);
            }
            // Deadline enforcement uses strictly "after", unlike opening attendance.
            addFuture(deadlines, afterDeadline(match.getSignupDeadline()), processedAt);
            addFuture(deadlines, afterDeadline(match.getPaymentDeadline()), processedAt);
        }
        for (FootballMatch match : matches.findAllByStatusAndStartedAtLessThanEqualOrderByStartedAtAsc(
                MatchStatus.IN_PROGRESS, processedAt)) {
            if (!match.isPeriodsEnabled()) {
                addFuture(deadlines, match.getStartedAt().plus(LiveMatchService.MAX_MATCH_DURATION), processedAt);
            }
        }
        return deadlines.stream().min(Instant::compareTo).orElseThrow();
    }

    private void addNextReminder(List<Instant> deadlines, FootballMatch match, Instant now) {
        ZoneId zone = ZoneId.of(match.getTimeZone());
        LocalDate day = now.atZone(zone).toLocalDate();
        LocalDate firstDay = match.getAttendanceOpenedAt().atZone(zone).toLocalDate().plusDays(1);
        if (day.isBefore(firstDay)) {
            day = firstDay;
        }
        Instant reminder = day.atTime(LocalTime.of(9, 0)).atZone(zone).toInstant();
        if (!reminder.isAfter(now)) {
            day = day.plusDays(1);
            reminder = day.atTime(LocalTime.of(9, 0)).atZone(zone).toInstant();
        }
        if (day.isBefore(match.getStartsAt().atZone(zone).toLocalDate())) {
            add(deadlines, reminder);
        }
    }

    private Instant afterDeadline(Instant deadline) {
        return deadline == null ? null : deadline.plusMillis(1);
    }

    private void addFuture(List<Instant> deadlines, Instant candidate, Instant now) {
        if (candidate != null && candidate.isAfter(now)) {
            deadlines.add(candidate);
        }
    }

    private void add(List<Instant> deadlines, Instant candidate) {
        if (candidate != null) {
            deadlines.add(candidate);
        }
    }
}
