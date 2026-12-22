package com.Brafurries.API.user;

import static com.Brafurries.API.user.GuildInput.*;
import static com.Brafurries.API.user.dto.GuildFormDtos.*;
import static com.Brafurries.API.user.dto.GuildManagementDtos.*;

import com.Brafurries.API.user.GuildActorService.GuildActor;
import com.Brafurries.API.user.GuildFormStore.FormRow;
import com.Brafurries.API.user.GuildFormStore.FormWrite;
import com.Brafurries.API.user.GuildFormStore.ResponseRow;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Configurable Discord forms. Coddy publishes, asks and records; managing forms and deciding
 * responses happens here. Answers are personal data: they are never logged nor audited.
 */
@Service
public class GuildFormService {
    private static final Logger LOGGER = LoggerFactory.getLogger(GuildFormService.class);
    private static final TypeReference<List<FormQuestion>> QUESTIONS = new TypeReference<>() {};
    private static final TypeReference<Map<String, List<String>>> ANSWERS = new TypeReference<>() {};
    private static final Set<String> STATUSES = Set.of("RECEIVED", "PENDING", "APPROVED", "REJECTED");
    private static final Duration STALE = Duration.ofMinutes(5);
    private static final int MAX_FORMS = 30;
    private static final int MAX_QUESTIONS = 5;
    private static final int PAGE = 30;
    private static final int BATCH = 20;

    private final GuildManagementAccessService access;
    private final GuildActorService actors;
    private final CoddyFormClient coddy;
    private final GuildFormStore store;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;
    private final Clock clock;

    @Autowired
    public GuildFormService(GuildManagementAccessService access, GuildActorService actors, CoddyFormClient coddy,
                            GuildFormStore store, ObjectMapper json, PlatformTransactionManager transactionManager) {
        this(access, actors, coddy, store, json, transactionManager, Clock.systemUTC());
    }

    GuildFormService(GuildManagementAccessService access, GuildActorService actors, CoddyFormClient coddy,
                     GuildFormStore store, ObjectMapper json, PlatformTransactionManager transactionManager, Clock clock) {
        this.access = access;
        this.actors = actors;
        this.coddy = coddy;
        this.store = store;
        this.json = json;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    // Forms

    public List<GuildForm> list(Authentication auth, String guildId) {
        access.authorize(auth, guildId);
        return store.list(Long.parseLong(guildId)).stream().map(this::view).toList();
    }

    /** Saving never publishes, but keeps an already published message up to date. */
    public GuildForm save(Authentication auth, String guildId, Long id, FormRequest request) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        GuildActor actor = actors.authorized(auth, guildId, authorized);
        FormRow current = id == null ? null : require(actor, id);
        FormWrite data = validated(authorized, actor.guild(), request, current == null ? null : current.data());
        String questions = write(questions(request.questions()));
        if (current == null && store.count(actor.guild()) >= MAX_FORMS) throw conflict("Limite de 30 formulários por servidor");
        if (current != null && current.messageId() != null && current.data().channelId() != data.channelId()) {
            throw conflict("Este formulário já foi publicado em #" + current.data().channelName()
                + "; para usar outro canal, crie outro formulário");
        }
        long saved = Objects.requireNonNull(transactions.execute(status -> {
            Instant now = clock.instant();
            int userId = actor.user().getId();
            long form = current == null ? store.create(actor.guild(), data, userId, now) : current.id();
            if (current != null && !store.update(actor.guild(), form, data, userId, now)) {
                throw conflict("O formulário está sendo publicado; tente de novo em instantes");
            }
            if (!questions.equals(require(actor, form).questionsJson())) store.addVersion(form, questions, userId, now);
            audit(actor, "FORM_SAVED", form, data.title());
            return form;
        }));
        if (current != null && current.messageId() != null) refresh(actor.guild(), saved);
        return view(require(actor, saved));
    }

    /** Opens the form. Also puts the message back when someone deleted it in Discord. */
    public GuildForm publish(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        FormRow form = require(actor, id);
        if (form.data().closesAt() != null && !form.data().closesAt().isAfter(clock.instant())) {
            throw conflict("A data de encerramento já passou; escolha outra antes de publicar");
        }
        if (!store.startPublishing(actor.guild(), id, clock.instant())) throw conflict("O formulário já está sendo publicado");
        long messageId;
        try {
            messageId = coddy.publish(actor.guild(), id, actor.discordUserId());
        } catch (GuildOperationException ex) {
            store.publishingFailed(id, form.status(), ex.rejected() ? form.lastErrorCode() : ex.code(), clock.instant());
            throw ex;
        }
        if (!store.published(id, messageId, clock.instant())) {
            throw conflict("A publicação demorou demais; atualize a página e confira o canal");
        }
        audit(actor, "FORM_PUBLISHED", id, form.data().title());
        return view(require(actor, id));
    }

    public GuildForm close(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        FormRow form = require(actor, id);
        if (!store.close(actor.guild(), id, clock.instant())) throw conflict("Este formulário não está aberto");
        audit(actor, "FORM_CLOSED", id, form.data().title());
        refresh(actor.guild(), id);
        return view(require(actor, id));
    }

    /** The message goes away first; otherwise nobody would be able to find it later. */
    public void delete(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        FormRow form = require(actor, id);
        if (form.messageId() != null) coddy.withdraw(actor.guild(), id);
        if (!store.archive(actor.guild(), id, clock.instant())) throw conflict("O formulário está sendo publicado; tente de novo em instantes");
        audit(actor, "FORM_DELETED", id, form.data().title());
    }

    // Responses

    public FormResponsePage responses(Authentication auth, String guildId, long id, String status, Long before) {
        access.authorize(auth, guildId);
        if (status != null && !STATUSES.contains(status)) throw invalid("Situação inválida");
        long guild = Long.parseLong(guildId);
        if (store.find(guild, id).isEmpty()) throw notFound("Formulário não encontrado");
        List<ResponseRow> rows = store.responses(guild, id, status, before, PAGE + 1);
        List<ResponseRow> page = rows.subList(0, Math.min(PAGE, rows.size()));
        return new FormResponsePage(page.stream().map(this::view).toList(),
            rows.size() > PAGE ? page.getLast().id() : null);
    }

    public FormResponse decide(Authentication auth, String guildId, long id, long responseId, DecisionRequest request) {
        GuildActor actor = actors.authorize(auth, guildId);
        FormRow form = require(actor, id);
        requireResponse(actor, id, responseId);
        if (request.approve() == null) throw invalid("Escolha aprovar ou recusar");
        boolean approve = request.approve();
        String reason = request.reason() == null || request.reason().isBlank() ? null
            : text(request.reason(), 1, 500, "O motivo pode ter até 500 caracteres");
        transactions.executeWithoutResult(status -> {
            if (!store.decide(id, responseId, approve, reason, approve && form.data().approvedRoleId() != null,
                form.data().notifyDecision(), actor.user().getId(), clock.instant())) {
                throw conflict("Esta resposta já foi analisada ou não precisa de análise");
            }
            actors.audit(actor, approve ? "FORM_RESPONSE_APPROVED" : "FORM_RESPONSE_REJECTED", "GUILD_FORM_RESPONSE",
                String.valueOf(responseId), Map.of("guildId", actor.guildId(), "name", form.data().title()));
        });
        applyEffects(requireResponse(actor, id, responseId));
        return view(requireResponse(actor, id, responseId));
    }

    public FormResponse retryRole(Authentication auth, String guildId, long id, long responseId) {
        GuildActor actor = actors.authorize(auth, guildId);
        requireResponse(actor, id, responseId);
        if (!store.retryRole(id, responseId, clock.instant())) throw conflict("O cargo desta resposta não está com falha");
        applyEffects(requireResponse(actor, id, responseId));
        return view(requireResponse(actor, id, responseId));
    }

    // Rounds

    public void advance() {
        store.expireStale(STALE, clock.instant());
        for (FormRow form : store.expired(BATCH)) {
            if (store.close(form.guildId(), form.id(), clock.instant())) refresh(form.guildId(), form.id());
        }
        for (ResponseRow response : store.pendingEffects(BATCH)) {
            try {
                if (!applyEffects(response)) break;
            } catch (RuntimeException ex) {
                LOGGER.error("Effects of form response {} failed", response.id(), ex);
            }
        }
    }

    /**
     * Everything that repeats safely comes first, so the DM is only claimed once Coddy proves to be up.
     *
     * @return false when Coddy is unavailable, leaving the effects pending for the next round
     */
    private boolean applyEffects(ResponseRow response) {
        try {
            coddy.refreshResponse(response.guildId(), response.id());
        } catch (GuildOperationException ex) {
            // The team's channel being unreachable does not hold back what the person receives.
            if (!ex.rejected()) return false;
        }
        if ("PENDING".equals(response.roleStatus())) {
            try {
                coddy.giveRole(response.guildId(), response.id());
                store.roleSettled(response.id(), "DONE", null, clock.instant());
            } catch (GuildOperationException ex) {
                if (!ex.rejected()) return false;
                store.roleSettled(response.id(), "FAILED", ex.code(), clock.instant());
            }
        }
        if ("PENDING".equals(response.noticeStatus()) && store.claimNotice(response.id(), clock.instant())) {
            try {
                coddy.notifyDecision(response.guildId(), response.id());
                store.noticeSettled(response.id(), "DONE", null, clock.instant());
            } catch (GuildOperationException ex) {
                store.noticeSettled(response.id(), ex.rejected() ? "FAILED" : "UNCONFIRMED", ex.code(), clock.instant());
            }
        }
        return true;
    }

    private void refresh(long guildId, long id) {
        try {
            coddy.refresh(guildId, id);
            store.reportProblem(id, null, clock.instant());
        } catch (GuildOperationException ex) {
            store.reportProblem(id, "message_not_found".equals(ex.code()) ? "form_message_missing" : "form_message_stale",
                clock.instant());
        }
    }

    // Validation

    /** What did not change stays valid, so an old role or channel never blocks fixing a typo. */
    private FormWrite validated(AuthorizedGuild authorized, long guild, FormRequest r, FormWrite current) {
        String title = text(r.title(), 1, 45, "Dê um título de 1 a 45 caracteres");
        String description = r.description() == null || r.description().isBlank() ? null
            : text(r.description(), 1, 1500, "A descrição pode ter até 1500 caracteres");
        String button = text(r.buttonLabel(), 1, 80, "O botão precisa de um texto de até 80 caracteres");
        Reference channel = current != null && same(r.channelId(), current.channelId())
            ? new Reference(current.channelId(), current.channelName()) : channel(authorized, r.channelId());
        Reference team = r.responsesChannelId() == null ? Reference.NONE
            : current != null && same(r.responsesChannelId(), current.responsesChannelId())
                ? new Reference(current.responsesChannelId(), current.responsesChannelName()) : channel(authorized, r.responsesChannelId());
        Reference required = Reference.NONE;
        if (r.requiredRoleId() != null) {
            if (r.requiredRoleId().equals(String.valueOf(guild))) throw invalid("Escolha um cargo do servidor");
            required = current != null && same(r.requiredRoleId(), current.requiredRoleId())
                ? new Reference(current.requiredRoleId(), current.requiredRoleName()) : Reference.of(role(authorized, r.requiredRoleId()));
        }
        Reference approved = Reference.NONE;
        if (r.review() && r.approvedRoleId() != null) {
            approved = current != null && same(r.approvedRoleId(), current.approvedRoleId())
                ? new Reference(current.approvedRoleId(), current.approvedRoleName())
                : Reference.of(role(authorized, EconomyService.requireSellableRole(authorized, guild, r.approvedRoleId())));
        }
        String limit = r.submitLimit() == null ? "NONE" : r.submitLimit();
        if (!Set.of("NONE", "ONCE", "COOLDOWN").contains(limit)) throw invalid("Escolha quantas vezes cada pessoa pode responder");
        Integer cooldown = !"COOLDOWN".equals(limit) ? null
            : range(r.cooldownHours(), 1, 8760, "O intervalo pode ser de 1 hora a 365 dias");
        return new FormWrite(title, description, button, channel.id(), channel.name(), team.id(), team.name(), r.review(),
            r.review() && r.notifyDecision(), approved.id(), approved.name(), required.id(), required.name(), limit, cooldown,
            closesAt(r.closesAt(), current == null ? null : current.closesAt()));
    }

    private record Reference(Long id, String name) {
        static final Reference NONE = new Reference(null, null);

        static Reference of(GuildRole role) {
            return new Reference(Long.valueOf(role.id()), role.name());
        }
    }

    private static Reference channel(AuthorizedGuild authorized, String id) {
        GuildChannel channel = textChannel(authorized, id);
        return new Reference(Long.valueOf(channel.id()), channel.name());
    }

    private static boolean same(String requested, Long stored) {
        return stored != null && String.valueOf(stored).equals(requested);
    }

    private Instant closesAt(String local, Instant current) {
        if (local == null || local.isBlank()) return null;
        Instant value = localTime(local);
        if (value.equals(current)) return value;
        Instant now = clock.instant();
        if (!value.isAfter(now)) throw invalid("Escolha uma data e um horário no futuro");
        if (value.isAfter(now.plus(Duration.ofDays(366)))) throw invalid("O formulário pode ficar aberto por até um ano");
        return value;
    }

    static List<FormQuestion> questions(List<FormQuestion> raw) {
        if (raw == null || raw.isEmpty() || raw.size() > MAX_QUESTIONS) throw invalid("Use de 1 a 5 perguntas");
        List<FormQuestion> questions = new ArrayList<>();
        for (FormQuestion question : raw) {
            if (question == null) throw invalid("Use de 1 a 5 perguntas");
            String label = text(question.label(), 1, 45, "Cada pergunta precisa de um texto de 1 a 45 caracteres");
            String hint = question.hint() == null || question.hint().isBlank() ? null
                : text(question.hint(), 1, 100, "A explicação da pergunta pode ter até 100 caracteres");
            List<String> options = null;
            Integer most = null;
            switch (question.type() == null ? "" : question.type()) {
                case "SHORT", "LONG" -> { }
                case "CHOICE" -> {
                    options = question.options() == null ? List.of() : question.options().stream()
                        .map(option -> text(option, 1, 100, "Cada opção precisa de 1 a 100 caracteres")).toList();
                    if (options.size() < 2 || options.size() > 25) throw invalid("Uma lista precisa de 2 a 25 opções");
                    if (new HashSet<>(options).size() != options.size()) throw invalid("Há opções repetidas em " + label);
                    most = range(question.maxChoices() == null ? 1 : question.maxChoices(), 1, options.size(),
                        "O máximo de escolhas não pode passar do número de opções");
                }
                default -> throw invalid("Escolha o tipo de cada pergunta");
            }
            questions.add(new FormQuestion("q" + (questions.size() + 1), question.type(), label, hint, question.required(),
                options, most));
        }
        return questions;
    }

    // Views

    private GuildForm view(FormRow row) {
        FormWrite data = row.data();
        return new GuildForm(row.id(), data.title(), data.description(), data.buttonLabel(), id(data.channelId()),
            data.channelName(), row.messageId(), id(data.responsesChannelId()), data.responsesChannelName(), data.review(),
            data.notifyDecision(), id(data.approvedRoleId()), data.approvedRoleName(), id(data.requiredRoleId()),
            data.requiredRoleName(), data.submitLimit(), data.cooldownHours(), data.closesAt(), row.status(),
            problem(row.lastErrorCode()), read(row.questionsJson(), QUESTIONS), row.responseCount(), row.pendingCount(),
            row.updatedByName());
    }

    private FormResponse view(ResponseRow row) {
        String problem = null;
        if ("FAILED".equals(row.roleStatus())) {
            problem = "O cargo não foi entregue: " + CoddyOperationClient.describe(row.effectErrorCode());
        } else if ("UNCONFIRMED".equals(row.noticeStatus())) {
            problem = "O Discord não confirmou o aviso à pessoa";
        } else if ("FAILED".equals(row.noticeStatus())) {
            problem = "A pessoa não foi avisada: " + CoddyOperationClient.describe(row.effectErrorCode());
        }
        return new FormResponse(row.id(), row.personName(), row.username(), read(row.questionsJson(), QUESTIONS),
            read(row.answersJson(), ANSWERS), row.status(), row.decisionReason(), row.decidedByName(), row.decidedAt(),
            row.roleStatus(), row.noticeStatus(), problem, row.createdAt());
    }

    private static String problem(String code) {
        if (code == null) return null;
        return switch (code) {
            case "form_message_missing" -> "A mensagem foi apagada no Discord; publique de novo";
            case "form_message_stale" -> "A mensagem no Discord não foi atualizada; publique de novo para corrigir";
            case "discord_uncertain" -> "O Discord não confirmou a publicação; confira o canal antes de publicar de novo";
            default -> CoddyOperationClient.describe(code);
        };
    }

    private static String id(Long value) {
        return value == null ? null : String.valueOf(value);
    }

    private FormRow require(GuildActor actor, long id) {
        return store.find(actor.guild(), id).orElseThrow(() -> notFound("Formulário não encontrado"));
    }

    private ResponseRow requireResponse(GuildActor actor, long formId, long id) {
        return store.findResponse(actor.guild(), formId, id).orElseThrow(() -> notFound("Resposta não encontrada"));
    }

    private void audit(GuildActor actor, String action, long id, String title) {
        actors.audit(actor, action, "GUILD_FORM", String.valueOf(id), Map.of("guildId", actor.guildId(), "name", title));
    }

    private <T> T read(String value, TypeReference<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException ex) {
            // Without the cause: its message may quote what the person answered.
            throw new IllegalStateException("Stored form content is not readable");
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Form questions", ex);
        }
    }
}
