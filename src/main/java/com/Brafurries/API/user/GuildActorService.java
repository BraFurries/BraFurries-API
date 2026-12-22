package com.Brafurries.API.user;

import com.Brafurries.API.auth.common.AccountActor;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserDiscord;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.user.UserDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Resolves who acts on a guild, either signed in now or as the owner of scheduled work. */
@Service
public class GuildActorService {
    private final GuildManagementAccessService access;
    private final CommunityDiscordRepository links;
    private final CommunityAuditLogRepository audits;
    private final UserRepository users;
    private final UserDiscordRepository discordAccounts;
    private final ObjectMapper json;

    public GuildActorService(GuildManagementAccessService access, CommunityDiscordRepository links,
                             CommunityAuditLogRepository audits, UserRepository users,
                             UserDiscordRepository discordAccounts, ObjectMapper json) {
        this.access = access;
        this.links = links;
        this.audits = audits;
        this.users = users;
        this.discordAccounts = discordAccounts;
        this.json = json;
    }

    public record GuildActor(String guildId, Long discordUserId, CommunityDiscord link, User user) {
        public long guild() {
            return Long.parseLong(guildId);
        }
    }

    public GuildActor authorize(Authentication auth, String guildId) {
        return authorized(auth, guildId, access.authorize(auth, guildId));
    }

    /** For callers that already authorized this guild and also need its resources. */
    GuildActor authorized(Authentication auth, String guildId, GuildManagementAccessService.AuthorizedGuild authorized) {
        CommunityDiscord link = activeLink(Long.parseLong(guildId));
        User user = AccountActor.find(users, auth)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Usuário não autenticado"));
        return new GuildActor(guildId, authorized.discordUserId(), link, user);
    }

    /**
     * Identity only: Coddy still checks this person's live Discord permissions
     * when it executes the effect.
     */
    public GuildActor owner(Integer userId, long guildId) {
        CommunityDiscord link = activeLink(guildId);
        User user = userId == null ? null : users.findById(userId)
            .filter(found -> found.getMergedIntoUser() == null).orElse(null);
        Long discordUserId = user == null ? null
            : discordAccounts.findByUser(user).map(UserDiscord::getDiscordUserId).orElse(null);
        if (discordUserId == null) {
            throw new GuildOperationException(HttpStatus.FORBIDDEN, "owner_unavailable",
                "Quem programou não tem mais uma conta Discord vinculada");
        }
        return new GuildActor(String.valueOf(guildId), discordUserId, link, user);
    }

    private CommunityDiscord activeLink(long guildId) {
        return links.findByGuildId(guildId)
            .filter(item -> Boolean.TRUE.equals(item.getActive()))
            .orElseThrow(() -> new GuildOperationException(
                HttpStatus.NOT_FOUND, "guild_unlinked", "Servidor não vinculado a uma Community ativa"));
    }

    public CommunityAuditLog audit(GuildActor actor, String action, String targetType, String targetId,
                                   Map<String, ?> metadata) {
        CommunityAuditLog audit = new CommunityAuditLog();
        audit.setCommunity(actor.link().getCommunity());
        audit.setActorUser(actor.user());
        audit.setTargetType(targetType);
        audit.setTargetId(targetId);
        return settle(audit, action, metadata);
    }

    public CommunityAuditLog settle(CommunityAuditLog audit, String action, Map<String, ?> metadata) {
        audit.setAction(action);
        try {
            audit.setMetadata(json.writeValueAsString(metadata));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Audit metadata", ex);
        }
        return audits.save(audit);
    }
}
