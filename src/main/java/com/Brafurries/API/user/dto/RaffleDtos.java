package com.Brafurries.API.user.dto;

import java.time.Instant;
import java.util.List;

public final class RaffleDtos {
    private RaffleDtos() {}

    /** endsAt is a local America/Sao_Paulo date-time. Null or zero means "none" in optional values. */
    public record RaffleRequest(String title, String description, String channelId, String prize, Integer prizeCoins,
                                String prizeRoleId, Integer prizeRoleHours, Integer winnerCount, Integer entryPrice,
                                String requiredRoleId, Integer minLevel, Integer minMemberDays, String endsAt) {}
    public record RedrawRequest(Long winnerId, String reason) {}

    public record RaffleWinner(long id, String name, String username, boolean replaced, String replaceReason,
                               String replacedByName) {}
    /** status: PUBLISHING, OPEN, DRAWN or CANCELLED. problem explains something people should check. */
    public record Raffle(long id, String title, String description, String channelId, String channelName,
                         String messageId, String prize, int prizeCoins, String prizeRoleName, Integer prizeRoleHours,
                         int winnerCount, int entryPrice, String requiredRoleName, Integer minLevel,
                         Integer minMemberDays, Instant endsAt, String status, String problem, int entryCount,
                         String createdByName, List<RaffleWinner> winners) {}
}
