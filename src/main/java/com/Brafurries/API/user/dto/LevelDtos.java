package com.Brafurries.API.user.dto;

import java.util.List;

public final class LevelDtos {
    private LevelDtos() {}

    public record LevelRole(int minLevel, String roleId, String roleName) {}

    /** {@code pendingRemoval}: roles taken out of the list that Coddy is still removing from members. */
    public record LevelSetup(List<LevelRole> roles, int pendingRemoval, List<LevelReward> rewards) {}

    public record LevelRoleInput(Integer minLevel, String roleId) {}

    public record LevelRolesRequest(List<LevelRoleInput> roles) {}

    /** {@code trigger}: LEVEL pays at {@code level}; EVERY pays at each multiple of it. */
    public record LevelReward(long id, String trigger, int level, int coins, String roleName, Integer roleHours,
                              Integer storeItemId, String itemName, boolean itemAvailable, String createdByName) {}

    public record LevelRewardRequest(String trigger, Integer level, Integer coins, String roleId, Integer roleHours,
                                     Integer storeItemId) {}
}
