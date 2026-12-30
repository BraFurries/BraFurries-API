package com.Brafurries.API.creatorstudio;

import java.time.LocalDate;
import java.util.List;

/** What the artist shows to everyone: the public queue and the Discord notices. */
public final class CreatorStudioPublicDtos {
    private CreatorStudioPublicDtos() {}

    public enum PublicMode { NAME, ANONYMOUS, HIDDEN }
    public record SavePublicMode(PublicMode mode) {}

    public record Queue(long id, String name, long openOrders) {}
    public record SaveQueue(String name) {}
    public record ReorderQueues(List<Long> ids) {}
    public record SetQueue(Long queueId) {}

    /** openOrders: how many open orders the page shows, or would show. */
    public record PublicQueueSettings(boolean enabled, String handle, String message, long openOrders) {}
    public record SavePublicQueue(boolean enabled, String handle, String message) {}

    /**
     * Everything anyone can ever see of an order. Never add the client, dates agreed,
     * description, notes, references or an id here. An anonymous order has no title,
     * only the kind of art, when it has one.
     */
    public record PublicOrder(String title, String kind, String queue, String step, Integer stepsDone,
                              Integer stepsTotal, LocalDate finishedOn) {}
    public record WaitingQueue(String name, List<PublicOrder> orders) {}
    public record PublicQueue(String artistName, String message, List<PublicOrder> working,
                              List<WaitingQueue> waiting, List<PublicOrder> paused, List<PublicOrder> finished) {}

    public record NoticeSettings(boolean enabled, String guildId, String guildName, String channelId, String channelName,
                                 String name, String language, boolean onStarted, boolean onStep, boolean onFinished,
                                 String problem) {}
    /** settings is null until a channel is connected. */
    public record NoticeState(NoticeSettings settings) {}
    /** avatar: optional PNG, JPEG or GIF data URL; null keeps the photo unless the channel changes. */
    public record SaveNotices(boolean enabled, String guildId, String guildName, String channelId, String name,
                              String avatar, String language, boolean onStarted, boolean onStep, boolean onFinished) {}
}
