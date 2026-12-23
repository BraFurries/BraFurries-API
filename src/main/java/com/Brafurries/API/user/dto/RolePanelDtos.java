package com.Brafurries.API.user.dto;

import java.time.Instant;
import java.util.List;

/** Role panels: a message with buttons or a select menu where members pick their own roles. */
public final class RolePanelDtos {
    private RolePanelDtos() {}

    public enum RolePanelStyle { BUTTONS, SELECT }

    /** PUBLISHED: Discord shows the latest version; PENDING: Coddy has not applied it yet; FAILED: last try failed. */
    public enum RolePanelStatus { PUBLISHED, PENDING, FAILED }

    public record RolePanelOption(String roleId, String roleName, String label, String description, String emoji) {}

    public record RolePanel(
        long id,
        String channelId,
        String messageId,
        String title,
        String description,
        RolePanelStyle style,
        /** null = any number; 1 = only one (picking another swaps); N = up to N. */
        Integer maxChoices,
        String requiredRoleId,
        String requiredRoleName,
        Integer requiredMinLevel,
        List<RolePanelOption> options,
        RolePanelStatus status,
        String lastError,
        Instant updatedAt
    ) {}

    public record RolePanels(List<RolePanel> panels) {}

    public record RolePanelOptionRequest(String roleId, String label, String description, String emoji) {}

    public record RolePanelRequest(
        String channelId,
        String title,
        String description,
        RolePanelStyle style,
        Integer maxChoices,
        String requiredRoleId,
        Integer requiredMinLevel,
        List<RolePanelOptionRequest> options
    ) {}
}
