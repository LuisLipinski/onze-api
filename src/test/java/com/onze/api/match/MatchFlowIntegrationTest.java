package com.onze.api.match;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import com.onze.api.IntegrationTestSupport;
import com.onze.api.auth.AuthModels.AuthResponse;
import com.onze.api.auth.PasswordResetCodeRepository;
import com.onze.api.group.GroupInviteModels.InviteResponse;
import com.onze.api.group.GroupInviteRepository;
import com.onze.api.group.GroupMember;
import com.onze.api.group.GroupMemberRepository;
import com.onze.api.group.GroupRepository;
import com.onze.api.group.GroupScheduleRepository;
import com.onze.api.group.GroupModels.GroupResponse;
import com.onze.api.match.MatchModels.MatchResponse;
import com.onze.api.user.UserRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "security.jwt.secret=onze-match-integration-secret-with-at-least-32-bytes",
        "security.jwt.issuer=onze-api-match-integration-test",
        "notifications.expo.enabled=false",
        "dev.test-data.enabled=true",
        "matches.processing.initial-delay-ms=3600000"
})
@AutoConfigureMockMvc
class MatchFlowIntegrationTest extends IntegrationTestSupport {

    private static final ZoneId SAO_PAULO = ZoneId.of("America/Sao_Paulo");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private GroupRepository groupRepository;

    @Autowired
    private GroupMemberRepository groupMemberRepository;

    @Autowired
    private GroupScheduleRepository groupScheduleRepository;

    @Autowired
    private GroupInviteRepository groupInviteRepository;

    @Autowired
    private PasswordResetCodeRepository resetCodeRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private FootballMatchRepository matchRepository;

    @Autowired
    private MatchNotificationJobRepository notificationJobRepository;

    @BeforeEach
    void cleanDatabase() {
        groupInviteRepository.deleteAll();
        groupScheduleRepository.deleteAll();
        groupMemberRepository.deleteAll();
        groupRepository.deleteAll();
        resetCodeRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void shouldReturnStandardValidationErrorForInvalidMatchRequest() throws Exception {
        AuthResponse creator = register("match-validation@example.com", "Principal");
        GroupResponse group = createGroup(creator, "Pelada validada");
        LocalDate date = LocalDate.now(SAO_PAULO).plusDays(3);

        mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(date, "NONE", 10)
                                .replace("\"venue\": \"Arena Onze\"", "\"venue\": \"   \"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").value("Verifique os dados informados."));
    }

    @Test
    void shouldPersistTeamStatisticsBySideAndRestrictEditsToManagers() throws Exception {
        AuthResponse creator = register("stats-primary@example.com", "Admin Estatísticas");
        AuthResponse viewer = register("stats-viewer@example.com", "Torcedor");
        GroupResponse group = createGroup(creator, "Pelada com detalhes");
        join(viewer, createInvite(creator, group.id()).code());
        var result = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(LocalDate.now(SAO_PAULO).plusDays(3), "NONE", 10)))
                .andExpect(status().isCreated()).andReturn();
        MatchResponse match = jsonMapper.readValue(result.getResponse().getContentAsString(), MatchResponse.class);
        mockMvc.perform(put("/api/matches/{matchId}/live/start", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk());

        UUID playerAssignmentId = addPlayer(match.id(), 1, creator.user().id());

        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":1,\"type\":\"FOULS\",\"delta\":1}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":1,\"type\":\"SHOTS_ON_TARGET\",\"delta\":1,\"playerAssignmentId\":\""
                                + playerAssignmentId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.teamStatistics[0].shots").value(1))
                .andExpect(jsonPath("$.teamStatistics[0].shotsOnTarget").value(1))
                .andExpect(jsonPath("$.shotEvents[0].playerDisplayName").value("Admin Estatísticas"));
        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":2,\"type\":\"CORNERS\",\"delta\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.teamStatistics[1].corners").value(1));
        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":1,\"type\":\"SHOTS\",\"delta\":-1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TEAM_STATISTIC"));

        mockMvc.perform(get("/api/matches/{matchId}/live", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.teamStatistics[0].sideNumber").value(1))
                .andExpect(jsonPath("$.teamStatistics[1].sideNumber").value(2));
        mockMvc.perform(put("/api/matches/{matchId}/live/finish", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/matches/{matchId}/live", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.teamStatistics[0].shots").value(1))
                .andExpect(jsonPath("$.teamStatistics[1].corners").value(1));
    }

    @Test
    void attributesShotsAndGoalsToTheRightPlayersAndReversesThemOnDeletion() throws Exception {
        AuthResponse admin = register("own-goal-admin@example.com", "Artilheiro");
        AuthResponse defender = register("own-goal-defender@example.com", "Defensor");
        GroupResponse group = createGroup(admin, "Pelada com gols contra");
        join(defender, createInvite(admin, group.id()).code());
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(LocalDate.now(SAO_PAULO).plusDays(3), "NONE", 10)))
                .andExpect(status().isCreated()).andReturn();
        MatchResponse match = jsonMapper.readValue(created.getResponse().getContentAsString(), MatchResponse.class);
        mockMvc.perform(put("/api/matches/{matchId}/live/start", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk());
        UUID scorerId = addPlayer(match.id(), 1, admin.user().id());
        UUID defenderId = addPlayer(match.id(), 2, defender.user().id());

        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":1,\"type\":\"SHOTS\",\"delta\":1}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":2,\"type\":\"SHOTS\",\"delta\":1,\"playerAssignmentId\":\""
                                + scorerId + "\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":1,\"type\":\"SHOTS_ON_TARGET\",\"delta\":1,\"playerAssignmentId\":\""
                                + scorerId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.teamStatistics[0].shotsOnTarget").value(1))
                .andExpect(jsonPath("$.shotEvents[0].playerAssignmentId").value(scorerId.toString()));

        var normal = mockMvc.perform(post("/api/matches/{matchId}/live/goals", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scorerAssignmentId\":\"" + scorerId
                                + "\",\"penalty\":false,\"sideNumber\":1,\"ownGoal\":false}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.liveMatch.scores[0].score").value(1))
                .andExpect(jsonPath("$.liveMatch.teamStatistics[0].shots").value(2))
                .andExpect(jsonPath("$.liveMatch.teamStatistics[0].shotsOnTarget").value(2))
                .andExpect(jsonPath("$.liveMatch.teamStatistics[0].goalShots").value(1))
                .andReturn();
        String normalId = jsonMapper.readTree(normal.getResponse().getContentAsString())
                .path("event").path("id").asText();

        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":1,\"type\":\"SHOTS_ON_TARGET\",\"delta\":-1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.teamStatistics[0].shotsOnTarget").value(1))
                .andExpect(jsonPath("$.shotEvents.length()").value(0));
        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":1,\"type\":\"SHOTS_ON_TARGET\",\"delta\":-1}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/matches/{matchId}/live/goals", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scorerAssignmentId\":\"" + defenderId
                                + "\",\"penalty\":false,\"sideNumber\":1,\"ownGoal\":false}"))
                .andExpect(status().isBadRequest());
        var own = mockMvc.perform(post("/api/matches/{matchId}/live/goals", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scorerAssignmentId\":\"" + defenderId
                                + "\",\"penalty\":false,\"sideNumber\":1,\"ownGoal\":true}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.event.sideNumber").value(1))
                .andExpect(jsonPath("$.event.ownGoal").value(true))
                .andExpect(jsonPath("$.event.shotRecorded").value(false))
                .andExpect(jsonPath("$.liveMatch.scores[0].score").value(2))
                .andExpect(jsonPath("$.liveMatch.teamStatistics[0].shotsOnTarget").value(1))
                .andReturn();
        String ownId = jsonMapper.readTree(own.getResponse().getContentAsString())
                .path("event").path("id").asText();

        mockMvc.perform(delete("/api/matches/{matchId}/live/goals/{eventId}", match.id(), ownId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scores[0].score").value(1))
                .andExpect(jsonPath("$.teamStatistics[0].shotsOnTarget").value(1));
        mockMvc.perform(delete("/api/matches/{matchId}/live/goals/{eventId}", match.id(), normalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scores[0].score").value(0))
                .andExpect(jsonPath("$.teamStatistics[0].shotsOnTarget").value(0));
    }

    @Test
    void tracksFoulsPenaltyAwardMissedAndScoredKicksAndRevertsTheLinkedGoal() throws Exception {
        AuthResponse admin = register("foul-admin@example.com", "Atacante");
        AuthResponse defender = register("foul-defender@example.com", "Defensor");
        GroupResponse group = createGroup(admin, "Pelada com pênalti em jogo");
        join(defender, createInvite(admin, group.id()).code());
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(LocalDate.now(SAO_PAULO).plusDays(3), "NONE", 10)))
                .andExpect(status().isCreated()).andReturn();
        MatchResponse match = jsonMapper.readValue(created.getResponse().getContentAsString(), MatchResponse.class);
        mockMvc.perform(put("/api/matches/{matchId}/live/start", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk());
        UUID attackerId = addPlayer(match.id(), 1, admin.user().id());
        UUID defenderId = addPlayer(match.id(), 2, defender.user().id());

        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":2,\"type\":\"FOULS\",\"delta\":1}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/matches/{matchId}/live/fouls", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(defender))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"offenderAssignmentId\":\"" + defenderId + "\",\"penalty\":true}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/matches/{matchId}/live/fouls", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"offenderAssignmentId\":\"" + defenderId + "\",\"penalty\":true}"))
                .andExpect(status().isBadRequest());

        String awardBody = "{\"offenderAssignmentId\":\"" + defenderId
                + "\",\"victimAssignmentId\":\"" + attackerId + "\",\"penalty\":true}";
        var regularFoul = mockMvc.perform(post("/api/matches/{matchId}/live/fouls", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(awardBody.replace("\"penalty\":true", "\"penalty\":false")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.foulEvents[0].offenderSideNumber").value(2))
                .andExpect(jsonPath("$.foulEvents[0].victimSideNumber").value(1))
                .andExpect(jsonPath("$.teamStatistics[0].fouls").value(1))
                .andReturn();
        String regularId = jsonMapper.readTree(regularFoul.getResponse().getContentAsString())
                .path("foulEvents").get(0).path("id").asText();
        mockMvc.perform(delete("/api/matches/{matchId}/live/fouls/{eventId}", match.id(), regularId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.foulEvents.length()").value(0));
        var award = mockMvc.perform(post("/api/matches/{matchId}/live/fouls", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(awardBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.foulEvents[0].victimDisplayName").value("Atacante"))
                .andExpect(jsonPath("$.foulEvents[0].scored").isEmpty())
                .andExpect(jsonPath("$.foulEvents[0].resolvedAt").isEmpty())
                .andExpect(jsonPath("$.teamStatistics[0].sideNumber").value(2))
                .andExpect(jsonPath("$.teamStatistics[0].fouls").value(1))
                .andReturn();
        String awardId = jsonMapper.readTree(award.getResponse().getContentAsString())
                .path("foulEvents").get(0).path("id").asText();
        mockMvc.perform(post("/api/matches/{matchId}/live/fouls/{eventId}/resolve", match.id(), awardId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"takerAssignmentId\":\"" + defenderId + "\",\"scored\":false}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/matches/{matchId}/live/fouls/{eventId}/resolve", match.id(), awardId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"takerAssignmentId\":\"" + attackerId + "\",\"scored\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.foulEvents[0].scored").value(false))
                .andExpect(jsonPath("$.foulEvents[0].resolvedAt").isNotEmpty())
                .andExpect(jsonPath("$.foulEvents[0].resolutionElapsedSeconds").isNumber())
                .andExpect(jsonPath("$.foulEvents[0].takerDisplayName").value("Atacante"))
                .andExpect(jsonPath("$.teamStatistics[0].shots").value(1))
                .andExpect(jsonPath("$.teamStatistics[0].shotsOnTarget").value(0));
        mockMvc.perform(post("/api/matches/{matchId}/live/team-statistics", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sideNumber\":1,\"type\":\"SHOTS\",\"delta\":-1}"))
                .andExpect(status().isBadRequest());

        var second = mockMvc.perform(post("/api/matches/{matchId}/live/fouls", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(awardBody))
                .andExpect(status().isCreated()).andReturn();
        String secondId = jsonMapper.readTree(second.getResponse().getContentAsString())
                .path("foulEvents").get(0).path("id").asText();
        var converted = mockMvc.perform(post("/api/matches/{matchId}/live/fouls/{eventId}/resolve", match.id(), secondId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"takerAssignmentId\":\"" + attackerId + "\",\"scored\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scores[0].score").value(1))
                .andExpect(jsonPath("$.teamStatistics[0].shots").value(2))
                .andExpect(jsonPath("$.teamStatistics[0].shotsOnTarget").value(1))
                .andExpect(jsonPath("$.foulEvents[0].scored").value(true))
                .andReturn();
        String goalId = jsonMapper.readTree(converted.getResponse().getContentAsString())
                .path("foulEvents").get(0).path("goalEventId").asText();
        mockMvc.perform(delete("/api/matches/{matchId}/live/goals/{eventId}", match.id(), goalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(delete("/api/matches/{matchId}/live/fouls/{eventId}", match.id(), secondId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scores[0].score").value(0))
                .andExpect(jsonPath("$.teamStatistics[0].shots").value(1))
                .andExpect(jsonPath("$.teamStatistics[1].fouls").value(1));
    }

    private UUID addPlayer(UUID matchId, int sideNumber, UUID userId) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO match_team_assignments
                    (id, match_id, team_number, participant_type, participant_id,
                     assigned_role, assignment_reason, position_origin)
                VALUES (?, ?, ?, 'MEMBER', ?, 'DEFENDER', 'MANUAL_ADMIN_CHANGE', 'MANUAL')
                """, id, matchId, sideNumber, userId);
        return id;
    }

    @Test
    void shouldFinishLastPeriodOnlyAfterAddedTimeAndKeepShootoutSeparateFromGoals() throws Exception {
        AuthResponse creator = register("timed-shootout@example.com", "Principal Tempos");
        GroupResponse group = createGroup(creator, "Pelada com pênaltis");
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(timedMatchBody(LocalDate.now(SAO_PAULO).plusDays(3), false, true)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.periodCount").value(1))
                .andExpect(jsonPath("$.penaltyShootoutEnabled").value(true))
                .andReturn();
        MatchResponse match = jsonMapper.readValue(
                created.getResponse().getContentAsString(), MatchResponse.class);
        mockMvc.perform(put("/api/matches/{matchId}/live/start", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk());

        mockMvc.perform(put("/api/matches/{matchId}/live/period/added-time", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"minutes\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.periods[0].addedTimeMinutes").value(1));
        mockMvc.perform(put("/api/matches/{matchId}/live/period/finish", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MATCH_PERIOD_NOT_READY"));

        jdbcTemplate.update(
                "UPDATE match_periods SET started_at = NOW() - INTERVAL '3 minutes' WHERE match_id = ?",
                match.id());
        mockMvc.perform(put("/api/matches/{matchId}/live/period/finish", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.phase").value("PENALTY_SHOOTOUT"))
                .andExpect(jsonPath("$.scores[0].score").value(0));

        StringBuilder lineup = new StringBuilder("{\"takers\":[");
        for (int team = 1; team <= 2; team++) {
            for (int order = 1; order <= 5; order++) {
                if (lineup.charAt(lineup.length() - 1) != '[') lineup.append(',');
                lineup.append("{\"teamNumber\":").append(team)
                        .append(",\"kickOrder\":").append(order)
                        .append(",\"displayName\":\"Jogador ").append(team)
                        .append('-').append(order).append("\"}");
            }
        }
        lineup.append("]}");
        mockMvc.perform(put("/api/matches/{matchId}/live/penalties/lineup", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lineup.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.penaltyShootout.status").value("IN_PROGRESS"));
        for (int kick = 0; kick < 6; kick++) {
            mockMvc.perform(post("/api/matches/{matchId}/live/penalties/attempts", match.id())
                            .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"scored\":" + (kick % 2 == 0) + "}"))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/matches/{matchId}/live", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.penaltyShootout.status").value("AWAITING_CONFIRMATION"))
                .andExpect(jsonPath("$.penaltyShootout.winnerTeamNumber").value(1))
                .andExpect(jsonPath("$.penaltyShootout.teamOneScore").value(3))
                .andExpect(jsonPath("$.goalEvents.length()").value(0))
                .andExpect(jsonPath("$.scores[0].score").value(0));
        mockMvc.perform(put("/api/matches/{matchId}/live/penalties/confirm-winner", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FINISHED"))
                .andExpect(jsonPath("$.penaltyShootout.status").value("COMPLETED"));
    }

    @Test
    void shouldPlayOvertimeOnlyForATieAndFinishAfterItsLastPeriod() throws Exception {
        AuthResponse creator = register("timed-overtime@example.com", "Principal Prorrogação");
        GroupResponse group = createGroup(creator, "Pelada com prorrogação");
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(timedMatchBody(LocalDate.now(SAO_PAULO).plusDays(3), true, false)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.overtimePeriodCount").value(1))
                .andReturn();
        MatchResponse match = jsonMapper.readValue(
                created.getResponse().getContentAsString(), MatchResponse.class);
        mockMvc.perform(put("/api/matches/{matchId}/live/start", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk());
        jdbcTemplate.update(
                "UPDATE match_periods SET started_at = NOW() - INTERVAL '3 minutes' WHERE match_id = ?",
                match.id());
        mockMvc.perform(put("/api/matches/{matchId}/live/period/finish", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        mockMvc.perform(put("/api/matches/{matchId}/live/period/start-next", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phase").value("OVERTIME"))
                .andExpect(jsonPath("$.periods[1].periodType").value("OVERTIME"));
        jdbcTemplate.update(
                "UPDATE match_periods SET started_at = NOW() - INTERVAL '3 minutes' "
                        + "WHERE match_id = ? AND period_type = 'OVERTIME'",
                match.id());
        mockMvc.perform(put("/api/matches/{matchId}/live/period/finish", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FINISHED"))
                .andExpect(jsonPath("$.phase").value("FINISHED"));
    }

    @Test
    void shouldCreateOneOffMatchLetMembersConfirmAndEnforcePlayerLimit() throws Exception {
        AuthResponse creator = register("match-primary@example.com", "Principal");
        AuthResponse firstMember = register("match-first@example.com", "Primeiro");
        AuthResponse secondMember = register("match-second@example.com", "Segundo");
        GroupResponse group = createGroup(creator, "Pelada avulsa");
        InviteResponse invite = createInvite(creator, group.id());
        join(firstMember, invite.code());
        join(secondMember, invite.code());
        setGoalkeeperProfiles(group.id(), creator, firstMember, secondMember);

        LocalDate date = LocalDate.now(SAO_PAULO).plusDays(3);
        var createResult = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(date, "NONE", 2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.recurrence").value("NONE"))
                .andExpect(jsonPath("$.attendanceOpen").value(true))
                .andExpect(jsonPath("$.goingCount").value(0))
                .andReturn();
        MatchResponse match = jsonMapper.readValue(
                createResult.getResponse().getContentAsString(),
                MatchResponse.class);

        mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(firstMember))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(date, "NONE", 10)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("GROUP_ACCESS_DENIED"));

        confirmAttendance(match.id(), creator, "GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.goingCount").value(1))
                .andExpect(jsonPath("$.myAttendance").value("GOING"));
        confirmAttendance(match.id(), firstMember, "GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.goingCount").value(2));
        confirmAttendance(match.id(), secondMember, "GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myAttendance").value("WAITLISTED"))
                .andExpect(jsonPath("$.myWaitlistPosition").value(1));

        confirmAttendance(match.id(), creator, "NOT_GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.goingCount").value(2))
                .andExpect(jsonPath("$.notGoingCount").value(1));
        confirmAttendance(match.id(), secondMember, "GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.goingCount").value(2));

        mockMvc.perform(get("/api/matches/upcoming")
                        .header(HttpHeaders.AUTHORIZATION, bearer(firstMember)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].groupName").value("Pelada avulsa"))
                .andExpect(jsonPath("$[0].attendances.length()").value(3));

        mockMvc.perform(delete("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(firstMember)))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(firstMember)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.attendanceOpen").value(false));
    }

    @Test
    void shouldOpenNextWeeklyAttendanceAtNineAndAllowDelegatedAdminToManageSeries() throws Exception {
        AuthResponse creator = register("weekly-primary@example.com", "Principal Semanal");
        AuthResponse admin = register("weekly-admin@example.com", "Admin Semanal");
        GroupResponse group = createGroup(creator, "Pelada semanal");
        InviteResponse invite = createInvite(creator, group.id());
        join(admin, invite.code());
        GroupMember adminMembership = groupMemberRepository
                .findByGroupIdAndUserId(group.id(), admin.user().id())
                .orElseThrow();

        mockMvc.perform(put("/api/groups/{groupId}/members/{memberId}/promote", group.id(), adminMembership.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk());

        LocalDate date = LocalDate.now(SAO_PAULO).plusDays(4);
        mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(date, "WEEKLY", 18)))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/groups/{groupId}/members/{memberId}/permissions", group.id(), adminMembership.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permissions": ["SCHEDULE_GAMES", "CANCEL_GAMES"]}
                                """))
                .andExpect(status().isOk());

        var createResult = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(date, "WEEKLY", 18)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.recurrence").value("WEEKLY"))
                .andExpect(jsonPath("$.seriesActive").value(true))
                .andExpect(jsonPath("$.attendanceOpen").value(true))
                .andReturn();
        MatchResponse first = jsonMapper.readValue(
                createResult.getResponse().getContentAsString(),
                MatchResponse.class);

        MatchResponse[] initialMatches = listGroupMatches(admin, group.id());
        assertThat(initialMatches).hasSize(4);
        MatchResponse second = initialMatches[1];
        assertThat(second.attendanceOpen()).isFalse();
        assertThat(second.attendanceOpensAt().atZone(SAO_PAULO).toLocalTime().getHour()).isEqualTo(9);
        assertThat(second.attendanceOpensAt().atZone(SAO_PAULO).toLocalDate())
                .isEqualTo(first.startsAt().atZone(SAO_PAULO).toLocalDate().plusDays(1));
        assertThat(second.signupDeadline().atZone(SAO_PAULO).toLocalDateTime())
                .isEqualTo(first.signupDeadline().atZone(SAO_PAULO).toLocalDateTime().plusWeeks(1));

        jdbcTemplate.update(
                "UPDATE football_matches SET attendance_opens_at = NOW() - INTERVAL '1 minute' WHERE id = ?",
                second.id());

        mockMvc.perform(get("/api/matches/{matchId}", second.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendanceOpen").value(true));

        MatchResponse[] afterOpening = listGroupMatches(admin, group.id());
        assertThat(afterOpening).hasSize(4);
        assertThat(matchRepository.count()).isEqualTo(4);
        assertThat(notificationJobRepository.count()).isEqualTo(2);

        MatchResponse third = afterOpening[2];
        mockMvc.perform(delete("/api/matches/{matchId}", second.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isNoContent());
        assertThat(listGroupMatches(admin, group.id())).hasSize(4);
        assertThat(matchRepository.count()).isEqualTo(5);
        assertThat(notificationJobRepository.findAll())
                .extracting(MatchNotificationJob::getNotificationType)
                .contains(MatchNotificationType.MATCH_CANCELLED);
        mockMvc.perform(get("/api/matches/{matchId}", third.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seriesActive").value(true));

        mockMvc.perform(delete("/api/match-series/{seriesId}", first.seriesId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/matches/{matchId}", third.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.seriesActive").value(false));
        assertThat(notificationJobRepository.findAll())
                .extracting(MatchNotificationJob::getNotificationType)
                .contains(MatchNotificationType.SERIES_CANCELLED);
    }

    @Test
    void shouldKeepFourWeeklyMatchesOnHomeAndGroupAfterFinishingTheNearestOne() throws Exception {
        AuthResponse creator = register("weekly-window@example.com", "Principal Janela Semanal");
        GroupResponse group = createGroup(creator, "Pelada com quatro jogos");
        LocalDate date = LocalDate.now(SAO_PAULO).plusDays(4);

        var createResult = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(date, "WEEKLY", 18)))
                .andExpect(status().isCreated())
                .andReturn();
        MatchResponse first = jsonMapper.readValue(
                createResult.getResponse().getContentAsString(),
                MatchResponse.class);

        MatchResponse[] initialGroupMatches = listGroupMatches(creator, group.id());
        MatchResponse[] initialHomeMatches = listUpcomingMatches(creator);
        assertThat(initialGroupMatches).hasSize(4);
        assertThat(initialHomeMatches).hasSize(4);
        assertThat(initialHomeMatches)
                .extracting(MatchResponse::id)
                .containsExactlyElementsOf(
                        java.util.Arrays.stream(initialGroupMatches).map(MatchResponse::id).toList());
        assertThat(matchRepository.count()).isEqualTo(4);

        mockMvc.perform(put("/api/matches/{matchId}/live/start", first.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));

        MatchResponse[] whileInProgress = listUpcomingMatches(creator);
        assertThat(whileInProgress).hasSize(4);
        assertThat(whileInProgress)
                .extracting(MatchResponse::id)
                .contains(first.id());
        assertThat(matchRepository.count()).isEqualTo(4);

        mockMvc.perform(put("/api/matches/{matchId}/live/finish", first.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FINISHED"));

        MatchResponse[] nextGroupMatches = listGroupMatches(creator, group.id());
        MatchResponse[] nextHomeMatches = listUpcomingMatches(creator);
        assertThat(nextGroupMatches).hasSize(4);
        assertThat(nextHomeMatches).hasSize(4);
        assertThat(nextGroupMatches)
                .extracting(MatchResponse::id)
                .doesNotContain(first.id());
        assertThat(nextHomeMatches)
                .extracting(MatchResponse::id)
                .containsExactlyElementsOf(
                        java.util.Arrays.stream(nextGroupMatches).map(MatchResponse::id).toList());
        assertThat(nextGroupMatches[3].startsAt())
                .isEqualTo(initialGroupMatches[3].startsAt().plusSeconds(7 * 24 * 60 * 60));
        assertThat(matchRepository.count()).isEqualTo(5);
    }

    @Test
    void shouldTrackPaymentsNotifyFullTeamAndQueueCancellation() throws Exception {
        AuthResponse creator = register("payment-primary@example.com", "Principal Pagamentos");
        AuthResponse member = register("payment-member@example.com", "Jogador Pagamentos");
        AuthResponse replacement = register("payment-replacement@example.com", "Jogador Reposição");
        GroupResponse group = createGroup(creator, "Pelada com PIX");
        InviteResponse invite = createInvite(creator, group.id());
        join(member, invite.code());
        join(replacement, invite.code());
        setGoalkeeperProfiles(group.id(), creator, member, replacement);

        mockMvc.perform(put("/api/groups/{groupId}/details", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "defaultPaymentEnabled": true,
                                  "defaultPaymentAmount": 25.50,
                                  "defaultPixKey": "pix@onze.app",
                                  "schedules": []
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultPaymentAmount").value(25.50))
                .andExpect(jsonPath("$.defaultPixKey").value("pix@onze.app"));

        LocalDate date = LocalDate.now(SAO_PAULO).plusDays(3);
        var createResult = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paidMatchBody(date, 2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentRequired").value(true))
                .andExpect(jsonPath("$.paymentAmount").value(25.50))
                .andExpect(jsonPath("$.pixKey").value("pix@onze.app"))
                .andReturn();
        MatchResponse match = jsonMapper.readValue(
                createResult.getResponse().getContentAsString(),
                MatchResponse.class);

        confirmAttendance(match.id(), creator, "GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("PENDING"));
        confirmAttendance(match.id(), member, "GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("PENDING"))
                .andExpect(jsonPath("$.goingCount").value(2));

        mockMvc.perform(put("/api/matches/{matchId}/payment/reported", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("REPORTED"));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/confirm",
                        match.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isForbidden());

        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/confirm",
                        match.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendances[1].paymentStatus").value("PAID"));

        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("PAID"))
                .andExpect(jsonPath("$.attendances[0].paymentStatus").value(nullValue()));

        confirmAttendance(match.id(), member, "NOT_GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.goingCount").value(1))
                .andExpect(jsonPath("$.myPaymentStatus").value("PAID"))
                .andExpect(jsonPath("$.myPaymentSettlementStatus").value("PENDING"));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/settlement",
                        match.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolution": "REFUNDED"}
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/settlement",
                        match.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolution": "NOT_RECEIVED"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_PAYMENT_SETTLEMENT_RESOLUTION"));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/replacements/{departedUserId}",
                        match.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"replacementUserId": "%s"}
                                """.formatted(replacement.user().id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.goingCount").value(2))
                .andExpect(jsonPath("$.attendances[1].settlementAvailable").value(true));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/settlement",
                        match.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolution": "REFUNDED"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendances[1].paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.attendances[1].paymentSettlementStatus").value("REFUNDED"));

        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentSettlementStatus").value("REFUNDED"))
                .andExpect(jsonPath("$.attendances[0].paymentSettlementStatus").value(nullValue()));

        assertThat(notificationJobRepository.findAll())
                .extracting(MatchNotificationJob::getNotificationType)
                .contains(
                        MatchNotificationType.MATCH_CREATED,
                        MatchNotificationType.TEAM_FULL,
                        MatchNotificationType.PAYMENT_REPORTED,
                        MatchNotificationType.PAYMENT_CONFIRMED,
                        MatchNotificationType.PAYMENT_SETTLEMENT_REQUIRED,
                        MatchNotificationType.PAYMENT_SETTLEMENT_RESOLVED);

        mockMvc.perform(delete("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isNoContent());

        assertThat(notificationJobRepository.findAll())
                .extracting(MatchNotificationJob::getNotificationType)
                .contains(MatchNotificationType.MATCH_CANCELLED);
        assertThat(notificationJobRepository.findAll())
                .extracting(MatchNotificationJob::getDeduplicationKey)
                .doesNotHaveDuplicates();
    }

    @Test
    void shouldCancelUnpaidChargeAndReviewPaymentReportedBeforeWithdrawal() throws Exception {
        AuthResponse creator = register("withdrawal-primary@example.com", "Principal Acertos");
        AuthResponse member = register("withdrawal-member@example.com", "Jogador Acertos");
        GroupResponse group = createGroup(creator, "Pelada com acertos");
        InviteResponse invite = createInvite(creator, group.id());
        join(member, invite.code());

        mockMvc.perform(put("/api/groups/{groupId}/details", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "defaultPaymentEnabled": true,
                                  "defaultPaymentAmount": 20.00,
                                  "defaultPixKey": "acertos@onze.app",
                                  "schedules": []
                                }
                                """))
                .andExpect(status().isOk());

        LocalDate date = LocalDate.now(SAO_PAULO).plusDays(3);
        var createResult = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paidMatchBody(date, 4)))
                .andExpect(status().isCreated())
                .andReturn();
        MatchResponse match = jsonMapper.readValue(
                createResult.getResponse().getContentAsString(),
                MatchResponse.class);

        confirmAttendance(match.id(), member, "GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("PENDING"));
        confirmAttendance(match.id(), member, "NOT_GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.myPaymentSettlementStatus").value(nullValue()));

        confirmAttendance(match.id(), member, "GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("PENDING"));
        mockMvc.perform(put("/api/matches/{matchId}/payment/reported", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("REPORTED"));
        confirmAttendance(match.id(), member, "NOT_GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("REPORTED"))
                .andExpect(jsonPath("$.myPaymentSettlementStatus").value("REVIEW_REQUIRED"));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/settlement",
                        match.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolution": "NOT_RECEIVED"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendances[0].paymentStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.attendances[0].paymentSettlementStatus").value("NOT_RECEIVED"));
    }

    @Test
    void shouldReserveCreditForNextMatchConsumeItOnAttendanceAndReturnItOnWithdrawal() throws Exception {
        AuthResponse creator = register("credit-primary@example.com", "Principal Créditos");
        AuthResponse member = register("credit-member@example.com", "Jogador com Crédito");
        GroupResponse group = createGroup(creator, "Pelada com carteira");
        InviteResponse invite = createInvite(creator, group.id());
        join(member, invite.code());

        mockMvc.perform(put("/api/groups/{groupId}/details", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "defaultPaymentEnabled": true,
                                  "defaultPaymentAmount": 20.00,
                                  "defaultPixKey": "carteira@onze.app",
                                  "schedules": []
                                }
                                """))
                .andExpect(status().isOk());

        LocalDate firstDate = LocalDate.now(SAO_PAULO).plusDays(3);
        var firstResult = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paidMatchBody(firstDate, 10)))
                .andExpect(status().isCreated())
                .andReturn();
        MatchResponse firstMatch = jsonMapper.readValue(
                firstResult.getResponse().getContentAsString(),
                MatchResponse.class);

        confirmAttendance(firstMatch.id(), member, "GOING").andExpect(status().isOk());
        mockMvc.perform(put("/api/matches/{matchId}/payment/reported", firstMatch.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk());
        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/confirm",
                        firstMatch.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk());
        confirmAttendance(firstMatch.id(), member, "NOT_GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentSettlementStatus").value("PENDING"));
        mockMvc.perform(put(
                        "/api/matches/{matchId}/replacements/{departedUserId}",
                        firstMatch.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"replacementUserId": "%s"}
                                """.formatted(creator.user().id())))
                .andExpect(status().isOk());
        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/settlement",
                        firstMatch.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolution": "CREDITED"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendances[0].paymentSettlementStatus").value("CREDITED"));

        mockMvc.perform(get("/api/groups/{groupId}/credits", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].userId").value(member.user().id().toString()))
                .andExpect(jsonPath("$[0].availableAmount").value(20.00))
                .andExpect(jsonPath("$[0].allocatedAmount").value(0));

        LocalDate secondDate = firstDate.plusDays(1);
        var secondResult = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paidMatchBody(secondDate, 10)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.attendances[0].userId").value(member.user().id().toString()))
                .andExpect(jsonPath("$.attendances[0].status").value("PENDING"))
                .andExpect(jsonPath("$.attendances[0].paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.attendances[0].creditAppliedAmount").value(20.00))
                .andExpect(jsonPath("$.attendances[0].creditAllocationStatus").value("RESERVED"))
                .andReturn();
        MatchResponse secondMatch = jsonMapper.readValue(
                secondResult.getResponse().getContentAsString(),
                MatchResponse.class);

        mockMvc.perform(get("/api/matches/{matchId}", secondMatch.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myAttendance").value("PENDING"))
                .andExpect(jsonPath("$.myPaymentStatus").value("PAID"))
                .andExpect(jsonPath("$.myCreditAllocationStatus").value("RESERVED"))
                .andExpect(jsonPath("$.myRemainingPaymentAmount").value(0));

        confirmAttendance(secondMatch.id(), member, "GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("PAID"))
                .andExpect(jsonPath("$.myCreditAllocationStatus").value("APPLIED"));

        confirmAttendance(secondMatch.id(), member, "NOT_GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("PAID"))
                .andExpect(jsonPath("$.myPaymentSettlementStatus").value("PENDING"))
                .andExpect(jsonPath("$.attendances[0].replacementRequiredAt").isNotEmpty())
                .andExpect(jsonPath("$.attendances[0].settlementAvailable").value(false));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/replacements/{departedUserId}",
                        secondMatch.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"replacementUserId": "%s"}
                                """.formatted(creator.user().id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendances[0].settlementAvailable").value(true));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/settlement",
                        secondMatch.id(),
                        member.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolution": "CREDITED"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendances[0].paymentSettlementStatus").value("CREDITED"));

        mockMvc.perform(get("/api/groups/{groupId}/credits", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].availableAmount").value(20.00))
                .andExpect(jsonPath("$[0].allocationStatus").value(nullValue()));
    }

    @Test
    void shouldOpenSettlementsOnCancellationAndResolveSelectedPlayersInBulk() throws Exception {
        AuthResponse creator = register("bulk-primary@example.com", "Principal em Lote");
        AuthResponse firstMember = register("bulk-first@example.com", "Primeiro Pago");
        AuthResponse secondMember = register("bulk-second@example.com", "Segundo Pago");
        GroupResponse group = createGroup(creator, "Pelada cancelada");
        InviteResponse invite = createInvite(creator, group.id());
        join(firstMember, invite.code());
        join(secondMember, invite.code());

        mockMvc.perform(put("/api/groups/{groupId}/details", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "defaultPaymentEnabled": true,
                                  "defaultPaymentAmount": 20.00,
                                  "defaultPixKey": "cancelado@onze.app",
                                  "schedules": []
                                }
                                """))
                .andExpect(status().isOk());

        var createResult = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paidMatchBody(LocalDate.now(SAO_PAULO).plusDays(3), 10)))
                .andExpect(status().isCreated())
                .andReturn();
        MatchResponse match = jsonMapper.readValue(
                createResult.getResponse().getContentAsString(),
                MatchResponse.class);

        for (AuthResponse player : List.of(firstMember, secondMember)) {
            confirmAttendance(match.id(), player, "GOING").andExpect(status().isOk());
            mockMvc.perform(put("/api/matches/{matchId}/payment/reported", match.id())
                            .header(HttpHeaders.AUTHORIZATION, bearer(player)))
                    .andExpect(status().isOk());
            mockMvc.perform(put(
                            "/api/matches/{matchId}/payments/{playerUserId}/confirm",
                            match.id(),
                            player.user().id())
                            .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(delete("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.attendances[0].paymentSettlementStatus").value("PENDING"))
                .andExpect(jsonPath("$.attendances[1].paymentSettlementStatus").value("PENDING"));
        mockMvc.perform(get("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(match.id().toString()))
                .andExpect(jsonPath("$[0].status").value("CANCELLED"));

        mockMvc.perform(put("/api/matches/{matchId}/payment-settlements", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "playerUserIds": ["%s", "%s"],
                                  "resolution": "CREDITED"
                                }
                                """.formatted(firstMember.user().id(), secondMember.user().id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendances[0].paymentSettlementStatus").value("CREDITED"))
                .andExpect(jsonPath("$.attendances[1].paymentSettlementStatus").value("CREDITED"));

        mockMvc.perform(get("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(get("/api/groups/{groupId}/credits", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].availableAmount").value(20.00))
                .andExpect(jsonPath("$[1].availableAmount").value(20.00));
    }

    @Test
    void shouldEnforceDeadlinesAndAllowPaidWithdrawalWithAdministratorReplacement() throws Exception {
        AuthResponse creator = register("deadlines-primary@example.com", "Principal Prazos");
        AuthResponse unpaid = register("deadlines-unpaid@example.com", "Jogador Pendente");
        AuthResponse paid = register("deadlines-paid@example.com", "Jogador Pago");
        AuthResponse reported = register("deadlines-reported@example.com", "Pagamento Informado");
        AuthResponse late = register("deadlines-late@example.com", "Jogador Atrasado");
        GroupResponse group = createGroup(creator, "Pelada com prazos");
        InviteResponse invite = createInvite(creator, group.id());
        for (AuthResponse member : List.of(unpaid, paid, reported, late)) {
            join(member, invite.code());
        }

        mockMvc.perform(put("/api/groups/{groupId}/details", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "defaultPaymentEnabled": true,
                                  "defaultPaymentAmount": 20.00,
                                  "defaultPixKey": "prazos@onze.app",
                                  "schedules": []
                                }
                                """))
                .andExpect(status().isOk());

        LocalDate matchDate = LocalDate.now(SAO_PAULO).plusDays(3);
        var createResult = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paidMatchWithDeadlinesBody(matchDate, 10)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.signupOpen").value(true))
                .andExpect(jsonPath("$.paymentOpen").value(true))
                .andExpect(jsonPath("$.signupDeadline").isNotEmpty())
                .andExpect(jsonPath("$.paymentDeadline").isNotEmpty())
                .andReturn();
        MatchResponse match = jsonMapper.readValue(
                createResult.getResponse().getContentAsString(),
                MatchResponse.class);

        for (AuthResponse member : List.of(unpaid, paid, reported)) {
            confirmAttendance(match.id(), member, "GOING")
                    .andExpect(status().isOk());
        }

        mockMvc.perform(put("/api/matches/{matchId}/payment/reported", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(paid)))
                .andExpect(status().isOk());
        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/confirm",
                        match.id(),
                        paid.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/matches/{matchId}/payment/reported", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(reported)))
                .andExpect(status().isOk());

        jdbcTemplate.update(
                """
                        UPDATE football_matches
                        SET signup_deadline = NOW() - INTERVAL '2 minutes',
                            payment_deadline = NOW() - INTERVAL '1 minute'
                        WHERE id = ?
                        """,
                match.id());

        confirmAttendance(match.id(), late, "GOING")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SIGNUP_DEADLINE_PASSED"));

        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(unpaid)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signupOpen").value(false))
                .andExpect(jsonPath("$.paymentOpen").value(false))
                .andExpect(jsonPath("$.myAttendance").value("NOT_GOING"))
                .andExpect(jsonPath("$.myPaymentStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.myPaymentDeadlineRemovedAt").isNotEmpty())
                .andExpect(jsonPath("$.goingCount").value(2));

        confirmAttendance(match.id(), paid, "NOT_GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myAttendance").value("NOT_GOING"))
                .andExpect(jsonPath("$.myPaymentSettlementStatus").value("PENDING"))
                .andExpect(jsonPath("$.attendances[1].replacementRequiredAt").isNotEmpty())
                .andExpect(jsonPath("$.attendances[1].settlementAvailable").value(false));

        confirmAttendance(match.id(), paid, "GOING")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ADMINISTRATOR_REENTRY_REQUIRED"));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/settlement",
                        match.id(),
                        paid.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolution": "REFUNDED"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REPLACEMENT_REQUIRED_FOR_SETTLEMENT"));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/replacements/{departedUserId}",
                        match.id(),
                        paid.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"replacementUserId": "%s"}
                                """.formatted(late.user().id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendances[1].replacementUserId")
                        .value(late.user().id().toString()))
                .andExpect(jsonPath("$.attendances[1].replacementDisplayName")
                        .value("Jogador Atrasado"))
                .andExpect(jsonPath("$.attendances[1].settlementAvailable").value(true))
                .andExpect(jsonPath("$.attendances[3].status").value("GOING"));

        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(late)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canReportPayment").value(true));
        mockMvc.perform(put("/api/matches/{matchId}/payment/reported", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(late)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentStatus").value("REPORTED"));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/payments/{playerUserId}/settlement",
                        match.id(),
                        paid.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolution": "REFUNDED"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendances[1].paymentSettlementStatus").value("REFUNDED"));

        confirmAttendance(match.id(), reported, "NOT_GOING")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myPaymentSettlementStatus").value("REVIEW_REQUIRED"));

        mockMvc.perform(put(
                        "/api/matches/{matchId}/replacements/{departedUserId}",
                        match.id(),
                        reported.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"replacementUserId": "%s"}
                                """.formatted(reported.user().id())))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(reported)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myAttendance").value("GOING"))
                .andExpect(jsonPath("$.myPaymentStatus").value("REPORTED"))
                .andExpect(jsonPath("$.myPaymentSettlementStatus").value(nullValue()))
                .andExpect(jsonPath("$.canWithdraw").value(true));

        assertThat(notificationJobRepository.findAll())
                .extracting(MatchNotificationJob::getNotificationType)
                .contains(MatchNotificationType.PAYMENT_DEADLINE_REMOVAL);
    }

    @Test
    void shouldIsolateOperationalPermissionsAndApplyRevocationImmediately() throws Exception {
        AuthResponse primary = register("scopes-primary@example.com", "Principal");
        AuthResponse admin = register("scopes-admin@example.com", "Admin");
        AuthResponse player = register("scopes-player@example.com", "Jogador");
        GroupResponse group = createGroup(primary, "Permissões por área");
        String code = createInvite(primary, group.id()).code();
        join(admin, code);
        join(player, code);
        GroupMember membership = groupMemberRepository
                .findByGroupIdAndUserId(group.id(), admin.user().id()).orElseThrow();
        mockMvc.perform(put("/api/groups/{groupId}/members/{memberId}/promote", group.id(), membership.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(primary)))
                .andExpect(status().isOk());
        setAdminPermissions(primary, group.id(), membership.getId(), "SCHEDULE_GAMES");
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paidMatchBody(LocalDate.now(SAO_PAULO).plusDays(3), 14)
                                .replace("\"paymentRequired\": true", "\"paymentRequired\": true, \"paymentAmount\": 20, \"pixKey\": \"pix@example.com\"")))
                .andExpect(status().isCreated()).andReturn();
        MatchResponse match = jsonMapper.readValue(created.getResponse().getContentAsString(), MatchResponse.class);
        confirmAttendance(match.id(), player, "GOING").andExpect(status().isOk());

        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canManage").value(true))
                .andExpect(jsonPath("$.canManagePlayers").value(false))
                .andExpect(jsonPath("$.canManagePayments").value(false))
                .andExpect(jsonPath("$.canManageLive").value(false))
                .andExpect(jsonPath("$.canCancel").value(false))
                .andExpect(jsonPath("$.attendances[0].paymentStatus").doesNotExist());
        mockMvc.perform(delete("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))).andExpect(status().isForbidden());
        mockMvc.perform(put("/api/matches/{matchId}/live/start", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))).andExpect(status().isForbidden());
        mockMvc.perform(put("/api/matches/{matchId}/payments/{userId}/confirm", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))).andExpect(status().isForbidden());

        setAdminPermissions(primary, group.id(), membership.getId(), "MANAGE_MATCH_PLAYERS");
        mockMvc.perform(post("/api/matches/{matchId}/rental-goalkeepers", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Goleiro convidado\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canManage").value(false))
                .andExpect(jsonPath("$.canManagePlayers").value(true));
        setAdminPermissions(primary, group.id(), membership.getId(), "MANAGE_PAYMENTS");
        mockMvc.perform(post("/api/matches/{matchId}/rental-goalkeepers", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Sem acesso\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/matches/{matchId}/payment/reported", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(player)))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/matches/{matchId}/payments/{userId}/confirm", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canManagePayments").value(true))
                .andExpect(jsonPath("$.attendances[0].paymentStatus").value("PAID"));

        confirmAttendance(match.id(), player, "NOT_GOING").andExpect(status().isOk());
        setAdminPermissions(primary, group.id(), membership.getId(), "MANAGE_MATCH_PLAYERS");
        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendances[0].replacementRequiredAt").exists())
                .andExpect(jsonPath("$.attendances[0].paymentStatus").doesNotExist())
                .andExpect(jsonPath("$.attendances[0].creditAppliedAmount").doesNotExist());
        mockMvc.perform(put("/api/matches/{matchId}/replacements/{departedUserId}", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"replacementUserId\":\"" + admin.user().id() + "\"}"))
                .andExpect(status().isOk());

        setAdminPermissions(primary, group.id(), membership.getId(), "MANAGE_TEAMS");
        mockMvc.perform(get("/api/matches/{matchId}/teams", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canManageTeams").value(true))
                .andExpect(jsonPath("$.technicalDetailsVisible").value(false));
        setAdminPermissions(primary, group.id(), membership.getId(), "EDIT_PLAYER_PROFILES");
        mockMvc.perform(post("/api/matches/{matchId}/teams/generate", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))).andExpect(status().isForbidden());

        setAdminPermissions(primary, group.id(), membership.getId(), "MANAGE_LIVE_MATCH");
        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canManageLive").value(true))
                .andExpect(jsonPath("$.canManagePayments").value(false))
                .andExpect(jsonPath("$.attendances[0].paymentStatus").doesNotExist());
        mockMvc.perform(put("/api/matches/{matchId}/live/start", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))).andExpect(status().isOk());
        setAdminPermissions(primary, group.id(), membership.getId());
        mockMvc.perform(put("/api/matches/{matchId}/live/finish", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))).andExpect(status().isForbidden());
        mockMvc.perform(put("/api/matches/{matchId}/live/finish", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(primary))).andExpect(status().isOk());
    }

    @Test
    void shouldLetMembersShareMatchesWithoutGrantingPublicMembershipOrPrivateData() throws Exception {
        AuthResponse primary = register("share-primary@example.com", "Principal");
        AuthResponse member = register("share-member@example.com", "Membro");
        AuthResponse outsider = register("share-outsider@example.com", "Visitante");
        GroupResponse group = createGroup(primary, "Grupo privado compartilhado");
        join(member, createInvite(primary, group.id()).code());
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(primary))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(LocalDate.now(SAO_PAULO).plusDays(3), "NONE", 14)))
                .andExpect(status().isCreated()).andReturn();
        MatchResponse match = jsonMapper.readValue(created.getResponse().getContentAsString(), MatchResponse.class);
        mockMvc.perform(get("/api/matches/{id}/share", match.id()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/matches/{id}/share", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(outsider)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/matches/{id}/share", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shareUrl").value(org.hamcrest.Matchers.endsWith("/m/" + match.id())));
        var landing = mockMvc.perform(get("/m/{id}", match.id()))
                .andExpect(status().isOk()).andReturn();
        assertThat(landing.getResponse().getContentType()).startsWith("text/html");
        assertThat(landing.getResponse().getContentAsString())
                .contains("onze://match?matchId=" + match.id(), "Abrir no Onze")
                .doesNotContain(group.name(), "Arena Onze", "Levar colete verde");
        assertThat(groupMemberRepository.findByGroupIdAndUserId(group.id(), outsider.user().id())).isEmpty();
        mockMvc.perform(get("/api/matches/{id}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(outsider)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/m/{id}", UUID.randomUUID())).andExpect(status().isNotFound());
    }

    @Test
    void shouldRemindPendingPlayerAndRequireTheirReportBeforeConfirmingReceipt() throws Exception {
        AuthResponse primary = register("remind-primary@example.com", "Principal");
        AuthResponse admin = register("remind-admin@example.com", "Financeiro");
        AuthResponse player = register("remind-player@example.com", "Jogador");
        GroupResponse group = createGroup(primary, "Cobrança por jogador");
        String code = createInvite(primary, group.id()).code();
        join(admin, code);
        join(player, code);
        GroupMember membership = groupMemberRepository
                .findByGroupIdAndUserId(group.id(), admin.user().id()).orElseThrow();
        mockMvc.perform(put("/api/groups/{groupId}/members/{memberId}/promote", group.id(), membership.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(primary))).andExpect(status().isOk());
        setAdminPermissions(primary, group.id(), membership.getId(), "SCHEDULE_GAMES");
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(primary))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paidMatchBody(LocalDate.now(SAO_PAULO).plusDays(3), 14)
                                .replace("\"paymentRequired\": true", "\"paymentRequired\": true, \"paymentAmount\": 20, \"pixKey\": \"pix@example.com\"")))
                .andExpect(status().isCreated()).andReturn();
        MatchResponse match = jsonMapper.readValue(created.getResponse().getContentAsString(), MatchResponse.class);
        confirmAttendance(match.id(), player, "GOING").andExpect(status().isOk());
        mockMvc.perform(put("/api/matches/{id}/payments/{user}/reject", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(player))).andExpect(status().isForbidden());
        mockMvc.perform(put("/api/matches/{id}/payments/{user}/reject", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/matches/{id}/payments/{user}/reminder", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(player))).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/matches/{id}/payments/{user}/reminder", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))).andExpect(status().isForbidden());
        setAdminPermissions(primary, group.id(), membership.getId(), "MANAGE_PAYMENTS");
        mockMvc.perform(put("/api/matches/{id}/payments/{user}/confirm", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_REPORTED"));
        for (int attempt = 0; attempt < 2; attempt++) {
            mockMvc.perform(post("/api/matches/{id}/payments/{user}/reminder", match.id(), player.user().id())
                            .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.attendances[0].paymentStatus").value("PENDING"));
        }
        assertThat(notificationJobRepository.findAll().stream()
                .filter(job -> job.getNotificationType() == MatchNotificationType.PAYMENT_REMINDER)
                .toList()).singleElement().satisfies(job -> {
                    assertThat(job.getMatchId()).isEqualTo(match.id());
                    assertThat(job.getRecipientUserId()).isEqualTo(player.user().id());
                    assertThat(job.getStatus()).isEqualTo(MatchNotificationStatus.PENDING);
                });
        mockMvc.perform(put("/api/matches/{id}/payment/reported", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(player)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myPaymentStatus").value("REPORTED"));
        mockMvc.perform(post("/api/matches/{id}/payments/{user}/reminder", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_NOT_PENDING"));
        mockMvc.perform(put("/api/matches/{id}/payments/{user}/reject", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.attendances[0].paymentStatus").value("PENDING"))
                .andExpect(jsonPath("$.attendances[0].status").value("GOING"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT payment_reported_at FROM match_attendances WHERE match_id = ? AND user_id = ?",
                java.sql.Timestamp.class, match.id(), player.user().id())).isNull();
        mockMvc.perform(put("/api/matches/{id}/payment/reported", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(player)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myPaymentStatus").value("REPORTED"));
        assertThat(notificationJobRepository.findAll().stream()
                .filter(job -> job.getNotificationType() == MatchNotificationType.PAYMENT_REPORTED).toList())
                .hasSize(4); // Two authorized managers, notified once for each actual report.
        mockMvc.perform(put("/api/matches/{id}/payments/{user}/confirm", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.attendances[0].paymentStatus").value("PAID"));
        mockMvc.perform(put("/api/matches/{id}/payments/{user}/confirm", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin))).andExpect(status().isOk());
        mockMvc.perform(put("/api/matches/{id}/payments/{user}/reject", match.id(), player.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_NOT_REPORTED"));
        assertThat(notificationJobRepository.findAll().stream()
                .filter(job -> job.getNotificationType() == MatchNotificationType.PAYMENT_CONFIRMED).toList())
                .hasSize(1);
    }

    @Test
    void shouldFreezeClosedSeasonsKeepGeneralAndCountNewGamesOnlyInCurrentSeason() throws Exception {
        AuthResponse owner = register("season-owner@example.com", "Artilheiro");
        AuthResponse viewer = register("season-viewer@example.com", "Jogador");
        AuthResponse newcomer = register("season-new@example.com", "Novo membro");
        GroupResponse group = createGroup(owner, "Ranking por temporada");
        String invite = createInvite(owner, group.id()).code();
        join(viewer, invite);
        var initial = mockMvc.perform(get("/api/groups/{id}/statistics", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canManageSeasons").value(true)).andReturn();
        String firstId = jsonMapper.readTree(initial.getResponse().getContentAsString())
                .path("seasons").get(0).path("id").asText();
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(LocalDate.now(SAO_PAULO).plusDays(3), "NONE", 10)))
                .andExpect(status().isCreated()).andReturn();
        MatchResponse match = jsonMapper.readValue(created.getResponse().getContentAsString(), MatchResponse.class);
        mockMvc.perform(put("/api/matches/{id}/live/start", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andExpect(status().isOk());
        UUID scorer = addPlayer(match.id(), 1, owner.user().id());
        addPlayer(match.id(), 2, viewer.user().id());
        mockMvc.perform(post("/api/matches/{id}/live/goals", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scorerAssignmentId\":\"" + scorer
                                + "\",\"penalty\":false,\"sideNumber\":1,\"ownGoal\":false}"))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/matches/{id}/live/finish", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andExpect(status().isOk());
        var next = mockMvc.perform(post("/api/groups/{id}/statistics/seasons", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedCurrentSeasonId\":\"" + firstId + "\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.number").value(2)).andReturn();
        String secondId = jsonMapper.readTree(next.getResponse().getContentAsString()).path("id").asText();
        mockMvc.perform(get("/api/groups/{id}/statistics", group.id()).param("seasonId", secondId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.finishedMatches").value(0))
                .andExpect(jsonPath("$.currentPlayer.totals.gamesPlayed").value(0));
        // A correction to an old source changes the general ranking, never the closed snapshot.
        jdbcTemplate.update("DELETE FROM match_goal_events WHERE match_id = ?", match.id());
        jdbcTemplate.update("UPDATE live_match_scores SET score = 0 WHERE match_id = ?", match.id());
        mockMvc.perform(get("/api/groups/{id}/statistics/players/{user}", group.id(), owner.user().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.player.totals.goals").value(0))
                .andExpect(jsonPath("$.player.totals.gamesPlayed").value(1));
        mockMvc.perform(get("/api/groups/{id}/statistics", group.id()).param("seasonId", firstId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rankings.goals[0].value").value(1))
                .andExpect(jsonPath("$.rankings.goals[0].currentUser").value(false))
                .andExpect(jsonPath("$.currentPlayer.totals.losses").value(1));
        mockMvc.perform(get("/api/groups/{id}/statistics/players/{user}", group.id(), owner.user().id())
                        .param("seasonId", firstId).header(HttpHeaders.AUTHORIZATION, bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.player.totals.goals").value(1))
                .andExpect(jsonPath("$.matchHistory[0].goals").value(1));
        join(newcomer, invite);
        mockMvc.perform(get("/api/groups/{id}/statistics", group.id()).param("seasonId", firstId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(newcomer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.currentPlayer.totals.goals").value(0))
                .andExpect(jsonPath("$.players.length()").value(2));
        var later = mockMvc.perform(post("/api/groups/{id}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(LocalDate.now(SAO_PAULO).plusDays(4), "NONE", 10)))
                .andExpect(status().isCreated()).andReturn();
        MatchResponse newMatch = jsonMapper.readValue(later.getResponse().getContentAsString(), MatchResponse.class);
        mockMvc.perform(put("/api/matches/{id}/live/start", newMatch.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andExpect(status().isOk());
        addPlayer(newMatch.id(), 1, owner.user().id());
        mockMvc.perform(put("/api/matches/{id}/live/finish", newMatch.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andExpect(status().isOk());
        mockMvc.perform(get("/api/groups/{id}/statistics", group.id()).param("seasonId", secondId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.finishedMatches").value(1));
        mockMvc.perform(get("/api/groups/{id}/statistics", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.finishedMatches").value(2));
        mockMvc.perform(post("/api/groups/{id}/statistics/seasons", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedCurrentSeasonId\":\"" + firstId + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STATISTICS_SEASON_CHANGED"));
        var third = mockMvc.perform(post("/api/groups/{id}/statistics/seasons", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedCurrentSeasonId\":\"" + secondId + "\"}"))
                .andExpect(status().isCreated()).andReturn();
        String thirdId = jsonMapper.readTree(third.getResponse().getContentAsString()).path("id").asText();
        mockMvc.perform(get("/api/groups/{id}/statistics", group.id()).param("seasonId", thirdId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.finishedMatches").value(0));
        mockMvc.perform(get("/api/groups/{id}/statistics", group.id()).param("seasonId", secondId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.finishedMatches").value(1));
    }

    @Test
    void shouldRestrictSeasonCreationToGroupEditorsAndRejectForeignSeasons() throws Exception {
        AuthResponse owner = register("season-access-owner@example.com", "Principal");
        AuthResponse member = register("season-access-member@example.com", "Membro");
        GroupResponse group = createGroup(owner, "Temporadas protegidas");
        join(member, createInvite(owner, group.id()).code());
        UUID firstId = jdbcTemplate.queryForObject(
                "SELECT id FROM group_ranking_seasons WHERE group_id = ?", UUID.class, group.id());
        String body = "{\"expectedCurrentSeasonId\":\"" + firstId + "\"}";
        mockMvc.perform(get("/api/groups/{id}/statistics", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canManageSeasons").value(false));
        mockMvc.perform(post("/api/groups/{id}/statistics/seasons", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)).contentType(MediaType.APPLICATION_JSON)
                        .content(body)).andExpect(status().isForbidden());
        GroupMember membership = groupMemberRepository.findByGroupIdAndUserId(group.id(), member.user().id()).orElseThrow();
        mockMvc.perform(put("/api/groups/{id}/members/{member}/promote", group.id(), membership.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andExpect(status().isOk());
        setAdminPermissions(owner, group.id(), membership.getId(), "SCHEDULE_GAMES");
        mockMvc.perform(post("/api/groups/{id}/statistics/seasons", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)).contentType(MediaType.APPLICATION_JSON)
                        .content(body)).andExpect(status().isForbidden());
        setAdminPermissions(owner, group.id(), membership.getId(), "EDIT_GROUP");
        mockMvc.perform(post("/api/groups/{id}/statistics/seasons", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)).contentType(MediaType.APPLICATION_JSON)
                        .content(body)).andExpect(status().isCreated());
        GroupResponse other = createGroup(owner, "Outro grupo");
        UUID foreignId = jdbcTemplate.queryForObject(
                "SELECT id FROM group_ranking_seasons WHERE group_id = ?", UUID.class, other.id());
        mockMvc.perform(get("/api/groups/{id}/statistics", group.id()).param("seasonId", foreignId.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("STATISTICS_SEASON_NOT_FOUND"));
    }

    @Test
    void shouldExposeEnabledTestToolsOnlyToAuthorizedMembers() throws Exception {
        AuthResponse primary = register("test-tools-owner@example.com", "Principal");
        AuthResponse member = register("test-tools-member@example.com", "Membro");
        GroupResponse group = createGroup(primary, "Ferramentas habilitadas");
        join(member, createInvite(primary, group.id()).code());
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(primary))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(LocalDate.now(SAO_PAULO).plusDays(3), "NONE", 14)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.canManageTestData").value(true)).andReturn();
        MatchResponse match = jsonMapper.readValue(created.getResponse().getContentAsString(), MatchResponse.class);
        mockMvc.perform(get("/api/matches/{id}/teams", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(primary)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canManageTestData").value(true));
        mockMvc.perform(get("/api/dev/test-data/matches/{id}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(primary))).andExpect(status().isOk());
        mockMvc.perform(get("/api/matches/{id}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canManageTestData").value(false));
        mockMvc.perform(get("/api/matches/{id}/teams", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canManageTestData").value(false));
        mockMvc.perform(get("/api/dev/test-data/matches/{id}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(member))).andExpect(status().isForbidden());
    }

    private void setAdminPermissions(AuthResponse primary, UUID groupId, UUID memberId, String... permissions)
            throws Exception {
        String body = java.util.Arrays.stream(permissions)
                .map(permission -> "\"" + permission + "\"")
                .collect(java.util.stream.Collectors.joining(",", "{\"permissions\":[", "]}"));
        mockMvc.perform(put("/api/groups/{groupId}/members/{memberId}/permissions", groupId, memberId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(primary))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.ResultActions confirmAttendance(
            java.util.UUID matchId,
            AuthResponse user,
            String attendance) throws Exception {
        return mockMvc.perform(put("/api/matches/{matchId}/attendance", matchId)
                .header(HttpHeaders.AUTHORIZATION, bearer(user))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"status": "%s"}
                        """.formatted(attendance)));
    }

    private MatchResponse[] listGroupMatches(AuthResponse user, java.util.UUID groupId) throws Exception {
        var result = mockMvc.perform(get("/api/groups/{groupId}/matches", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readValue(result.getResponse().getContentAsString(), MatchResponse[].class);
    }

    private MatchResponse[] listUpcomingMatches(AuthResponse user) throws Exception {
        var result = mockMvc.perform(get("/api/matches/upcoming")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readValue(result.getResponse().getContentAsString(), MatchResponse[].class);
    }

    private String matchBody(LocalDate date, String recurrence, int maxPlayers) {
        return """
                {
                  "date": "%s",
                  "startTime": "20:30:00",
                  "timeZone": "America/Sao_Paulo",
                  "venue": "Arena Onze",
                  "maxPlayers": %d,
                  "notes": "Levar colete verde",
                  "recurrence": "%s"
                }
                """.formatted(date, maxPlayers, recurrence);
    }

    private String timedMatchBody(LocalDate date, boolean overtime, boolean penalties) {
        return """
                {
                  "date": "%s",
                  "startTime": "20:30:00",
                  "timeZone": "America/Sao_Paulo",
                  "venue": "Arena Onze",
                  "maxPlayers": 14,
                  "matchType": "INTERNAL",
                  "teamCount": 2,
                  "requiredGoalkeepers": 2,
                  "modality": "FUT7",
                  "minimumPlayers": 2,
                  "periodsEnabled": true,
                  "periodCount": 1,
                  "periodDurationMinutes": 1,
                  "overtimeEnabled": %s,
                  "overtimePeriodCount": %s,
                  "overtimePeriodDurationMinutes": %s,
                  "penaltyShootoutEnabled": %s,
                  "recurrence": "NONE"
                }
                """.formatted(date, overtime, overtime ? "1" : "null",
                        overtime ? "1" : "null", penalties);
    }

    private String paidMatchBody(LocalDate date, int maxPlayers) {
        return """
                {
                  "date": "%s",
                  "startTime": "20:30:00",
                  "timeZone": "America/Sao_Paulo",
                  "venue": "Arena Onze",
                  "maxPlayers": %d,
                  "paymentRequired": true,
                  "notes": "Pagamento via PIX",
                  "recurrence": "NONE"
                }
                """.formatted(date, maxPlayers);
    }

    private String paidMatchWithDeadlinesBody(LocalDate date, int maxPlayers) {
        return """
                {
                  "date": "%s",
                  "startTime": "20:30:00",
                  "timeZone": "America/Sao_Paulo",
                  "venue": "Arena Onze",
                  "maxPlayers": %d,
                  "signupDeadlineDate": "%s",
                  "signupDeadlineTime": "18:00:00",
                  "paymentDeadlineDate": "%s",
                  "paymentDeadlineTime": "18:00:00",
                  "paymentRequired": true,
                  "notes": "Pagamento via PIX",
                  "recurrence": "NONE"
                }
                """.formatted(date, maxPlayers, date.minusDays(2), date.minusDays(1));
    }

    private void join(AuthResponse user, String code) throws Exception {
        mockMvc.perform(post("/api/groups/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "%s"}
                                """.formatted(code)))
                .andExpect(status().isOk());
    }

    @Test
    void minimumPlayerDecisionsReturnForbiddenAndNotFoundWithoutChangingTheMatch() throws Exception {
        AuthResponse owner = register("minimum-owner@onze.test", "Owner");
        AuthResponse member = register("minimum-member@onze.test", "Member");
        AuthResponse outsider = register("minimum-outsider@onze.test", "Outsider");
        GroupResponse group = createGroup(owner, "Minimum decision");
        join(member, createInvite(owner, group.id()).code());
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(LocalDate.now(SAO_PAULO).plusDays(3), "NONE", 14)))
                .andExpect(status().isCreated()).andReturn();
        MatchResponse match = jsonMapper.readValue(created.getResponse().getContentAsString(), MatchResponse.class);
        String extension = """
                {"signupDeadlineDate":"%s","signupDeadlineTime":"18:00:00"}
                """.formatted(LocalDate.now(SAO_PAULO).plusDays(2));
        String base = "/api/matches/" + match.id() + "/minimum-player-decision";
        for (String suffix : List.of("", "/approve", "/extend")) {
            for (AuthResponse actor : List.of(member, outsider)) {
                if (suffix.isEmpty() && actor == member) continue;
                var action = suffix.isEmpty() ? get(base) : put(base + suffix);
                mockMvc.perform(action.header(HttpHeaders.AUTHORIZATION, bearer(actor))
                                .contentType(MediaType.APPLICATION_JSON).content(extension))
                        .andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value("GROUP_ACCESS_DENIED"));
            }
            String missing = "/api/matches/" + UUID.randomUUID() + "/minimum-player-decision";
            var action = suffix.isEmpty() ? get(missing) : put(missing + suffix);
            mockMvc.perform(action.header(HttpHeaders.AUTHORIZATION, bearer(owner))
                            .contentType(MediaType.APPLICATION_JSON).content(extension))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("MATCH_NOT_FOUND"));
        }
        mockMvc.perform(get("/api/matches/{matchId}", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SCHEDULED"))
                .andExpect(jsonPath("$.goingCount").value(0));
    }

    @Test
    void shouldKeepTheFirstGamePlayableWhenTestPlayersAreGeneratedForAnotherGameInTheSameGroup()
            throws Exception {
        AuthResponse owner = register("concurrent-test-owner@onze.test", "Principal");
        GroupResponse group = createGroup(owner, "Duas partidas simultâneas");
        MatchResponse first = createConcurrentMatch(owner, group.id(), "Primeiro jogo");
        populateTestPlayers(owner, first);
        var firstTeams = generateAndStartConcurrentMatch(owner, first);
        var scorer = firstTeams.path("teams").get(0).path("assignments").get(0);

        // Regenerate the group's test pool only AFTER the first lineup is in use.
        MatchResponse second = createConcurrentMatch(owner, group.id(), "Segundo jogo");
        populateTestPlayers(owner, second);
        var secondTeams = generateAndStartConcurrentMatch(owner, second);
        var firstIds = firstTeams.path("teams").valueStream().flatMap(team -> team.path("assignments").valueStream())
                .map(player -> player.path("participantId").asText()).toList();
        var secondIds = secondTeams.path("teams").valueStream().flatMap(team -> team.path("assignments").valueStream())
                .map(player -> player.path("participantId").asText()).toList();
        assertThat(secondIds).doesNotContainAnyElementsOf(firstIds);

        assertConcurrentGoalIsIsolated(owner, first, second, scorer.path("id").asText());
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from match_team_assignments where match_id = ?", Integer.class, first.id()))
                .isEqualTo(14);
        assertThat(secondTeams.path("teams").get(0).path("assignments").get(0).path("id").asText())
                .isNotEqualTo(scorer.path("id").asText());
    }

    @Test
    void shouldKeepDifferentMembersLineupsSeparateAcrossTwoGamesInProgress() throws Exception {
        AuthResponse owner = register("concurrent-owner@onze.test", "Principal");
        GroupResponse group = createGroup(owner, "Mesmos membros em dois jogos");
        List<AuthResponse> players = concurrentPlayers(owner, group, 8);
        MatchResponse first = createConcurrentMatch(owner, group.id(), "Membros - primeiro");
        for (AuthResponse player : players.subList(0, 4)) confirmAttendance(first.id(), player, "GOING").andExpect(status().isOk());
        var firstTeams = generateAndStartConcurrentMatch(owner, first);
        var scorer = firstTeams.path("teams").get(0).path("assignments").get(0);

        MatchResponse second = createConcurrentMatch(owner, group.id(), "Membros - segundo");
        for (AuthResponse player : players.subList(4, 8)) confirmAttendance(second.id(), player, "GOING").andExpect(status().isOk());
        generateAndStartConcurrentMatch(owner, second);

        assertConcurrentGoalIsIsolated(owner, first, second, scorer.path("id").asText());
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from match_team_assignments where match_id = ?", Integer.class, first.id()))
                .isEqualTo(4);
    }

    @Test
    void shouldExplainBusyPlayersBeforeGenerationAndRecheckCachedLineupsOnStart() throws Exception {
        AuthResponse owner = register("busy-owner@onze.test", "Principal ocupado");
        GroupResponse group = createGroup(owner, "Jogadores ocupados");
        List<AuthResponse> players = concurrentPlayers(owner, group, 4);
        MatchResponse first = createConcurrentMatch(owner, group.id(), "Primeiro");
        MatchResponse second = createConcurrentMatch(owner, group.id(), "Segundo");
        for (AuthResponse player : players) {
            confirmAttendance(first.id(), player, "GOING").andExpect(status().isOk());
            confirmAttendance(second.id(), player, "GOING").andExpect(status().isOk());
        }
        // Both lineups may be prepared while neither game has started.
        mockMvc.perform(post("/api/matches/{id}/teams/generate", second.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andExpect(status().isOk());
        var firstTeams = generateAndStartConcurrentMatch(owner, first);
        for (String operation : List.of("/teams/generate", "/live/start")) {
            var action = operation.endsWith("generate")
                    ? post("/api/matches/" + second.id() + operation)
                    : put("/api/matches/" + second.id() + operation);
            mockMvc.perform(action.header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("PLAYER_ALREADY_IN_LIVE_MATCH"))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Principal ocupado")));
        }
        String scorer = firstTeams.path("teams").get(0).path("assignments").get(0).path("id").asText();
        mockMvc.perform(post("/api/matches/{id}/live/goals", first.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scorerAssignmentId\":\"" + scorer + "\",\"penalty\":false}"))
                .andExpect(status().isCreated());
        jdbcTemplate.update("update match_periods set started_at = now() - interval '21 minutes' where match_id = ?", first.id());
        mockMvc.perform(put("/api/matches/{id}/live/period/finish", first.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andExpect(status().isOk());
        mockMvc.perform(put("/api/matches/{id}/live/start", second.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
    }

    @Test
    void simultaneousStartsCannotPutTheSamePlayersInTwoLiveGames() throws Exception {
        AuthResponse owner = register("race-owner@onze.test", "Principal concorrente");
        GroupResponse group = createGroup(owner, "Inícios concorrentes");
        List<AuthResponse> players = concurrentPlayers(owner, group, 4);
        List<UUID> games = new java.util.ArrayList<>();
        for (int index = 0; index < 2; index++) {
            MatchResponse match = createConcurrentMatch(owner, group.id(), "Jogo " + index);
            games.add(match.id());
            for (AuthResponse player : players) confirmAttendance(match.id(), player, "GOING").andExpect(status().isOk());
            mockMvc.perform(post("/api/matches/{id}/teams/generate", match.id())
                            .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andExpect(status().isOk());
        }
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        var gate = new java.util.concurrent.CountDownLatch(1);
        try {
            var tasks = games.stream().map(id -> executor.submit(() -> {
                gate.await();
                return mockMvc.perform(put("/api/matches/{id}/live/start", id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andReturn().getResponse().getStatus();
            })).toList();
            gate.countDown();
            assertThat(List.of(tasks.get(0).get(20, java.util.concurrent.TimeUnit.SECONDS),
                    tasks.get(1).get(20, java.util.concurrent.TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            executor.shutdownNow();
        }
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from football_matches where group_id = ? and status = 'IN_PROGRESS'",
                Integer.class, group.id())).isEqualTo(1);
    }

    private List<AuthResponse> concurrentPlayers(AuthResponse owner, GroupResponse group, int count) throws Exception {
        String invite = createInvite(owner, group.id()).code();
        List<AuthResponse> players = new java.util.ArrayList<>();
        players.add(owner);
        for (int index = 1; index < count; index++) {
            AuthResponse player = register("concurrent-member-" + index + "@onze.test", "Jogador " + index);
            join(player, invite);
            players.add(player);
        }
        for (int index = 0; index < players.size(); index++) {
            mockMvc.perform(put("/api/groups/{id}/members/me/sports-profile", group.id())
                            .header(HttpHeaders.AUTHORIZATION, bearer(players.get(index)))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"primaryPosition\":\"" + (index % 4 < 2 ? "GOALKEEPER" : "MIDFIELDER")
                                    + "\",\"dominantFoot\":\"RIGHT\",\"canPlayGoalkeeper\":false}"))
                    .andExpect(status().isOk());
        }
        return players;
    }

    private MatchResponse createConcurrentMatch(AuthResponse owner, UUID groupId, String venue) throws Exception {
        var result = mockMvc.perform(post("/api/groups/{groupId}/matches", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(timedMatchBody(LocalDate.now(SAO_PAULO).plusDays(3), false, false)
                                .replace("\"periodDurationMinutes\": 1", "\"periodDurationMinutes\": 20")
                                .replace("Arena Onze", venue)))
                .andExpect(status().isCreated()).andReturn();
        return jsonMapper.readValue(result.getResponse().getContentAsString(), MatchResponse.class);
    }

    private void populateTestPlayers(AuthResponse owner, MatchResponse match) throws Exception {
        String path = "/api/dev/test-data/matches/" + match.id();
        mockMvc.perform(post(path + "/generate")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"count\":14}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(path + "/attendance").header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.occupiedSpots").value(14));
    }

    private tools.jackson.databind.JsonNode generateAndStartConcurrentMatch(AuthResponse owner, MatchResponse match)
            throws Exception {
        var generated = mockMvc.perform(post("/api/matches/{id}/teams/generate", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.teams.length()").value(2)).andReturn();
        var teams = jsonMapper.readTree(generated.getResponse().getContentAsString());
        mockMvc.perform(put("/api/matches/{id}/live/start", match.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        return teams;
    }

    private void assertConcurrentGoalIsIsolated(
            AuthResponse owner, MatchResponse first, MatchResponse second, String scorerId) throws Exception {
        mockMvc.perform(get("/api/matches/{id}/live", first.id()).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        mockMvc.perform(get("/api/matches/{id}/live", second.id()).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        mockMvc.perform(post("/api/matches/{id}/live/goals", first.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scorerAssignmentId\":\"" + scorerId + "\",\"penalty\":false}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.event.matchId").value(first.id().toString()))
                .andExpect(jsonPath("$.event.scorerAssignmentId").value(scorerId))
                .andExpect(jsonPath("$.liveMatch.scores[0].score").value(1))
                .andExpect(jsonPath("$.liveMatch.goalEvents.length()").value(1));
        mockMvc.perform(get("/api/matches/{id}/live", first.id()).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.scores[0].score").value(1))
                .andExpect(jsonPath("$.goalEvents[0].scorerAssignmentId").value(scorerId));
        mockMvc.perform(get("/api/matches/{id}/live", second.id()).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.scores[0].score").value(0))
                .andExpect(jsonPath("$.scores[1].score").value(0))
                .andExpect(jsonPath("$.goalEvents.length()").value(0));
    }

    @Test
    void testPlayerScenariosCanReplacePersistedRatingsRepeatedly() throws Exception {
        AuthResponse owner = register("scenario-owner@onze.test", "Scenario owner");
        GroupResponse group = createGroup(owner, "Repeated test scenarios");
        var created = mockMvc.perform(post("/api/groups/{groupId}/matches", group.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(matchBody(LocalDate.now(SAO_PAULO).plusDays(3), "NONE", 14)))
                .andExpect(status().isCreated()).andReturn();
        MatchResponse match = jsonMapper.readValue(created.getResponse().getContentAsString(), MatchResponse.class);
        String base = "/api/dev/test-data/matches/" + match.id();
        mockMvc.perform(post(base + "/generate")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"count\":6}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.created").value(6));
        for (String scenario : List.of("BALANCED", "ATTACK_VS_DEFENSE", "UNEVEN", "SPECIALISTS",
                "SECONDARY_POSITIONS", "GOALKEEPER_PRIORITY", "BALANCED")) {
            mockMvc.perform(put(base + "/scenario")
                            .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"scenario\":\"" + scenario + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.updatedPlayers").value(6));
            assertThat(jdbcTemplate.queryForObject("""
                    select count(*) from group_member_skill_ratings r
                    join group_members m on m.id = r.group_member_id where m.group_id = ?
                    """, Integer.class, group.id())).isEqualTo(6 * 17);
        }
    }

    private InviteResponse createInvite(AuthResponse creator, java.util.UUID groupId) throws Exception {
        var result = mockMvc.perform(post("/api/groups/{groupId}/invite", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator)))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readValue(result.getResponse().getContentAsString(), InviteResponse.class);
    }

    private GroupResponse createGroup(AuthResponse creator, String name) throws Exception {
        var result = mockMvc.perform(post("/api/groups")
                        .header(HttpHeaders.AUTHORIZATION, bearer(creator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "%s"}
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return jsonMapper.readValue(result.getResponse().getContentAsString(), GroupResponse.class);
    }

    private AuthResponse register(String email, String displayName) throws Exception {
        var result = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "StrongPass123!",
                                  "displayName": "%s"
                                }
                                """.formatted(email, displayName)))
                .andExpect(status().isCreated())
                .andReturn();
        return jsonMapper.readValue(result.getResponse().getContentAsString(), AuthResponse.class);
    }

    private String bearer(AuthResponse response) {
        return "Bearer " + response.accessToken();
    }

    private void setGoalkeeperProfiles(UUID groupId, AuthResponse... players) {
        for (AuthResponse player : players) {
            jdbcTemplate.update("UPDATE group_members SET primary_position='GOALKEEPER', dominant_foot='RIGHT' WHERE group_id=? AND user_id=?",
                    groupId, player.user().id());
        }
    }
}
