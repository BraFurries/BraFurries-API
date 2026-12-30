package com.Brafurries.API.creatorstudio;

import com.Brafurries.API.creatorstudio.CreatorStudioCommissionDtos.Status;
import java.time.LocalDate;
import java.util.List;

/** Orders brought from another tool. The browser reads the file; only these fields are ever sent. */
public final class CreatorStudioImportDtos {
    private CreatorStudioImportDtos() {}

    /** Without a queue name the orders go to the main queue. A name not used yet creates the queue. */
    public record ImportGroup(String queue, Status status, List<ImportOrder> orders) {}
    /** Without steps, the artist's usual process is copied, as in any new order. */
    public record ImportOrder(String title, String clientName, String description, LocalDate requestedOn,
                              LocalDate dueOn, List<ImportStep> steps) {}
    public record ImportStep(String name, boolean done) {}
    public record ImportRequest(List<ImportGroup> groups) {}
    /** skipped: already registered, same name, client and date. */
    public record ImportResult(int created, int skipped) {}
}
