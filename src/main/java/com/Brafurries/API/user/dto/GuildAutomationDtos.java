package com.Brafurries.API.user.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Thread automations and the birthday message (settings that only had Discord commands). */
public final class GuildAutomationDtos {
    private GuildAutomationDtos() {}

    /** A word that, posted in a thread, makes Coddy mention a role (e.g. #arte → @Artistas). */
    public record HashtagMapping(@NotBlank @Size(max = 50) String hashtag, @NotBlank String roleId) {}

    public record HashtagMentions(boolean enabled, List<String> channelIds, String authorRoleId,
                                  List<HashtagMapping> mappings) {}

    public record ThreadOwnerOnly(boolean enabled, List<String> forumChannelIds) {}

    public record ThreadAutomations(HashtagMentions hashtagMentions, ThreadOwnerOnly threadOwnerOnly) {}

    public record HashtagMentionsRequest(@NotNull Boolean enabled, @NotNull @Size(max = 25) List<String> channelIds,
                                         String authorRoleId,
                                         @NotNull @Size(max = 25) List<@Valid HashtagMapping> mappings) {}

    public record ThreadOwnerOnlyRequest(@NotNull Boolean enabled, @NotNull @Size(max = 25) List<String> forumChannelIds) {}

    public record ThreadAutomationsRequest(@NotNull @Valid HashtagMentionsRequest hashtagMentions,
                                           @NotNull @Valid ThreadOwnerOnlyRequest threadOwnerOnly) {}

    /** null message = Coddy's default ("Hoje é aniversário de {users}! Parabéns!"). */
    public record BirthdayMessage(String message, String defaultMessage) {}

    public record BirthdayMessageRequest(@Size(max = 1000) String message) {}
}
