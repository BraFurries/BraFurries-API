package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildAutomationDtos.*;

import com.Brafurries.API.user.dto.GuildManagementDtos.GuildChannel;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildResources;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildRole;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Thread automations (hashtag → role mentions, author-only threads) and the
 * birthday message, which until now were only editable by Discord commands.
 * Same authorization as the other Coddy screens; every save goes to Activity.
 */
@Service
public class GuildAutomationService {
    static final String DEFAULT_BIRTHDAY_MESSAGE = "Hoje é aniversário de {users}! Parabéns!";
    private static final Set<String> THREAD_PARENT_TYPES = Set.of("text", "news", "forum");

    private final GuildManagementAccessService access;
    private final GuildAutomationStore store;
    private final GuildSettingsAuditor auditor;

    public GuildAutomationService(GuildManagementAccessService access, GuildAutomationStore store,
                                  GuildSettingsAuditor auditor) {
        this.access = access;
        this.store = store;
        this.auditor = auditor;
    }

    public ThreadAutomations threads(Authentication auth, String guildId) {
        access.authorize(auth, guildId);
        return store.read(Long.parseLong(guildId));
    }

    public ThreadAutomations updateThreads(Authentication auth, String guildId, ThreadAutomationsRequest request) {
        GuildResources resources = access.authorize(auth, guildId).resources();
        HashtagMentionsRequest hashtags = request.hashtagMentions();
        requireChannels(resources, hashtags.channelIds());
        requireChannels(resources, request.threadOwnerOnly().forumChannelIds());
        if (hashtags.authorRoleId() != null && !hashtags.authorRoleId().isBlank())
            requireRoles(resources, List.of(hashtags.authorRoleId()));
        requireRoles(resources, hashtags.mappings().stream().map(HashtagMapping::roleId).toList());
        Set<String> seen = new HashSet<>();
        for (HashtagMapping mapping : hashtags.mappings()) {
            String tag = GuildAutomationStore.normalizeHashtag(mapping.hashtag()).toLowerCase();
            if (tag.length() < 2 || tag.chars().anyMatch(Character::isWhitespace))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use uma palavra sem espaços, como #arte");
            if (!seen.add(tag))
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "A palavra " + tag + " aparece mais de uma vez");
        }
        if (hashtags.enabled() && (hashtags.channelIds().isEmpty() || hashtags.mappings().isEmpty()))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "Para ativar as menções, escolha ao menos um canal e uma palavra");
        if (request.threadOwnerOnly().enabled() && request.threadOwnerOnly().forumChannelIds().isEmpty())
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "Para ativar a restrição, escolha ao menos um fórum ou canal");
        store.write(Long.parseLong(guildId), request);
        auditor.record(auth, guildId, "thread-automations", Map.of(
            "hashtagMentions", hashtags.enabled(), "threadOwnerOnly", request.threadOwnerOnly().enabled()));
        return store.read(Long.parseLong(guildId));
    }

    public BirthdayMessage birthdayMessage(Authentication auth, String guildId) {
        access.authorize(auth, guildId);
        return new BirthdayMessage(store.readBirthdayMessage(Long.parseLong(guildId)), DEFAULT_BIRTHDAY_MESSAGE);
    }

    public BirthdayMessage updateBirthdayMessage(Authentication auth, String guildId, BirthdayMessageRequest request) {
        access.authorize(auth, guildId);
        String message = request == null || request.message() == null || request.message().isBlank()
            ? null : request.message().trim();
        if (message != null && !message.contains("{users}"))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "Inclua {users} onde os nomes dos aniversariantes devem aparecer");
        store.writeBirthdayMessage(Long.parseLong(guildId), message);
        auditor.record(auth, guildId, "birthday-message", null);
        return new BirthdayMessage(store.readBirthdayMessage(Long.parseLong(guildId)), DEFAULT_BIRTHDAY_MESSAGE);
    }

    private static void requireChannels(GuildResources resources, List<String> ids) {
        Set<String> available = new HashSet<>(resources.channels().stream()
            .filter(channel -> THREAD_PARENT_TYPES.contains(channel.type())).map(GuildChannel::id).toList());
        requireAvailable(ids, available, "Canal inválido, sem tópicos ou pertencente a outro servidor");
    }

    private static void requireRoles(GuildResources resources, List<String> ids) {
        Set<String> available = new HashSet<>(resources.roles().stream().map(GuildRole::id).toList());
        requireAvailable(ids, available, "Cargo inválido ou pertencente a outro servidor");
    }

    private static void requireAvailable(List<String> ids, Set<String> available, String message) {
        for (String id : ids) {
            if (id == null || !id.matches("[1-9]\\d*") || !available.contains(id))
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
        }
    }
}
