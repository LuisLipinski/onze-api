package com.onze.api.match;

import java.time.Instant;
import java.util.List;
import java.util.Collection;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MatchNotificationJobRepository extends JpaRepository<MatchNotificationJob, UUID> {

    @Query("select min(job.nextAttemptAt) from MatchNotificationJob job where job.status = :status")
    Instant findNextPendingAttempt(@Param("status") MatchNotificationStatus status);

    boolean existsByDeduplicationKey(String deduplicationKey);

    List<MatchNotificationJob> findTop25ByStatusAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
            MatchNotificationStatus status,
            Instant nextAttemptAt);

    List<MatchNotificationJob> findTop25ByStatusAndNotificationTypeInAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
            MatchNotificationStatus status,
            Collection<MatchNotificationType> notificationTypes,
            Instant nextAttemptAt);
}
