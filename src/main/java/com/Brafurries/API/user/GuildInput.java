package com.Brafurries.API.user;

import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildChannel;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildRole;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Checks shared by what people configure for a guild. */
final class GuildInput {
    private GuildInput() {}

    static GuildChannel textChannel(AuthorizedGuild authorized, String id) {
        return Optional.ofNullable(authorized.resources().channels()).orElse(List.of()).stream()
            .filter(item -> item.id().equals(id) && Set.of("text", "news").contains(item.type()))
            .findFirst().orElseThrow(() -> invalid("Escolha um canal de texto do servidor"));
    }

    static GuildRole role(AuthorizedGuild authorized, String id) {
        return authorized.resources().roles().stream().filter(item -> item.id().equals(id)).findFirst()
            .orElseThrow(() -> invalid("Cargo não encontrado no servidor"));
    }

    /** A date and time chosen on the site, in Brasília time. */
    static Instant localTime(String local) {
        try {
            return LocalDateTime.parse(local == null ? "" : local).atZone(GuildMessageService.ZONE).toInstant();
        } catch (DateTimeException ex) {
            throw invalid("Escolha uma data e um horário válidos");
        }
    }

    static int range(Integer value, int min, int max, String message) {
        if (value == null || value < min || value > max) throw invalid(message);
        return value;
    }

    static String text(String raw, int min, int max, String message) {
        String value = raw == null ? "" : raw.trim();
        if (value.length() < min || value.length() > max) throw invalid(message);
        return value;
    }

    static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}
