package com.Brafurries.API.user;

import static com.Brafurries.API.user.GuildInput.*;
import static com.Brafurries.API.user.dto.LevelDtos.*;

import com.Brafurries.API.user.GuildActorService.GuildActor;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.Brafurries.API.user.LevelStore.RewardWrite;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Roles that follow the level and prizes for reaching levels, configured per guild. A level role is
 * taken away when the level changes, so it cannot be shared with another feature.
 */
@Service
public class LevelService {
    private static final int MAX_ROLES = 50;
    private static final int MAX_REWARDS = 50;
    private static final int MAX_COINS = 1_000_000;
    private static final String LEVEL_RANGE = "Escolha um nível de 1 a 1000";

    private final GuildManagementAccessService access;
    private final GuildActorService actors;
    private final EconomyService economy;
    private final LevelStore store;
    private final TransactionTemplate transactions;

    public LevelService(GuildManagementAccessService access, GuildActorService actors, EconomyService economy,
                        LevelStore store, PlatformTransactionManager transactionManager) {
        this.access = access;
        this.actors = actors;
        this.economy = economy;
        this.store = store;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public LevelSetup get(Authentication auth, String guildId) {
        access.authorize(auth, guildId);
        return setup(Long.parseLong(guildId));
    }

    private LevelSetup setup(long guild) {
        return new LevelSetup(store.roles(guild), store.countRetired(guild), store.rewards(guild));
    }

    public LevelSetup updateRoles(Authentication auth, String guildId, LevelRolesRequest request) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        GuildActor actor = actors.authorized(auth, guildId, authorized);
        long guild = actor.guild();
        List<LevelRoleInput> wanted = request.roles() == null ? List.of() : request.roles();
        if (wanted.size() > MAX_ROLES) throw invalid("Use no máximo 50 cargos de nível");
        return transactions.execute(status -> {
            store.lock(guild);
            Map<String, LevelRole> current = new HashMap<>();
            store.roles(guild).forEach(role -> current.put(role.roleId(), role));
            Set<Integer> levels = new HashSet<>();
            Set<String> ids = new HashSet<>();
            List<LevelRole> roles = new ArrayList<>();
            for (LevelRoleInput input : wanted) {
                int level = range(input.minLevel(), 1, 1000, LEVEL_RANGE);
                if (!levels.add(level)) throw invalid("Há dois cargos no nível " + level);
                if (!ids.add(input.roleId())) throw invalid("O mesmo cargo aparece em dois níveis");
                // A role already in the list may have become unavailable: it can stay until someone replaces it.
                LevelRole known = current.get(input.roleId());
                roles.add(new LevelRole(level, input.roleId(),
                    known != null ? known.roleName() : exclusiveRole(authorized, guild, input.roleId())));
            }
            if (Set.copyOf(roles).equals(Set.copyOf(current.values()))) return setup(guild);
            store.replaceRoles(guild, roles);
            audit(actor, "LEVEL_ROLES_UPDATED", "DISCORD_GUILD", guildId, Map.of("roles", roles.size()));
            return setup(guild);
        });
    }

    private String exclusiveRole(AuthorizedGuild authorized, long guild, String roleId) {
        long id = Long.parseLong(EconomyService.requireSellableRole(authorized, guild, roleId));
        String name = role(authorized, roleId).name();
        String conflict = economy.roleManagedElsewhere(guild, id, null);
        if (conflict == null && store.isRewardRole(guild, id)) conflict = "uma recompensa de nível";
        if (conflict != null) {
            throw invalid("O cargo " + name + " já é usado por " + conflict
                + ". Use um cargo só para níveis, porque ele é trocado quando a pessoa muda de nível");
        }
        return name;
    }

    public LevelReward createReward(Authentication auth, String guildId, LevelRewardRequest request) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        GuildActor actor = actors.authorized(auth, guildId, authorized);
        long guild = actor.guild();
        RewardWrite reward = validated(authorized, actor, request);
        return transactions.execute(status -> {
            store.lock(guild);
            if (store.rewards(guild).size() >= MAX_REWARDS) throw conflict("Limite de 50 recompensas por servidor");
            long id = store.createReward(guild, reward, actor.user().getId());
            audit(actor, "LEVEL_REWARD_CREATED", "LEVEL_REWARD", String.valueOf(id), describe(reward.trigger(), reward.level()));
            return store.reward(guild, id).orElseThrow();
        });
    }

    private RewardWrite validated(AuthorizedGuild authorized, GuildActor actor, LevelRewardRequest r) {
        long guild = actor.guild();
        if (!"LEVEL".equals(r.trigger()) && !"EVERY".equals(r.trigger())) throw invalid("Escolha quando a recompensa é dada");
        int level = range(r.level(), 1, 1000, LEVEL_RANGE);
        int coins = range(r.coins() == null ? 0 : r.coins(), 0, MAX_COINS, "Use de 0 a 1.000.000 moedas");
        if (coins > 0 && !economy.readConfig(guild).enabled()) {
            throw conflict("Ative a economia do servidor para dar moedas");
        }
        Long roleId = null;
        String roleName = null;
        Integer seconds = null;
        if (r.roleId() != null) {
            roleId = Long.valueOf(EconomyService.requireSellableRole(authorized, guild, r.roleId()));
            roleName = role(authorized, r.roleId()).name();
            if (store.isLevelRole(guild, roleId)) throw invalid("O cargo " + roleName + " já é um cargo de nível");
            seconds = 3600 * range(r.roleHours(), 1, 8760, "O cargo pode durar de 1 hora a 365 dias");
        }
        String itemName = r.storeItemId() == null ? null
            : store.grantableItem(actor.link().getCommunity().getId(), guild, r.storeItemId())
                .orElseThrow(() -> invalid("Este item da loja não pode ser dado como recompensa"));
        if (coins == 0 && roleId == null && itemName == null) throw invalid("Escolha pelo menos um prêmio");
        return new RewardWrite(r.trigger(), level, coins, roleId, roleName, seconds, r.storeItemId(), itemName);
    }

    public void removeReward(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        transactions.executeWithoutResult(status -> {
            LevelReward reward = store.reward(actor.guild(), id).orElseThrow(() -> notFound("Recompensa não encontrada"));
            if (!store.archiveReward(actor.guild(), id)) throw notFound("Recompensa não encontrada");
            audit(actor, "LEVEL_REWARD_REMOVED", "LEVEL_REWARD", String.valueOf(id), describe(reward.trigger(), reward.level()));
        });
    }

    private static Map<String, ?> describe(String trigger, int level) {
        return Map.of("trigger", trigger, "level", level);
    }

    private void audit(GuildActor actor, String action, String targetType, String targetId, Map<String, ?> extra) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("guildId", actor.guildId());
        metadata.putAll(extra);
        actors.audit(actor, action, targetType, targetId, metadata);
    }
}
