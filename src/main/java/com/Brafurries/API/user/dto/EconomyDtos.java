package com.Brafurries.API.user.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** Coddy economy managed from the site (guild settings, community store, member balances). */
public final class EconomyDtos {

    private EconomyDtos() {
    }

    /** Percent chance (0–100) of each roulette multiplier; the rest is a loss. */
    public record BetOdds(@NotNull Double triple, @NotNull Double doubled, @NotNull Double single) {
    }

    /** Coins earned by chatting. coinsPerMessage = 0 turns it off. */
    public record MessageRewards(
        @NotNull Integer coinsPerMessage,
        @NotNull Integer dailyCap,
        @NotNull Integer cooldownSeconds
    ) {
    }

    /** /eco diario: coins = 0 turns it off; each consecutive day adds streakBonus, up to streakMaxDays. */
    public record DailyReward(
        @NotNull Integer coins,
        @NotNull Integer streakBonus,
        @NotNull Integer streakMaxDays
    ) {
    }

    public record EconomyConfig(
        boolean enabled,
        String currencyName,
        String currencySymbol,
        int birthdayCoins,
        double transferTaxPercent,
        BetOdds betOdds,
        MessageRewards messageRewards,
        DailyReward dailyReward
    ) {
    }

    public record EconomyConfigUpdateRequest(
        @NotNull Boolean enabled,
        @NotNull String currencyName,
        String currencySymbol,
        @NotNull Integer birthdayCoins,
        @NotNull Double transferTaxPercent,
        @NotNull @Valid BetOdds betOdds,
        @NotNull @Valid MessageRewards messageRewards,
        // Optional while clients roll out: null keeps the stored daily reward.
        @Valid DailyReward dailyReward
    ) {
        public EconomyConfigUpdateRequest(Boolean enabled, String currencyName, String currencySymbol,
                                          Integer birthdayCoins, Double transferTaxPercent, BetOdds betOdds,
                                          MessageRewards messageRewards) {
            this(enabled, currencyName, currencySymbol, birthdayCoins, transferTaxPercent, betOdds, messageRewards, null);
        }
    }

    /** ITEM: plain item. TEMPORARY_ROLE: service handled by Coddy. LEGACY_SERVICE: code-registered service. */
    public enum StoreItemKind { ITEM, TEMPORARY_ROLE, EQUIPPABLE_ROLE, LEGACY_SERVICE }

    public record StoreItem(
        int id,
        String name,
        String description,
        int price,
        String imageUrl,
        Integer stockTotal,
        Integer stockAvailable,
        boolean allowMultiple,
        boolean active,
        StoreItemKind kind,
        String roleId,
        Long durationSeconds,
        int ownersCount,
        Integer requiredMinLevel,
        String requiredRoleId,
        String requiredRoleName
    ) {
    }

    public record StoreItemsResponse(List<StoreItem> items) {
    }

    public record StoreItemRequest(
        @NotNull String name,
        String description,
        @NotNull Integer price,
        String imageUrl,
        Integer stockTotal,
        @NotNull Boolean allowMultiple,
        @NotNull Boolean active,
        @NotNull StoreItemKind kind,
        String roleId,
        Long durationSeconds,
        /** Optional: XP level in the server of the purchase, 1..1000. */
        Integer requiredMinLevel,
        /** Optional: a role of this server; the item is then sold only here, to members with it. */
        String requiredRoleId
    ) {
        /** Older clients send no requirements. */
        public StoreItemRequest(String name, String description, Integer price, String imageUrl, Integer stockTotal,
                                Boolean allowMultiple, Boolean active, StoreItemKind kind, String roleId,
                                Long durationSeconds) {
            this(name, description, price, imageUrl, stockTotal, allowMultiple, active, kind, roleId, durationSeconds,
                null, null);
        }
    }

    public record MemberBalance(
        int userId,
        String displayName,
        String username,
        int balance,
        int rank
    ) {
    }

    public record BalancesResponse(
        List<MemberBalance> items,
        int page,
        int pageSize,
        long total,
        long circulating
    ) {
    }

    public enum BalanceOperation { SET, ADD }

    public record BalanceAdjustmentRequest(
        @NotNull BalanceOperation operation,
        @NotNull Integer amount,
        @NotNull String reason
    ) {
    }

    public record BalanceAdjustmentResponse(int userId, int previousBalance, int balance) {
    }

    /** An equippable store role the signed-in member owns in some server. */
    public record OwnedRole(
        long id,
        String guildId,
        String guildName,
        String roleId,
        String name,
        boolean equipped,
        String syncStatus
    ) {
    }

    /** A temporary role in effect for the member (store, raffle, birthday, bump or staff). */
    public record ActiveTemporaryRole(
        String guildId,
        String guildName,
        String roleId,
        String origin,
        java.time.Instant expiresAt
    ) {
    }

    public record OwnedRolesResponse(List<OwnedRole> roles, List<ActiveTemporaryRole> temporary) {
    }

    public record EquipRoleRequest(@NotNull Boolean equipped) {
    }
}
