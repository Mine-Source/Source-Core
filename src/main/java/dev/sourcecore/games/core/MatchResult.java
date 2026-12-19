package dev.sourcecore.games.core;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Resultado de una partida, entregado al gestor de eventos para recompensas y estadísticas. */
public record MatchResult(String matchId, String gameId, String gameName, List<UUID> winners, List<UUID> participants,
                          Map<UUID, Integer> scores, boolean cancelled, String reason, int seconds, long millis) {}
