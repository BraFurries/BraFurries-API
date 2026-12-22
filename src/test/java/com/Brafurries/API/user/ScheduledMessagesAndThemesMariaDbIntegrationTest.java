package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildMessageDtos.*;
import static com.Brafurries.API.user.dto.GuildWebhookDtos.*;
import static com.Brafurries.API.user.dto.ThemeDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserDiscord;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.user.UserDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Scheduler against the Database-owned schema (baseline + V20261222_006) at an
 * exact reviewed SHA. Coddy is always a double: no Discord effect can happen.
 */
@EnabledIfEnvironmentVariable(named = "BRF_SCHEDULER_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class ScheduledMessagesAndThemesMariaDbIntegrationTest {
    private static final String GUILD = "880000000000000001";
    private static final long GUILD_ID = Long.parseLong(GUILD);
    private static final long ANA_DISCORD = 900000000000000001L;
    private static final long BIA_DISCORD = 900000000000000002L;
    private static final WebhookMessageRequest MESSAGE = new WebhookMessageRequest("Olá", null, null, false, List.of(
        new Embed("Evento", null, null, 1, "2020-01-01T00:00:00Z", null, null, null, null, null, null, null, List.of())));

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_scheduler_disposable")
        .withUsername("brf_scheduler_synthetic")
        .withPassword("brf_scheduler_synthetic_password")
        .withInitScript("scheduler_schema.sql");

    /** A clock the test moves by hand. */
    private static final class Hands extends Clock {
        private Instant now = Instant.parse("2026-12-22T12:00:00Z"); // 09:00, Tuesday, in Sao Paulo
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void set(String utc) { now = Instant.parse(utc); }
    }

    private final Hands clock = new Hands();
    private final Authentication ana = new UsernamePasswordAuthenticationToken("ana@example.test", "n/a", List.of());
    private final Authentication bia = new UsernamePasswordAuthenticationToken("bia@example.test", "n/a", List.of());
    private final CommunityDiscord link = new CommunityDiscord();
    private final CoddyWebhookClient webhooksClient = mock(CoddyWebhookClient.class);
    private final CoddyGuildManagementClient guildClient = mock(CoddyGuildManagementClient.class);
    private final UserDiscordRepository discordAccounts = mock(UserDiscordRepository.class);
    private JdbcTemplate jdbc;
    private GuildMessageStore store;
    private GuildMessageService messages;
    private ThemeScheduleService themes;
    private int anaId;
    private int biaId;

    @BeforeEach
    void setUp() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword(), true);
        jdbc = new JdbcTemplate(dataSource);
        for (String table : List.of("guild_message_deliveries", "guild_message_schedules", "guild_message_templates",
            "discord_theme_schedules", "discord_theme_active_guilds", "discord_theme_operations",
            "discord_theme_applications", "discord_theme_resource_changes", "discord_themes",
            "user_community_status", "user_discord", "community_discord", "communities", "users")) {
            jdbc.update("DELETE FROM " + table + " WHERE 1=1");
        }
        jdbc.update("INSERT INTO communities (name) VALUES ('Synthetic scheduler')");
        int community = jdbc.queryForObject("SELECT MAX(id) FROM communities", Integer.class);
        jdbc.update("INSERT INTO community_discord (community_id, guild_id, name, active) VALUES (?, ?, 'g', 1)",
            community, GUILD_ID);
        Community entity = new Community();
        entity.setId(community);
        link.setCommunity(entity);
        link.setGuildId(GUILD_ID);
        link.setActive(true);

        GuildManagementAccessService access = mock(GuildManagementAccessService.class);
        when(access.authorize(ana, GUILD)).thenReturn(new AuthorizedGuild(ANA_DISCORD, null));
        when(access.authorize(bia, GUILD)).thenReturn(new AuthorizedGuild(BIA_DISCORD, null));
        CommunityDiscordRepository links = mock(CommunityDiscordRepository.class);
        when(links.findByGuildId(GUILD_ID)).thenReturn(Optional.of(link));
        UserRepository users = mock(UserRepository.class);
        anaId = person(users, community, "ana", "Ana na comunidade", ANA_DISCORD);
        biaId = person(users, community, "bia", null, BIA_DISCORD);
        CommunityAuditLogRepository audits = mock(CommunityAuditLogRepository.class);
        when(audits.save(any())).thenAnswer(call -> call.getArgument(0));

        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        GuildActorService actors = new GuildActorService(access, links, audits, users, discordAccounts, json);
        store = new GuildMessageStore(jdbc);
        GuildWebhookService webhooks = new GuildWebhookService(access, actors, webhooksClient, store);
        messages = new GuildMessageService(access, actors, webhooks, webhooksClient, store, json, clock);
        when(webhooksClient.list(eq(GUILD), any())).thenReturn(new WebhooksState(GUILD, true,
            List.of(new WebhookChannel("777", "anuncios", false)),
            List.of(new Webhook("900", "Avisos", "777", "anuncios", null))));
        when(webhooksClient.send(eq(GUILD), any(), eq("900"), any()))
            .thenReturn(new WebhookDelivery("900", "777", "888"));

        ThemeControlPlaneStore themeStore = new ThemeControlPlaneStore(jdbc);
        ThemeControlPlaneService control = new ThemeControlPlaneService(access, themeStore, guildClient,
            mock(ThemeAssetStorageService.class), links, audits, users, json, transactions);
        themes = new ThemeScheduleService(access, actors, guildClient, control, themeStore,
            new ThemeScheduleStore(jdbc), transactions, clock);
    }

    private int person(UserRepository users, int community, String name, String communityName, long discordId) {
        jdbc.update("INSERT INTO users (username, display_name) VALUES (?, ?)", name, name);
        int id = jdbc.queryForObject("SELECT MAX(id) FROM users", Integer.class);
        jdbc.update("INSERT INTO user_discord (user_id, discord_user_id, username, display_name) VALUES (?, ?, ?, ?)",
            id, discordId, name + "_discord", name + " Discord");
        jdbc.update("INSERT INTO user_community_status (user_id, community_id, display_name, member_since) VALUES (?, ?, ?, UTC_TIMESTAMP())",
            id, community, communityName);
        User user = new User();
        user.setId(id);
        UserDiscord discord = new UserDiscord();
        discord.setDiscordUserId(discordId);
        when(users.findByEmail(name + "@example.test")).thenReturn(Optional.of(user));
        when(users.findById(id)).thenReturn(Optional.of(user));
        when(discordAccounts.findByUser(user)).thenReturn(Optional.of(discord));
        return id;
    }

    private static MessageScheduleRequest daily(String time) {
        return new MessageScheduleRequest("Bom dia", "900", MESSAGE, "DAILY", null, time, null, null);
    }

    private static MessageScheduleRequest once(String date, String time) {
        return new MessageScheduleRequest("Aviso", "900", MESSAGE, "ONCE", date, time, null, null);
    }

    private static HttpStatus status(Runnable call) {
        return HttpStatus.valueOf(assertThrows(ResponseStatusException.class, call::run).getStatusCode().value());
    }

    private MessageSchedule only() {
        return messages.overview(ana, GUILD).schedules().getFirst();
    }

    private List<String> deliveryStatuses() {
        return messages.overview(ana, GUILD).deliveries().stream().map(MessageDelivery::status).toList();
    }

    @Test void templatesAreSharedUniqueAndRoundTripTheWholeMessage() {
        messages.saveTemplate(ana, GUILD, null, new MessageTemplateRequest(" Evento ", MESSAGE));
        assertEquals(HttpStatus.CONFLICT,
            status(() -> messages.saveTemplate(bia, GUILD, null, new MessageTemplateRequest("Evento", MESSAGE))));
        MessageTemplate saved = messages.overview(bia, GUILD).templates().getFirst();
        assertEquals("Evento", saved.name());
        assertEquals("Evento", saved.message().embeds().getFirst().title());
        messages.saveTemplate(bia, GUILD, saved.id(), new MessageTemplateRequest("Outro", MESSAGE));
        messages.deleteTemplate(ana, GUILD, saved.id());
        assertTrue(messages.overview(ana, GUILD).templates().isEmpty());
        assertEquals(HttpStatus.NOT_FOUND, status(() -> messages.deleteTemplate(ana, GUILD, saved.id())));
    }

    @Test void dailyMessageIsSentOncePerOccurrenceInTheNameOfItsOwner() {
        MessageSchedule schedule = messages.saveSchedule(ana, GUILD, null, daily("10:00"));
        assertEquals(Instant.parse("2026-12-22T13:00:00Z"), schedule.nextRunAt());
        assertEquals("Ana na comunidade", schedule.ownerName());
        messages.dispatchDue();
        verify(webhooksClient, never()).send(any(), any(), any(), any());

        clock.set("2026-12-22T13:00:05Z");
        messages.dispatchDue();
        messages.dispatchDue();
        verify(webhooksClient, times(1)).send(eq(GUILD), eq(ANA_DISCORD), eq("900"),
            argThat(sent -> "2026-12-22T13:00:05Z".equals(sent.embeds().getFirst().timestamp())));
        assertEquals(Instant.parse("2026-12-23T13:00:00Z"), only().nextRunAt());
        MessageDelivery delivery = messages.overview(ana, GUILD).deliveries().getFirst();
        assertEquals("SENT", delivery.status());
        assertEquals("888", delivery.messageId());
        assertTrue(delivery.scheduled());
    }

    @Test void twoWorkersCannotClaimTheSameOccurrence() {
        messages.saveSchedule(ana, GUILD, null, daily("10:00"));
        clock.set("2026-12-22T13:00:05Z");
        var row = store.dueSchedules(clock.instant(), 10).getFirst();
        assertTrue(store.claimOccurrence(row, row.recurrence().next(clock.instant()), "SENDING", null, clock.instant()).isPresent());
        assertTrue(store.claimOccurrence(row, row.recurrence().next(clock.instant()), "SENDING", null, clock.instant()).isEmpty());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM guild_message_deliveries", Integer.class));
    }

    @Test void waitsForCoddyUpToOneHourAndThenSkips() {
        messages.saveSchedule(ana, GUILD, null, daily("10:00"));
        when(webhooksClient.list(eq(GUILD), any())).thenThrow(
            new GuildOperationException(HttpStatus.SERVICE_UNAVAILABLE, "discord_uncertain", "x"));
        clock.set("2026-12-22T13:59:00Z");
        messages.dispatchDue();
        assertTrue(deliveryStatuses().isEmpty());
        clock.set("2026-12-22T14:00:01Z");
        messages.dispatchDue();
        assertEquals(List.of("MISSED"), deliveryStatuses());
        assertEquals("ACTIVE", only().status());
        assertNotNull(only().problem());
        verify(webhooksClient, never()).send(any(), any(), any(), any());
    }

    @Test void doubtfulDeliveryIsNeverRepeated() {
        messages.saveSchedule(ana, GUILD, null, once("2026-12-22", "10:00"));
        when(webhooksClient.send(any(), any(), any(), any())).thenThrow(
            new GuildOperationException(HttpStatus.SERVICE_UNAVAILABLE, "discord_uncertain", "x"));
        clock.set("2026-12-22T13:00:05Z");
        messages.dispatchDue();
        clock.set("2026-12-22T13:05:00Z");
        messages.dispatchDue();
        verify(webhooksClient, times(1)).send(any(), any(), any(), any());
        assertEquals(List.of("UNCONFIRMED"), deliveryStatuses());
        assertEquals("COMPLETED", only().status());
        assertNotNull(only().problem());
    }

    @Test void processStoppedWhileSendingLeavesAnUnconfirmedDelivery() {
        messages.saveSchedule(ana, GUILD, null, daily("10:00"));
        clock.set("2026-12-22T13:00:05Z");
        var row = store.dueSchedules(clock.instant(), 10).getFirst();
        store.claimOccurrence(row, row.recurrence().next(clock.instant()), "SENDING", null, clock.instant());
        clock.set("2026-12-22T13:06:00Z");
        messages.dispatchDue();
        assertEquals(List.of("UNCONFIRMED"), deliveryStatuses());
        verify(webhooksClient, never()).send(any(), any(), any(), any());
    }

    @Test void lostPermissionPausesUntilAnotherPersonResumes() {
        long id = messages.saveSchedule(ana, GUILD, null, daily("10:00")).id();
        when(webhooksClient.list(GUILD, ANA_DISCORD)).thenThrow(
            new GuildOperationException(HttpStatus.FORBIDDEN, "guild_access_denied", "x"));
        clock.set("2026-12-22T13:00:05Z");
        messages.dispatchDue();
        assertEquals("PAUSED", only().status());
        assertNull(only().nextRunAt());

        MessageSchedule resumed = messages.resumeSchedule(bia, GUILD, id);
        assertEquals("bia Discord", resumed.ownerName());
        assertEquals("ACTIVE", resumed.status());
        assertNull(resumed.problem());
        clock.set("2026-12-23T13:00:05Z");
        messages.dispatchDue();
        verify(webhooksClient).send(eq(GUILD), eq(BIA_DISCORD), eq("900"), any());
    }

    @Test void refusedSendPausesAndRateLimitDoesNot() {
        messages.saveSchedule(ana, GUILD, null, daily("10:00"));
        when(webhooksClient.send(any(), any(), any(), any()))
            .thenThrow(new GuildOperationException(HttpStatus.CONFLICT, "discord_rate_limited", "x"))
            .thenThrow(new GuildOperationException(HttpStatus.NOT_FOUND, "webhook_not_found", "x"));
        clock.set("2026-12-22T13:00:05Z");
        messages.dispatchDue();
        assertEquals("ACTIVE", only().status());
        clock.set("2026-12-23T13:00:05Z");
        messages.dispatchDue();
        assertEquals("PAUSED", only().status());
        assertEquals(List.of("REJECTED", "REJECTED"), deliveryStatuses());
    }

    @Test void pauseSendNowEditAndDeleteKeepTheHistory() {
        long id = messages.saveSchedule(ana, GUILD, null, daily("10:00")).id();
        messages.pauseSchedule(ana, GUILD, id);
        clock.set("2026-12-22T13:00:05Z");
        messages.dispatchDue();
        assertTrue(deliveryStatuses().isEmpty());
        messages.sendNow(bia, GUILD, id);
        messages.sendNow(bia, GUILD, id);
        assertEquals(List.of("SENT", "SENT"), deliveryStatuses());
        MessageSchedule weekly = messages.saveSchedule(ana, GUILD, id, new MessageScheduleRequest(
            "Semanal", "900", MESSAGE, "WEEKLY", null, "18:30", List.of(1, 5), null));
        assertEquals(List.of(1, 5), weekly.weekdays());
        assertEquals("18:30", weekly.localTime());
        assertEquals("ACTIVE", weekly.status());
        messages.deleteSchedule(ana, GUILD, id);
        assertTrue(messages.overview(ana, GUILD).schedules().isEmpty());
        assertEquals(2, deliveryStatuses().size());
    }

    @Test void rejectsPastDatesUnknownWebhooksAndMentionsWithoutPermission() {
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> messages.saveSchedule(ana, GUILD, null, once("2026-12-22", "08:59"))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> messages.saveSchedule(ana, GUILD, null, once("ontem", "10:00"))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> messages.saveSchedule(ana, GUILD, null,
            new MessageScheduleRequest("x", "900", MESSAGE, "WEEKLY", null, "10:00", List.of(), null))));
        assertEquals(HttpStatus.NOT_FOUND, status(() -> messages.saveSchedule(ana, GUILD, null,
            new MessageScheduleRequest("x", "901", MESSAGE, "DAILY", null, "10:00", null, null))));
        assertEquals(HttpStatus.FORBIDDEN, status(() -> messages.saveSchedule(ana, GUILD, null,
            new MessageScheduleRequest("x", "900", new WebhookMessageRequest("@everyone", null, null, true, List.of()),
                "DAILY", null, "10:00", null, null))));
    }

    // Themes

    private long theme(String name) {
        jdbc.update("INSERT INTO discord_themes (guild_id, name, created_by_discord_user_id) VALUES (?, ?, 1)", GUILD_ID, name);
        long id = jdbc.queryForObject("SELECT MAX(id) FROM discord_themes", Long.class);
        jdbc.update("""
            INSERT INTO discord_theme_resource_changes (theme_id, resource_type, resource_discord_id, target_name)
            VALUES (?, 'CHANNEL', 5, 'natal')
            """, id);
        return id;
    }

    /** What Coddy records when it finishes the running operation. */
    private void coddyFinishes(String application, String operation) {
        jdbc.update("UPDATE discord_theme_operations SET status=? WHERE status='PENDING'", operation);
        jdbc.update("UPDATE discord_theme_applications SET status=? ORDER BY id DESC LIMIT 1", application);
        if (List.of("RESTORED", "FAILED").contains(application)) jdbc.update("DELETE FROM discord_theme_active_guilds");
    }

    private ThemeScheduleResponse themeSchedule(long id) {
        return themes.list(ana, GUILD).stream().filter(item -> item.id() == id).findFirst().orElseThrow();
    }

    @Test void themeIsAppliedAndReturnsAtTheProgrammedTimesExactlyOnce() {
        long natal = theme("Natal");
        ThemeScheduleResponse created = themes.create(ana, GUILD,
            new ThemeScheduleRequest(natal, "2026-12-24T18:00", "2026-12-26T09:00"));
        assertEquals(Instant.parse("2026-12-24T21:00:00Z"), created.applyAt());
        assertEquals("Ana na comunidade", created.ownerName());
        themes.advance();
        verify(guildClient, never()).dispatchThemeApply(any(), any(), anyLong(), anyLong());

        clock.set("2026-12-24T21:00:10Z");
        themes.advance();
        themes.advance();
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM discord_theme_operations", Integer.class));
        assertEquals("APPLIED", themeSchedule(created.id()).status());
        coddyFinishes("ACTIVE", "SUCCEEDED");
        themes.advance();
        verify(guildClient, never()).dispatchThemeRestore(any(), any(), anyLong(), anyLong());

        // Coddy offline for days: the return still happens, however late.
        clock.set("2026-12-29T12:00:00Z");
        when(guildClient.getResources(any(), any())).thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
        themes.advance();
        assertEquals("APPLIED", themeSchedule(created.id()).status());
        reset(guildClient);
        themes.advance();
        verify(guildClient).dispatchThemeRestore(eq(GUILD), eq(ANA_DISCORD), anyLong(), anyLong());
        coddyFinishes("RESTORED", "SUCCEEDED");
        themes.advance();
        assertEquals("COMPLETED", themeSchedule(created.id()).status());
        assertNull(themeSchedule(created.id()).problem());
    }

    @Test void failedDispatchIsRetriedWithTheSameOperation() {
        long natal = theme("Natal");
        long id = themes.create(ana, GUILD, new ThemeScheduleRequest(natal, "2026-12-24T18:00", null)).id();
        clock.set("2026-12-24T21:00:10Z");
        when(guildClient.dispatchThemeApply(any(), any(), anyLong(), anyLong()))
            .thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE)).thenReturn(null);
        themes.advance();
        assertEquals("SCHEDULED", themeSchedule(id).status());
        themes.advance();
        assertEquals("APPLIED", themeSchedule(id).status());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM discord_theme_operations", Integer.class));
        coddyFinishes("ACTIVE", "SUCCEEDED");
        themes.advance();
        assertEquals("COMPLETED", themeSchedule(id).status());
    }

    @Test void periodsCannotOverlapButMayFollowEachOther() {
        long natal = theme("Natal");
        long anoNovo = theme("Ano Novo");
        long first = themes.create(ana, GUILD, new ThemeScheduleRequest(natal, "2026-12-24T18:00", "2026-12-26T09:00")).id();
        assertEquals(HttpStatus.CONFLICT, status(() -> themes.create(bia, GUILD,
            new ThemeScheduleRequest(anoNovo, "2026-12-26T08:59", "2026-12-27T09:00"))));
        assertEquals(HttpStatus.CONFLICT, status(() -> themes.create(bia, GUILD,
            new ThemeScheduleRequest(anoNovo, "2026-12-23T08:59", null))));
        long second = themes.create(bia, GUILD, new ThemeScheduleRequest(anoNovo, "2026-12-26T09:00", "2027-01-02T09:00")).id();

        clock.set("2026-12-24T21:00:10Z");
        themes.advance();
        coddyFinishes("ACTIVE", "SUCCEEDED");
        clock.set("2026-12-26T12:00:10Z");
        themes.advance();
        // The second waits for the first look to return instead of failing.
        assertEquals("SCHEDULED", themeSchedule(second).status());
        coddyFinishes("RESTORED", "SUCCEEDED");
        themes.advance();
        themes.advance();
        assertEquals("COMPLETED", themeSchedule(first).status());
        assertEquals("APPLIED", themeSchedule(second).status());
    }

    @Test void returnOfAnAlreadyAppliedThemeCanBeProgrammedAndCancelled() {
        long natal = theme("Natal");
        assertEquals(HttpStatus.CONFLICT, status(() -> themes.create(ana, GUILD,
            new ThemeScheduleRequest(natal, null, "2026-12-26T09:00"))));
        jdbc.update("""
            INSERT INTO discord_theme_applications (theme_id, guild_id, actor_discord_user_id, status, frozen_definition_json)
            VALUES (?, ?, 1, 'ACTIVE', '{}')
            """, natal, GUILD_ID);
        long application = jdbc.queryForObject("SELECT MAX(id) FROM discord_theme_applications", Long.class);
        jdbc.update("INSERT INTO discord_theme_active_guilds (guild_id, application_id) VALUES (?, ?)", GUILD_ID, application);
        assertEquals(HttpStatus.CONFLICT, status(() -> themes.create(ana, GUILD,
            new ThemeScheduleRequest(theme("Outro"), "2026-12-24T18:00", null))));
        long id = themes.create(ana, GUILD, new ThemeScheduleRequest(natal, null, "2026-12-26T09:00")).id();
        assertEquals("APPLIED", themeSchedule(id).status());
        assertTrue(new ThemeControlPlaneStore(jdbc).hasOpenSchedule(GUILD_ID, natal));
        themes.cancel(bia, GUILD, id);
        assertFalse(new ThemeControlPlaneStore(jdbc).hasOpenSchedule(GUILD_ID, natal));
        clock.set("2026-12-26T12:00:10Z");
        themes.advance();
        verify(guildClient, never()).dispatchThemeRestore(any(), any(), anyLong(), anyLong());
        assertEquals(HttpStatus.CONFLICT, status(() -> themes.cancel(ana, GUILD, id)));
    }

    @Test void lostPermissionPausesTheThemeAndAnotherPersonResumes() {
        long natal = theme("Natal");
        long id = themes.create(ana, GUILD, new ThemeScheduleRequest(natal, "2026-12-24T18:00", "2026-12-26T09:00")).id();
        when(guildClient.getResources(GUILD, ANA_DISCORD)).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        clock.set("2026-12-24T21:00:10Z");
        themes.advance();
        assertEquals("PAUSED", themeSchedule(id).status());
        assertNotNull(themeSchedule(id).problem());
        assertEquals("bia Discord", themes.resume(bia, GUILD, id).ownerName());
        themes.advance();
        verify(guildClient).dispatchThemeApply(eq(GUILD), eq(BIA_DISCORD), anyLong(), anyLong());
    }

    @Test void aPeriodThatPassedIsReportedInsteadOfAppliedLate() {
        long natal = theme("Natal");
        long id = themes.create(ana, GUILD, new ThemeScheduleRequest(natal, "2026-12-24T18:00", "2026-12-24T19:00")).id();
        clock.set("2026-12-24T22:00:00Z");
        themes.advance();
        assertEquals("FAILED", themeSchedule(id).status());
        assertNotNull(themeSchedule(id).problem());
        verify(guildClient, never()).dispatchThemeApply(any(), any(), anyLong(), anyLong());
        assertEquals(Duration.ofHours(24), ThemeScheduleService.MAX_DELAY);
    }
}
