package com.onze.api.match;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import com.onze.api.user.User;
import com.onze.api.user.UserRepository;

final class MatchPlayerAvailability {
    private MatchPlayerAvailability() {
    }

    static void requireAvailable(UUID matchId, Collection<UUID> userIds,
            UserRepository users, MatchTeamAssignmentRepository assignments) {
        if (userIds.isEmpty()) return;
        // Serialize competing starts on the shared players, in stable order, across all instances.
        List<User> players = users.lockPlayersForMatchStart(userIds);
        List<UUID> busy = assignments.findBusyMemberIds(userIds, matchId);
        if (busy.isEmpty()) return;
        String names = players.stream().filter(player -> busy.contains(player.getId()))
                .map(User::getDisplayName).collect(Collectors.joining(", "));
        throw new PlayerAlreadyPlayingException(names.isBlank() ? "Jogador indisponível" : names, busy.size());
    }

    static final class PlayerAlreadyPlayingException extends RuntimeException {
        PlayerAlreadyPlayingException(String names, int count) {
            super((count == 1 ? "O jogador " : "Os jogadores ") + names
                    + (count == 1 ? " já está" : " já estão")
                    + " em outro jogo em andamento. Remova da escalação deste jogo para continuar.");
        }
    }
}
