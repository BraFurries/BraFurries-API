package com.Brafurries.API.creatorstudio;

import com.Brafurries.API.creatorstudio.CreatorStudioCommissionDtos.Status;
import com.Brafurries.API.creatorstudio.CreatorStudioPublicDtos.PublicMode;
import com.Brafurries.API.user.dto.GuildWebhookDtos.Embed;
import java.util.List;
import java.util.Set;

/** Compares an order with how it was and says what changed, or nothing when it was undone. */
final class CreatorStudioNoticeText {
    private static final int COLOR = 0x8a3594;

    record Step(long id, String name, boolean done, boolean current) {}
    record Order(String title, String kind, PublicMode mode, Status status, List<Step> steps) {}
    record Options(String artist, boolean english, boolean onStarted, boolean onStep, boolean onFinished, String queueUrl) {}

    private CreatorStudioNoticeText() {}

    /** Null when there is nothing the artist wants announced. */
    static Embed compose(Status before, Set<Long> doneBefore, Order now, Options options) {
        if (now.mode() == PublicMode.HIDDEN) return null;
        List<String> finished = now.steps().stream().filter(step -> step.done() && !doneBefore.contains(step.id()))
            .map(Step::name).toList();
        boolean delivered = now.status() == Status.COMPLETED && before != Status.COMPLETED;
        boolean started = before == Status.QUEUED && now.status() == Status.IN_PROGRESS;
        boolean en = options.english();
        String event;
        if (delivered && options.onFinished()) event = en ? "finished an order" : "finalizou um pedido";
        else if (!finished.isEmpty() && options.onStep()) event = (en ? "completed " : "completou ") + names(finished, en);
        else if (started && options.onStarted()) event = en ? "started an order" : "começou um pedido";
        else return null;
        String text = "**" + plain(label(now, en)) + "**";
        String progress = progress(now, en);
        if (progress != null) text += "\n" + progress;
        if (options.queueUrl() != null) text += "\n\n[" + (en ? "See the queue" : "Ver a fila") + "](" + options.queueUrl() + ")";
        return new Embed(cut(plain(options.artist()) + " " + event), text, null, COLOR, null,
            null, null, null, null, null, null, null, List.of());
    }

    private static String label(Order order, boolean en) {
        if (order.mode() == PublicMode.NAME) return order.title();
        String anonymous = en ? "Anonymous" : "Anônimo";
        return order.kind() == null ? anonymous : anonymous + " (" + order.kind() + ")";
    }

    private static String names(List<String> steps, boolean en) {
        if (steps.size() > 3) return steps.size() + (en ? " steps" : " etapas");
        List<String> quoted = steps.stream().map(name -> "\"" + plain(name) + "\"").toList();
        if (quoted.size() == 1) return quoted.get(0);
        return String.join(", ", quoted.subList(0, quoted.size() - 1)) + (en ? " and " : " e ") + quoted.get(quoted.size() - 1);
    }

    private static String progress(Order order, boolean en) {
        int total = order.steps().size();
        long done = order.steps().stream().filter(Step::done).count();
        if (total == 0 || order.status() == Status.COMPLETED) return null;
        if (done == total) return en ? "All steps done" : "Todas as etapas prontas";
        String count = en ? done + " of " + total + " steps done" : done + " de " + total + " etapas prontas";
        return order.steps().stream().filter(Step::current).findFirst()
            .map(step -> (en ? "Now on " : "Agora em ") + plain(step.name()) + ". " + count).orElse(count);
    }

    /** What the artist typed is text, never Discord formatting. */
    static String plain(String text) {
        return text.replaceAll("([\\\\`*_~|<>\\[\\]#])", "\\\\$1");
    }

    private static String cut(String title) {
        return title.length() <= 256 ? title : title.substring(0, 255) + "…";
    }
}
