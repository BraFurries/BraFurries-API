package com.Brafurries.API.user;

import static com.Brafurries.API.user.GuildInput.*;
import static com.Brafurries.API.user.dto.RolePanelDtos.*;

import com.Brafurries.API.user.GuildActorService.GuildActor;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildRole;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Role panels configured from the site. The API is the control plane: it validates, stores the
 * desired state and bumps desired_revision; Coddy publishes or edits the Discord message and
 * handles clicks. Unpicking a role removes it, so a panel role must belong to the panel alone.
 */
@Service
public class RolePanelService {
    static final int MAX_PANELS = 25;
    static final int MAX_OPTIONS = 25;
    private static final Pattern CUSTOM_EMOJI = Pattern.compile("<a?:[A-Za-z0-9_]{2,32}:[1-9]\\d{16,19}>");
    private static final Pattern PLAIN_EMOJI = Pattern.compile("[^\\sA-Za-z0-9<>@#:]{1,16}");

    private final GuildManagementAccessService access;
    private final GuildActorService actors;
    private final JdbcTemplate jdbc;
    private final DiscordRoleUsage roleUsage;
    private final TransactionTemplate transactions;

    public RolePanelService(GuildManagementAccessService access, GuildActorService actors, JdbcTemplate jdbc,
                            PlatformTransactionManager transactionManager) {
        this.access = access;
        this.actors = actors;
        this.jdbc = jdbc;
        this.roleUsage = new DiscordRoleUsage(jdbc);
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public RolePanels list(Authentication auth, String guildId) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        return new RolePanels(read(Long.parseLong(guildId), null, authorized));
    }

    public RolePanel create(Authentication auth, String guildId, RolePanelRequest request) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        GuildActor actor = actors.authorized(auth, guildId, authorized);
        long guild = Long.parseLong(guildId);
        return transactions.execute(status -> {
            lockGuild(guild);
            Integer active = jdbc.queryForObject(
                "SELECT COUNT(*) FROM discord_role_panels WHERE guild_id = ? AND deleted_at IS NULL", Integer.class, guild);
            if (active != null && active >= MAX_PANELS) throw conflict("Limite de 25 painéis de cargos por servidor");
            Valid panel = validate(request, authorized, guild, null);
            jdbc.update("""
                INSERT INTO discord_role_panels (community_id, guild_id, channel_id, title, description, style,
                  max_choices, required_role_id, required_role_name, required_min_level,
                  created_by_user_id, updated_by_user_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, actor.link().getCommunity().getId(), guild, panel.channelId(), panel.title(), panel.description(),
                panel.style().name(), panel.maxChoices(), panel.requiredRoleId(), panel.requiredRoleName(),
                panel.requiredMinLevel(), actor.user().getId(), actor.user().getId());
            long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            writeOptions(id, panel.options());
            audit(actor, "ROLE_PANEL_CREATED", id, panel);
            return read(guild, id, authorized).get(0);
        });
    }

    public RolePanel update(Authentication auth, String guildId, long panelId, RolePanelRequest request) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        GuildActor actor = actors.authorized(auth, guildId, authorized);
        long guild = Long.parseLong(guildId);
        return transactions.execute(status -> {
            lockGuild(guild);
            Long current = lockPanel(guild, panelId);
            Valid panel = validate(request, authorized, guild, current);
            // The message lives in its channel: a published panel keeps it (remove and create to move).
            Integer moved = jdbc.queryForObject(
                "SELECT COUNT(*) FROM discord_role_panels WHERE id = ? AND message_id IS NOT NULL AND channel_id <> ?",
                Integer.class, panelId, panel.channelId());
            if (moved != null && moved > 0) {
                throw conflict("Este painel já está publicado. Para mudar o canal, remova-o e crie outro");
            }
            jdbc.update("""
                UPDATE discord_role_panels SET
                  channel_id = ?, title = ?, description = ?, style = ?, max_choices = ?,
                  required_role_id = ?, required_role_name = ?, required_min_level = ?,
                  desired_revision = desired_revision + 1, updated_by_user_id = ?, updated_at = UTC_TIMESTAMP(6)
                WHERE id = ?
                """, panel.channelId(), panel.title(), panel.description(), panel.style().name(),
                panel.maxChoices(), panel.requiredRoleId(), panel.requiredRoleName(), panel.requiredMinLevel(),
                actor.user().getId(), panelId);
            jdbc.update("DELETE FROM discord_role_panel_options WHERE panel_id = ?", panelId);
            writeOptions(panelId, panel.options());
            audit(actor, "ROLE_PANEL_UPDATED", panelId, panel);
            return read(guild, panelId, authorized).get(0);
        });
    }

    /** Asks Coddy to post the panel again (e.g. someone deleted the message in Discord). */
    public RolePanel republish(Authentication auth, String guildId, long panelId) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        GuildActor actor = actors.authorized(auth, guildId, authorized);
        long guild = Long.parseLong(guildId);
        return transactions.execute(status -> {
            lockPanel(guild, panelId);
            jdbc.update("""
                UPDATE discord_role_panels SET desired_revision = desired_revision + 1, last_sync_error = NULL,
                  updated_by_user_id = ?, updated_at = UTC_TIMESTAMP(6)
                WHERE id = ?
                """, actor.user().getId(), panelId);
            actors.audit(actor, "ROLE_PANEL_REPUBLISHED", "DISCORD_ROLE_PANEL", String.valueOf(panelId),
                Map.of("guildId", guildId));
            return read(guild, panelId, authorized).get(0);
        });
    }

    /** Members keep the roles they picked; Coddy only deletes the message. */
    public void remove(Authentication auth, String guildId, long panelId) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        GuildActor actor = actors.authorized(auth, guildId, authorized);
        long guild = Long.parseLong(guildId);
        transactions.executeWithoutResult(status -> {
            lockPanel(guild, panelId);
            jdbc.update("""
                UPDATE discord_role_panels SET deleted_at = UTC_TIMESTAMP(6), desired_revision = desired_revision + 1,
                  updated_by_user_id = ?, updated_at = UTC_TIMESTAMP(6)
                WHERE id = ?
                """, actor.user().getId(), panelId);
            actors.audit(actor, "ROLE_PANEL_REMOVED", "DISCORD_ROLE_PANEL", String.valueOf(panelId),
                Map.of("guildId", guildId));
        });
    }

    record Valid(long channelId, String title, String description, RolePanelStyle style, Integer maxChoices,
                 Long requiredRoleId, String requiredRoleName, Integer requiredMinLevel,
                 List<RolePanelOption> options) {}

    Valid validate(RolePanelRequest r, AuthorizedGuild authorized, long guild, Long panelId) {
        if (r == null) throw invalid("Envie o painel");
        long channel = Long.parseLong(textChannel(authorized, r.channelId()).id());
        String title = text(r.title(), 1, 100, "O título deve ter de 1 a 100 caracteres");
        String description = optional(r.description(), 1000, "A descrição deve ter até 1000 caracteres");
        RolePanelStyle style = r.style() == null ? RolePanelStyle.BUTTONS : r.style();
        List<RolePanelOptionRequest> wanted = r.options() == null ? List.of() : r.options();
        if (wanted.isEmpty() || wanted.size() > MAX_OPTIONS) throw invalid("Use de 1 a 25 cargos no painel");
        Integer max = r.maxChoices();
        if (max != null) range(max, 1, wanted.size(), "Escolha um limite entre 1 e " + wanted.size() + " cargos");

        Long requiredRole = null;
        String requiredRoleName = null;
        if (r.requiredRoleId() != null && !r.requiredRoleId().isBlank()) {
            String id = r.requiredRoleId().trim();
            if (id.equals(String.valueOf(guild))) throw invalid("Escolha um cargo do servidor para o requisito");
            GuildRole role = role(authorized, id);
            requiredRole = Long.parseLong(id);
            requiredRoleName = role.name() == null ? null : role.name().substring(0, Math.min(100, role.name().length()));
        }
        Integer level = r.requiredMinLevel() == null ? null
            : range(r.requiredMinLevel(), 1, 1000, "O nível mínimo deve ficar entre 1 e 1000");

        Set<String> seen = new HashSet<>();
        List<RolePanelOption> options = new ArrayList<>();
        for (RolePanelOptionRequest option : wanted) {
            if (option == null) throw invalid("Opção vazia no painel");
            String roleId = EconomyService.requireSellableRole(authorized, guild, option.roleId());
            if (!seen.add(roleId)) throw invalid("O mesmo cargo aparece duas vezes no painel");
            if (requiredRole != null && roleId.equals(String.valueOf(requiredRole))) {
                throw invalid("O cargo exigido não pode ser uma das opções do painel");
            }
            GuildRole role = role(authorized, roleId);
            String conflict = roleUsage.usedBy(guild, Long.parseLong(roleId), DiscordRoleUsage.Exclude.panel(panelId));
            if (conflict != null) {
                throw invalid("O cargo " + role.name() + " já é usado por " + conflict
                    + ". Use um cargo só do painel, porque quem desmarca perde o cargo");
            }
            String label = option.label() == null || option.label().isBlank()
                ? truncate(role.name(), 80) : text(option.label(), 1, 80, "O nome de cada opção deve ter até 80 caracteres");
            String optionDescription = optional(option.description(), 100, "A descrição de cada opção deve ter até 100 caracteres");
            options.add(new RolePanelOption(roleId, role.name(), label, optionDescription, emoji(option.emoji())));
        }
        return new Valid(channel, title, description, style, max, requiredRole, requiredRoleName, level, options);
    }

    /** A Unicode emoji or a server emoji written as Discord shows it (<:name:id>). */
    static String emoji(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.trim();
        if (CUSTOM_EMOJI.matcher(value).matches() || PLAIN_EMOJI.matcher(value).matches()) return value;
        throw invalid("Use um emoji (como 🎨) ou um emoji do servidor no formato <:nome:id>");
    }

    private void writeOptions(long panelId, List<RolePanelOption> options) {
        for (int position = 0; position < options.size(); position++) {
            RolePanelOption option = options.get(position);
            jdbc.update("""
                INSERT INTO discord_role_panel_options (panel_id, role_id, label, description, emoji, position)
                VALUES (?, ?, ?, ?, ?, ?)
                """, panelId, Long.parseLong(option.roleId()), option.label(), option.description(), option.emoji(),
                position);
        }
    }

    /** Serializes panel changes per guild, so "one panel per role" holds under concurrent edits. */
    private void lockGuild(long guild) {
        jdbc.queryForList("SELECT guild_id FROM community_discord WHERE guild_id = ? FOR UPDATE", guild);
    }

    private Long lockPanel(long guild, long panelId) {
        List<Long> rows = jdbc.query(
            "SELECT id FROM discord_role_panels WHERE id = ? AND guild_id = ? AND deleted_at IS NULL FOR UPDATE",
            (rs, i) -> rs.getLong("id"), panelId, guild);
        if (rows.isEmpty()) throw notFound("Painel não encontrado");
        return rows.get(0);
    }

    List<RolePanel> read(long guild, Long panelId, AuthorizedGuild authorized) {
        Map<String, String> roleNames = new LinkedHashMap<>();
        authorized.resources().roles().forEach(role -> roleNames.put(role.id(), role.name()));
        Map<Long, List<RolePanelOption>> options = new LinkedHashMap<>();
        jdbc.query("""
            SELECT o.panel_id, o.role_id, o.label, o.description, o.emoji
            FROM discord_role_panel_options o JOIN discord_role_panels p ON p.id = o.panel_id
            WHERE p.guild_id = ? AND p.deleted_at IS NULL AND (? IS NULL OR p.id = ?)
            ORDER BY o.panel_id, o.position
            """, (org.springframework.jdbc.core.RowCallbackHandler) (ResultSet rs) -> {
                String roleId = String.valueOf(rs.getLong("role_id"));
                options.computeIfAbsent(rs.getLong("panel_id"), key -> new ArrayList<>()).add(new RolePanelOption(
                    roleId, roleNames.get(roleId), rs.getString("label"), rs.getString("description"), rs.getString("emoji")));
            }, guild, panelId, panelId);
        return jdbc.query("""
            SELECT * FROM discord_role_panels
            WHERE guild_id = ? AND deleted_at IS NULL AND (? IS NULL OR id = ?)
            ORDER BY id
            """, (rs, i) -> panel(rs, options.getOrDefault(rs.getLong("id"), List.of())), guild, panelId, panelId);
    }

    private static RolePanel panel(ResultSet rs, List<RolePanelOption> options) throws SQLException {
        long desired = rs.getLong("desired_revision");
        long applied = rs.getLong("applied_revision");
        String error = rs.getString("last_sync_error");
        RolePanelStatus status = applied >= desired ? RolePanelStatus.PUBLISHED
            : error != null ? RolePanelStatus.FAILED : RolePanelStatus.PENDING;
        Long message = rs.getObject("message_id", Long.class);
        Long requiredRole = rs.getObject("required_role_id", Long.class);
        Timestamp updated = rs.getTimestamp("updated_at");
        return new RolePanel(rs.getLong("id"), String.valueOf(rs.getLong("channel_id")),
            message == null ? null : String.valueOf(message), rs.getString("title"), rs.getString("description"),
            RolePanelStyle.valueOf(rs.getString("style")), rs.getObject("max_choices", Integer.class),
            requiredRole == null ? null : String.valueOf(requiredRole), rs.getString("required_role_name"),
            rs.getObject("required_min_level", Integer.class), options, status, error,
            updated == null ? null : updated.toLocalDateTime().toInstant(java.time.ZoneOffset.UTC));
    }

    private void audit(GuildActor actor, String action, long panelId, Valid panel) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("guildId", actor.guildId());
        metadata.put("channelId", String.valueOf(panel.channelId()));
        metadata.put("style", panel.style().name());
        metadata.put("roles", panel.options().stream().map(RolePanelOption::roleId).toList());
        actors.audit(actor, action, "DISCORD_ROLE_PANEL", String.valueOf(panelId), metadata);
    }

    private static String optional(String raw, int max, String message) {
        if (raw == null || raw.isBlank()) return null;
        return text(raw, 1, max, message);
    }

    private static String truncate(String value, int max) {
        String text = value == null || value.isBlank() ? "Cargo" : value.trim();
        return text.length() <= max ? text : text.substring(0, max);
    }
}
