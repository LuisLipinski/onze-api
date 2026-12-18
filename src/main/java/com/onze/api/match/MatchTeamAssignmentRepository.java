package com.onze.api.match;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.Collection;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MatchTeamAssignmentRepository extends JpaRepository<MatchTeamAssignment, UUID> {
    List<MatchTeamAssignment> findAllByMatchIdOrderByTeamNumberAscCreatedAtAsc(UUID matchId);
    Optional<MatchTeamAssignment> findByIdAndMatchId(UUID id, UUID matchId);
    long countByMatchId(UUID matchId);

    @Query("select distinct assignment.participantId from MatchTeamAssignment assignment, FootballMatch match "
            + "where assignment.matchId = match.id and match.status = com.onze.api.match.MatchStatus.IN_PROGRESS "
            + "and assignment.matchId <> :matchId and assignment.participantType = com.onze.api.match.TeamParticipantType.MEMBER "
            + "and assignment.participantId in :userIds")
    List<UUID> findBusyMemberIds(@Param("userIds") Collection<UUID> userIds,
            @Param("matchId") UUID matchId);

    List<MatchTeamAssignment> findAllByMatchIdInAndParticipantTypeOrderByMatchIdAscTeamNumberAscCreatedAtAsc(
            Collection<UUID> matchIds,
            TeamParticipantType participantType);

    @Modifying(flushAutomatically = true)
    @Query("delete from MatchTeamAssignment assignment where assignment.matchId = :matchId")
    void deleteAllByMatchId(@Param("matchId") UUID matchId);

    @Query("select distinct assignment.participantId from MatchTeamAssignment assignment "
            + "where assignment.participantType = :type and assignment.participantId in :participantIds "
            + "and assignment.matchId <> :matchId")
    List<UUID> findParticipantIdsAssignedOutsideMatch(
            @Param("type") TeamParticipantType type,
            @Param("participantIds") Collection<UUID> participantIds,
            @Param("matchId") UUID matchId);

    @Modifying(flushAutomatically = true)
    @Query("delete from MatchTeamAssignment assignment where assignment.participantType = :type and assignment.participantId in :participantIds")
    void deleteAllByParticipantTypeAndParticipantIdIn(
            @Param("type") TeamParticipantType type,
            @Param("participantIds") Collection<UUID> participantIds);
}
