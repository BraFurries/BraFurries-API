package com.Brafurries.API.user;

import com.Brafurries.API.auth.common.AccountActor;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * Records "server settings changed" in the Community Activity for the Coddy
 * configuration screens that had no audit (Bump, channels, roles, Portaria,
 * automatic roles, thread automations). One entry per save: who, which area.
 *
 * Best effort by design: the setting is already validated and saved when this
 * runs; a guild with no Community link or an unknown actor is logged, not failed.
 */
@Component
public class GuildSettingsAuditor {
    public static final String ACTION = "GUILD_SETTINGS_UPDATED";
    public static final String TARGET_TYPE = "GUILD_SETTINGS";
    /** Area keys shown in Activity (labels live in CommunityActivityService). */
    public static final Set<String> AREAS = Set.of(
        "birthday-channel", "birthday-message", "ai-channels", "bump", "staff-roles", "vip-roles",
        "portaria", "auto-join", "thread-automations");

    private static final Logger log = LoggerFactory.getLogger(GuildSettingsAuditor.class);
    private final CommunityDiscordRepository discordLinks;
    private final CommunityAuditLogRepository auditLogs;
    private final UserRepository users;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public GuildSettingsAuditor(CommunityDiscordRepository discordLinks, CommunityAuditLogRepository auditLogs,
                                UserRepository users) {
        this.discordLinks = discordLinks;
        this.auditLogs = auditLogs;
        this.users = users;
    }

    public void record(Authentication auth, String guildId, String area, Map<String, ?> details) {
        if (!AREAS.contains(area)) throw new IllegalArgumentException("unknown settings area: " + area);
        try {
            var link = discordLinks.findByGuildId(Long.parseLong(guildId)).orElse(null);
            var actor = AccountActor.find(users, auth).orElse(null);
            if (link == null || actor == null) {
                log.info("Settings change not audited (guild={}, area={}, linked={}, actor={})",
                    guildId, area, link != null, actor != null);
                return;
            }
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("guildId", guildId);
            metadata.put("area", area);
            if (details != null) metadata.putAll(details);
            CommunityAuditLog audit = new CommunityAuditLog();
            audit.setCommunity(link.getCommunity());
            audit.setActorUser(actor);
            audit.setAction(ACTION);
            audit.setTargetType(TARGET_TYPE);
            audit.setTargetId(area);
            audit.setMetadata(objectMapper.writeValueAsString(metadata));
            auditLogs.save(audit);
        } catch (JsonProcessingException | RuntimeException exception) {
            log.warn("Settings change audit failed (guild={}, area={}): {}", guildId, area, exception.getClass().getSimpleName());
        }
    }
}
