package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.ThemeDtos.*;

import com.Brafurries.API.user.GuildActorService.GuildActor;
import com.Brafurries.API.user.ThemeControlPlaneStore.ApplicationStored;
import com.Brafurries.API.user.ThemeControlPlaneStore.OperationStored;
import com.Brafurries.API.user.ThemeScheduleStore.ThemeScheduleRow;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Programs when a theme is applied and when the previous look returns. The
 * effects are the ordinary theme operations; their unique key per schedule makes
 * every round of {@link #advance()} safe to repeat.
 */
@Service
public class ThemeScheduleService {
    /** A late application is still useful, unlike a late message, but not days later. */
    static final Duration MAX_DELAY = Duration.ofHours(24);
    private static final Duration MIN_WINDOW = Duration.ofMinutes(10);
    private static final Set<String> FINISHED = Set.of("SUCCEEDED", "PARTIAL", "FAILED");
    private static final Logger LOGGER = LoggerFactory.getLogger(ThemeScheduleService.class);

    private final GuildManagementAccessService access;
    private final GuildActorService actors;
    private final CoddyGuildManagementClient coddy;
    private final ThemeControlPlaneService themes;
    private final ThemeControlPlaneStore themeStore;
    private final ThemeScheduleStore store;
    private final TransactionTemplate transactions;
    private final Clock clock;

    @Autowired
    public ThemeScheduleService(GuildManagementAccessService access, GuildActorService actors,
                                CoddyGuildManagementClient coddy, ThemeControlPlaneService themes,
                                ThemeControlPlaneStore themeStore, ThemeScheduleStore store,
                                PlatformTransactionManager transactionManager) {
        this(access, actors, coddy, themes, themeStore, store, transactionManager, Clock.systemUTC());
    }

    ThemeScheduleService(GuildManagementAccessService access, GuildActorService actors,
                         CoddyGuildManagementClient coddy, ThemeControlPlaneService themes,
                         ThemeControlPlaneStore themeStore, ThemeScheduleStore store,
                         PlatformTransactionManager transactionManager, Clock clock) {
        this.access = access;
        this.actors = actors;
        this.coddy = coddy;
        this.themes = themes;
        this.themeStore = themeStore;
        this.store = store;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public List<ThemeScheduleResponse> list(Authentication auth, String guildId) {
        access.authorize(auth, guildId);
        long guild = Long.parseLong(guildId);
        return Stream.concat(store.open(guild).stream(), store.recentlyClosed(guild).stream())
            .map(ThemeScheduleService::view).toList();
    }

    public ThemeScheduleResponse create(Authentication auth, String guildId, ThemeScheduleRequest request) {
        GuildActor actor = actors.authorize(auth, guildId);
        long guild = actor.guild();
        long themeId = request.themeId();
        Instant now = clock.instant();
        Instant applyAt = instant(request.applyAt());
        Instant restoreAt = instant(request.restoreAt());
        if (applyAt == null && restoreAt == null) throw invalid("Escolha quando aplicar o tema ou quando voltar ao visual anterior");
        for (Instant moment : Stream.of(applyAt, restoreAt).filter(Objects::nonNull).toList()) {
            if (!moment.isAfter(now)) throw invalid("Escolha datas e horários no futuro");
            if (moment.isAfter(now.plus(Duration.ofDays(366)))) throw invalid("Programe para no máximo um ano à frente");
        }
        if (applyAt != null && restoreAt != null && restoreAt.isBefore(applyAt.plus(MIN_WINDOW))) {
            throw invalid("A volta precisa ser pelo menos 10 minutos depois da aplicação");
        }
        if (applyAt != null) themes.requireApplicable(guild, themeId);

        long id = Objects.requireNonNull(transactions.execute(status -> {
            store.lockGuild(guild);
            List<ThemeScheduleRow> open = store.open(guild);
            ApplicationStored active = themeStore.findActiveApplication(guild);
            Long applicationId = null;
            if (applyAt == null) {
                if (active == null || active.themeId() != themeId) throw conflict("Este tema não está aplicado agora");
                applicationId = active.id();
            } else if (active != null && open.stream().noneMatch(item -> Objects.equals(item.applicationId(), active.id())
                && item.restoreAt() != null && !item.restoreAt().isAfter(applyAt))) {
                throw conflict("Há um tema aplicado sem volta programada antes dessa data; programe a volta dele primeiro");
            }
            Instant start = applyAt == null ? now : applyAt;
            for (ThemeScheduleRow item : open) {
                Instant itemStart = item.applicationId() != null ? Instant.MIN : item.applyAt();
                boolean overlaps = (item.restoreAt() == null || start.isBefore(item.restoreAt()))
                    && (restoreAt == null || itemStart.isBefore(restoreAt));
                if (overlaps) {
                    throw conflict("O período coincide com a programação do tema " + item.themeName()
                        + (item.restoreAt() == null ? ", que não tem volta programada" : ""));
                }
            }
            return store.create(guild, themeId, applyAt, restoreAt, applicationId, actor.user().getId(), now);
        }));
        audit(actor, "THEME_SCHEDULED", id, themeId);
        return view(require(guild, id));
    }

    /** The person who resumes becomes responsible for the schedule. */
    public ThemeScheduleResponse resume(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        ThemeScheduleRow schedule = require(actor.guild(), id);
        Instant now = clock.instant();
        if (schedule.applicationId() == null && missed(schedule, now)) {
            throw conflict("O período desta programação já passou; crie outra");
        }
        if (!store.resume(actor.guild(), id, actor.user().getId(), now)) {
            throw conflict("Esta programação não está pausada");
        }
        audit(actor, "THEME_SCHEDULE_RESUMED", id, schedule.themeId());
        return view(require(actor.guild(), id));
    }

    /** Never touches the server: a theme already applied stays until someone restores it. */
    public void cancel(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        ThemeScheduleRow schedule = require(actor.guild(), id);
        if (!Set.of("SCHEDULED", "APPLIED", "PAUSED").contains(schedule.status())
            || !store.move(schedule, "CANCELLED", null, null, clock.instant())) {
            throw conflict("Esta programação já foi encerrada ou mudou agora; atualize a página");
        }
        audit(actor, "THEME_SCHEDULE_CANCELLED", id, schedule.themeId());
    }

    public void advance() {
        Instant now = clock.instant();
        for (ThemeScheduleRow schedule : store.actionable(now)) {
            try {
                if ("APPLIED".equals(schedule.status())) followApplied(schedule, now);
                else apply(schedule, now);
            } catch (RuntimeException ex) {
                LOGGER.error("Theme schedule {} could not advance", schedule.id(), ex);
            }
        }
    }

    private void apply(ThemeScheduleRow schedule, Instant now) {
        if (missed(schedule, now)) {
            store.move(schedule, "FAILED", null, "missed", now);
            return;
        }
        ApplicationStored active = themeStore.findActiveApplication(schedule.guildId());
        boolean leaving = active != null && ("RESTORING".equals(active.status())
            || store.open(schedule.guildId()).stream()
                .anyMatch(item -> Objects.equals(item.applicationId(), active.id())));
        if (leaving) return;
        perform(schedule, now, owner -> {
            long application = themes.applyAs(owner.guildId(), owner.discordUserId(), owner.user(),
                schedule.themeId(), key(schedule, "apply")).applicationId();
            store.move(schedule, "APPLIED", application, null, now);
        });
    }

    private void followApplied(ThemeScheduleRow schedule, Instant now) {
        ApplicationStored application = themeStore.findApplication(schedule.guildId(), schedule.applicationId());
        String state = application == null ? "FAILED" : application.status();
        if ("FAILED".equals(state)) {
            store.move(schedule, "FAILED", null, "theme_apply_failed", now);
        } else if ("RESTORED".equals(state)) {
            store.move(schedule, "COMPLETED", null, null, now);
        } else if (Set.of("APPLYING", "RESTORING").contains(state)) {
            return;
        } else if (schedule.restoreAt() == null) {
            store.move(schedule, "COMPLETED", null, "APPLY_PARTIAL".equals(state) ? "theme_apply_partial" : null, now);
        } else if (!schedule.restoreAt().isAfter(now)) {
            OperationStored previous = themeStore.findOperationByKey(schedule.guildId(), key(schedule, "restore"));
            if (previous != null && FINISHED.contains(previous.status())) {
                store.move(schedule, "FAILED", null, "theme_restore_partial", now);
                return;
            }
            perform(schedule, now, owner -> themes.restoreAs(owner.guildId(), owner.discordUserId(), owner.user(),
                schedule.applicationId(), false, key(schedule, "restore")));
        }
    }

    private interface Effect {
        void run(GuildActor owner);
    }

    /** Lost permission pauses, a refusal fails, and an unavailable Coddy waits for the next round. */
    private void perform(ThemeScheduleRow schedule, Instant now, Effect effect) {
        try {
            GuildActor owner = actors.owner(schedule.ownerUserId(), schedule.guildId());
            // Confirms Coddy is up and the person still manages the guild before anything is recorded.
            coddy.getResources(owner.guildId(), owner.discordUserId());
            effect.run(owner);
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode().is5xxServerError()) return;
            if (ex instanceof GuildOperationException known) {
                store.move(schedule, "PAUSED", null, known.code(), now);
            } else if (ex.getStatusCode().value() == HttpStatus.FORBIDDEN.value()) {
                store.move(schedule, "PAUSED", null, "guild_access_denied", now);
            } else {
                store.move(schedule, "FAILED", null,
                    "SCHEDULED".equals(schedule.status()) ? "theme_apply_refused" : "theme_restore_refused", now);
            }
        }
    }

    private static boolean missed(ThemeScheduleRow schedule, Instant now) {
        return schedule.applyAt().plus(MAX_DELAY).isBefore(now)
            || (schedule.restoreAt() != null && !schedule.restoreAt().isAfter(now));
    }

    private static String key(ThemeScheduleRow schedule, String effect) {
        return "schedule-" + schedule.id() + "-" + effect + "-" + schedule.ownerUserId();
    }

    private ThemeScheduleRow require(long guildId, long id) {
        return store.find(guildId, id).orElseThrow(() ->
            new ResponseStatusException(HttpStatus.NOT_FOUND, "Programação não encontrada"));
    }

    private void audit(GuildActor actor, String action, long id, long themeId) {
        actors.audit(actor, action, "THEME_SCHEDULE", String.valueOf(id),
            Map.of("guildId", actor.guildId(), "themeId", themeId));
    }

    private static ThemeScheduleResponse view(ThemeScheduleRow row) {
        return new ThemeScheduleResponse(row.id(), row.themeId(), row.themeName(), row.applyAt(), row.restoreAt(),
            row.status(), problem(row.lastErrorCode()), row.ownerName());
    }

    static String problem(String code) {
        if (code == null) return null;
        return switch (code) {
            case "missed" -> "O Coddy ficou indisponível durante o período e o tema não foi aplicado";
            case "owner_unavailable" -> "Quem programou não tem mais uma conta Discord vinculada";
            case "guild_unlinked" -> "O servidor não está mais vinculado a uma Community ativa";
            case "guild_access_denied" -> "Quem programou não pode mais gerenciar este servidor";
            case "theme_apply_failed" -> "O Coddy não conseguiu aplicar o tema";
            case "theme_apply_partial" -> "O tema foi aplicado só em parte";
            case "theme_apply_refused" -> "O tema não pôde ser aplicado; confira se ele ainda está completo e se não há outro ativo";
            case "theme_restore_partial" -> "O visual anterior voltou só em parte; confira e restaure pelo painel";
            case "theme_restore_refused" -> "A volta foi recusada; restaure pelo painel";
            default -> "Não foi possível concluir a programação";
        };
    }

    private static Instant instant(String local) {
        if (local == null || local.isBlank()) return null;
        try {
            return LocalDateTime.parse(local).atZone(GuildMessageService.ZONE).toInstant();
        } catch (DateTimeException ex) {
            throw invalid("Data ou horário inválido");
        }
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
