package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildManagementDtos.*;
import static com.Brafurries.API.user.dto.RaffleDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.user.UserDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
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
 * Raffles against the Database-owned schema at an exact reviewed SHA. Coddy is always a double:
 * no Discord effect can happen, and entries are inserted the way Coddy records them.
 */
@EnabledIfEnvironmentVariable(named = "BRF_RAFFLE_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class RaffleMariaDbIntegrationTest {
    private static final String GUILD = "880000000000000001";
    private static final long GUILD_ID = Long.parseLong(GUILD);
    private static final long DISCORD = 900000000000000000L;

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_raffle_disposable")
        .withUsername("brf_raffle_synthetic")
        .withPassword("brf_raffle_synthetic_password")
        .withInitScript("raffle_schema.sql");

    private final Authentication ana = new UsernamePasswordAuthenticationToken("ana@example.test", "n/a", List.of());
    private final CoddyRaffleClient coddy = mock(CoddyRaffleClient.class);
    private final List<Long> gone = new ArrayList<>();
    private JdbcTemplate jdbc;
    private RaffleService raffles;
    private int community;
    private int anaId;

    @BeforeEach
    void setUp() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword(), true);
        jdbc = new JdbcTemplate(dataSource);
        for (String table : List.of("guild_raffle_winners", "guild_raffle_entries", "guild_raffles", "user_temp_roles",
            "user_economy", "config_economy", "user_community_status", "user_discord", "community_discord",
            "communities", "users")) {
            jdbc.update("DELETE FROM " + table + " WHERE 1=1");
        }
        jdbc.update("INSERT INTO communities (name) VALUES ('Synthetic raffles')");
        community = jdbc.queryForObject("SELECT MAX(id) FROM communities", Integer.class);
        jdbc.update("INSERT INTO community_discord (community_id, guild_id, name, active) VALUES (?, ?, 'g', 1)",
            community, GUILD_ID);
        anaId = person(0);
        CommunityDiscord link = new CommunityDiscord();
        Community entity = new Community();
        entity.setId(community);
        link.setCommunity(entity);
        link.setGuildId(GUILD_ID);
        link.setActive(true);
        User user = new User();
        user.setId(anaId);

        GuildManagementAccessService access = mock(GuildManagementAccessService.class);
        when(access.authorize(ana, GUILD)).thenReturn(new AuthorizedGuild(DISCORD, new GuildResources(GUILD,
            List.of(new GuildRole("555", "Brilhante", 2, false, true, false, true),
                new GuildRole("556", "Admin", 3, false, true, true, true)),
            List.of(new GuildChannel("777", "sorteios", "text", null), new GuildChannel("778", "voz", "voice", null)),
            List.of(), new BotCapabilities(true, true, true, List.of()))));
        CommunityDiscordRepository links = mock(CommunityDiscordRepository.class);
        when(links.findByGuildId(GUILD_ID)).thenReturn(Optional.of(link));
        UserRepository users = mock(UserRepository.class);
        when(users.findByEmail("ana@example.test")).thenReturn(Optional.of(user));
        CommunityAuditLogRepository audits = mock(CommunityAuditLogRepository.class);
        when(audits.save(any())).thenAnswer(call -> call.getArgument(0));
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        raffles = new RaffleService(access,
            new GuildActorService(access, links, audits, users, mock(UserDiscordRepository.class), json),
            new EconomyService(access, links, audits, users, jdbc, json, transactions),
            coddy, new RaffleStore(jdbc), transactions);
        when(coddy.publish(eq(GUILD_ID), anyLong(), eq(DISCORD))).thenReturn(888L);
        when(coddy.present(eq(GUILD_ID), anyLong(), anyList())).thenAnswer(call -> {
            List<Long> asked = new ArrayList<>(call.<List<Long>>getArgument(2));
            assertTrue(asked.size() <= 50);
            asked.removeAll(gone);
            return asked;
        });
    }

    private int person(int number) {
        jdbc.update("INSERT INTO users (username, display_name) VALUES (?, ?)", "p" + number, "Pessoa " + number);
        int id = jdbc.queryForObject("SELECT MAX(id) FROM users", Integer.class);
        jdbc.update("INSERT INTO user_discord (user_id, discord_user_id, username, display_name) VALUES (?, ?, ?, ?)",
            id, DISCORD + number, "p" + number, "Pessoa " + number);
        return id;
    }

    private RaffleRequest request(int winners, int price, int coins, String role) {
        return new RaffleRequest("Natal", null, "777", "Um desenho", coins, role, role == null ? null : 24, winners,
            price, null, null, null, LocalDateTime.now(GuildMessageService.ZONE).plusDays(1).toString());
    }

    /** People who paid the price and have nothing left. */
    private void enter(Raffle raffle, int people) {
        for (int number = 1; number <= people; number++) {
            int id = person(number);
            jdbc.update("INSERT INTO user_economy (server_guild_id,user_id,bank_balance) VALUES (?,?,0)", GUILD_ID, id);
            jdbc.update("INSERT INTO guild_raffle_entries VALUES (?,?,?,?,UTC_TIMESTAMP(6))",
                raffle.id(), id, DISCORD + number, raffle.entryPrice());
        }
    }

    private Raffle only() {
        return raffles.list(ana, GUILD).getFirst();
    }

    private long number(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    private static HttpStatus status(Runnable call) {
        return HttpStatus.valueOf(assertThrows(ResponseStatusException.class, call::run).getStatusCode().value());
    }

    private void end(Raffle raffle) {
        jdbc.update("UPDATE guild_raffles SET ends_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?", raffle.id());
    }

    @Test void publishesAndExplainsWhatCannotBePublished() {
        Raffle raffle = raffles.create(ana, GUILD, request(2, 10, 50, "555"));
        assertEquals("OPEN", raffle.status());
        assertEquals("888", raffle.messageId());
        assertEquals("Brilhante", raffle.prizeRoleName());
        assertEquals(24, raffle.prizeRoleHours());
        assertEquals("Pessoa 0", raffle.createdByName());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> raffles.create(ana, GUILD, request(1, 0, 0, "556"))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> raffles.create(ana, GUILD, request(21, 0, 0, null))));
        jdbc.update("INSERT INTO config_economy (server_guild_id, economy_enabled, currency_name, currency_prefix) VALUES (?, 0, 'moedas', '')", GUILD_ID);
        assertEquals(HttpStatus.CONFLICT, status(() -> raffles.create(ana, GUILD, request(1, 10, 0, null))));
        assertEquals("OPEN", raffles.create(ana, GUILD, request(1, 0, 0, null)).status());
    }

    @Test void refusedPublicationLeavesNothingAndDoubtfulOneIsNeverOpened() {
        when(coddy.publish(anyLong(), anyLong(), anyLong()))
            .thenThrow(new GuildOperationException(HttpStatus.FORBIDDEN, "actor_cannot_send", "não"))
            .thenThrow(new GuildOperationException(HttpStatus.SERVICE_UNAVAILABLE, "discord_uncertain", "?"));
        assertEquals(HttpStatus.FORBIDDEN, status(() -> raffles.create(ana, GUILD, request(1, 0, 0, null))));
        assertTrue(raffles.list(ana, GUILD).isEmpty());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, status(() -> raffles.create(ana, GUILD, request(1, 0, 0, null))));
        assertEquals("CANCELLED", only().status());
        assertNotNull(only().problem());
    }

    @Test void drawsOnceAtTheDeadlineAndDeliversThePrizes() {
        Raffle raffle = raffles.create(ana, GUILD, request(3, 10, 50, "555"));
        enter(raffle, 120);
        raffles.advance();
        assertEquals("OPEN", only().status());
        end(raffle);
        raffles.advance();
        raffles.advance();
        Raffle drawn = only();
        assertEquals("DRAWN", drawn.status());
        assertEquals(3, drawn.winners().size());
        assertEquals(120, drawn.entryCount());
        assertNull(drawn.problem());
        assertEquals(150, number("SELECT SUM(bank_balance) FROM user_economy"));
        assertEquals(3, number("SELECT COUNT(*) FROM user_temp_roles WHERE role_id=555 AND status='ACTIVE' AND sync_status='PENDING'"));
        verify(coddy, times(1)).announce(eq(GUILD_ID), eq(raffle.id()), argThat(list -> list.size() == 3), eq(false));
    }

    @Test void whoeverLeftIsPassedOverAndNobodyIsAlsoAResult() {
        Raffle raffle = raffles.create(ana, GUILD, request(5, 0, 0, null));
        enter(raffle, 60);
        for (int number = 1; number <= 58; number++) gone.add(DISCORD + number);
        end(raffle);
        raffles.advance();
        assertEquals(2, only().winners().size());
        Raffle empty = raffles.create(ana, GUILD, request(1, 0, 0, null));
        assertEquals("DRAWN", raffles.drawNow(ana, GUILD, empty.id()).status());
        verify(coddy).announce(GUILD_ID, empty.id(), List.of(), false);
    }

    @Test void unavailableCoddyDelaysTheDrawButEntriesStayClosed() {
        Raffle raffle = raffles.create(ana, GUILD, request(1, 0, 0, null));
        enter(raffle, 2);
        doThrow(new GuildOperationException(HttpStatus.SERVICE_UNAVAILABLE, "discord_uncertain", "?"))
            .when(coddy).present(anyLong(), anyLong(), anyList());
        Raffle waiting = raffles.drawNow(ana, GUILD, raffle.id());
        assertEquals("OPEN", waiting.status());
        assertFalse(waiting.endsAt().isAfter(Instant.now().plusSeconds(5)));
        doReturn(List.of(DISCORD + 1, DISCORD + 2)).when(coddy).present(anyLong(), anyLong(), anyList());
        raffles.advance();
        assertEquals("DRAWN", only().status());
    }

    @Test void doubtfulAnnouncementKeepsTheResultAndIsNeverRepeated() {
        Raffle raffle = raffles.create(ana, GUILD, request(1, 0, 0, null));
        enter(raffle, 1);
        doThrow(new GuildOperationException(HttpStatus.SERVICE_UNAVAILABLE, "discord_uncertain", "?"))
            .when(coddy).announce(anyLong(), anyLong(), anyList(), anyBoolean());
        end(raffle);
        raffles.advance();
        raffles.advance();
        assertEquals("DRAWN", only().status());
        assertTrue(only().problem().contains("não confirmou o anúncio"));
        verify(coddy, times(1)).announce(anyLong(), anyLong(), anyList(), anyBoolean());
    }

    @Test void cancellingReturnsExactlyWhatEachPersonPaid() {
        Raffle raffle = raffles.create(ana, GUILD, request(1, 10, 0, null));
        enter(raffle, 3);
        jdbc.update("UPDATE guild_raffle_entries SET paid_amount=0 WHERE discord_user_id=?", DISCORD + 1);
        doThrow(new GuildOperationException(HttpStatus.SERVICE_UNAVAILABLE, "discord_uncertain", "?"))
            .when(coddy).refresh(anyLong(), anyLong());
        Raffle cancelled = raffles.cancel(ana, GUILD, raffle.id());
        assertEquals("CANCELLED", cancelled.status());
        assertNotNull(cancelled.problem());
        assertEquals(20, number("SELECT SUM(bank_balance) FROM user_economy"));
        assertEquals(HttpStatus.CONFLICT, status(() -> raffles.cancel(ana, GUILD, raffle.id())));
        assertEquals(HttpStatus.CONFLICT, status(() -> raffles.drawNow(ana, GUILD, raffle.id())));
        assertEquals(20, number("SELECT SUM(bank_balance) FROM user_economy"));
    }

    @Test void redrawTakesThePrizeBackRecordsWhyAndNeverRepeatsAPerson() {
        Raffle raffle = raffles.create(ana, GUILD, request(1, 0, 50, "555"));
        enter(raffle, 2);
        RaffleWinner first = raffles.drawNow(ana, GUILD, raffle.id()).winners().getFirst();
        jdbc.update("UPDATE user_economy SET bank_balance=20 WHERE bank_balance=50"); // already spent some
        assertEquals(HttpStatus.BAD_REQUEST,
            status(() -> raffles.redraw(ana, GUILD, raffle.id(), new RedrawRequest(first.id(), " "))));
        Raffle again = raffles.redraw(ana, GUILD, raffle.id(), new RedrawRequest(first.id(), "Não respondeu"));
        assertEquals(2, again.winners().size());
        assertTrue(again.winners().getFirst().replaced());
        assertEquals("Não respondeu", again.winners().getFirst().replaceReason());
        assertEquals("Pessoa 0", again.winners().getFirst().replacedByName());
        RaffleWinner second = again.winners().getLast();
        assertNotEquals(first.username(), second.username());
        assertEquals(50, number("SELECT SUM(bank_balance) FROM user_economy"));
        assertEquals(1, number("SELECT COUNT(*) FROM user_temp_roles WHERE expiring_date>UTC_TIMESTAMP(6)+INTERVAL 23 HOUR"));
        assertEquals(1, number("SELECT COUNT(*) FROM user_temp_roles WHERE expiring_date<=UTC_TIMESTAMP(6)"));
        long discord = DISCORD + Long.parseLong(second.username().substring(1));
        verify(coddy).announce(GUILD_ID, raffle.id(), List.of(discord), true);
        assertEquals(HttpStatus.CONFLICT,
            status(() -> raffles.redraw(ana, GUILD, raffle.id(), new RedrawRequest(second.id(), "Também não"))));
        assertFalse(only().winners().getLast().replaced());
    }

    @Test void redrawKeepsRoleTimeThatCameFromElsewhere() {
        Raffle raffle = raffles.create(ana, GUILD, request(1, 0, 0, "555"));
        enter(raffle, 2);
        for (int number = 1; number <= 2; number++) {
            jdbc.update("""
                INSERT INTO user_temp_roles (disc_community_id,role_id,expiring_date,reason,community_id,guild_id,
                    discord_user_id,grant_source,request_id,created_by_user_id,updated_by_user_id)
                SELECT id,555,UTC_TIMESTAMP(6)+INTERVAL 48 HOUR,'Compra na loja do Coddy',community_id,guild_id,?,
                    'MANUAL',UUID(),?,? FROM community_discord
                """, DISCORD + number, anaId, anaId);
        }
        RaffleWinner winner = raffles.drawNow(ana, GUILD, raffle.id()).winners().getFirst();
        String longer = "SELECT COUNT(*) FROM user_temp_roles WHERE expiring_date>UTC_TIMESTAMP(6)+INTERVAL 71 HOUR";
        String original = "SELECT COUNT(*) FROM user_temp_roles WHERE expiring_date BETWEEN UTC_TIMESTAMP(6)+INTERVAL 47 HOUR AND UTC_TIMESTAMP(6)+INTERVAL 48 HOUR";
        assertEquals(1, number(longer));
        raffles.redraw(ana, GUILD, raffle.id(), new RedrawRequest(winner.id(), "Não respondeu"));
        assertEquals(1, number(longer));
        assertEquals(1, number(original));
    }

    @Test void interruptedPublicationIsClosedWithoutGuessing() {
        Raffle raffle = raffles.create(ana, GUILD, request(1, 0, 0, null));
        jdbc.update("UPDATE guild_raffles SET status='PUBLISHING',message_id=NULL,updated_at=UTC_TIMESTAMP(6)-INTERVAL 6 MINUTE WHERE id=?",
            raffle.id());
        raffles.advance();
        assertEquals("CANCELLED", only().status());
        verify(coddy, never()).announce(anyLong(), anyLong(), anyList(), anyBoolean());
    }
}
