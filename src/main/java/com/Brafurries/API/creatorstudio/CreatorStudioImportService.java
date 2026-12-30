package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioImportDtos.*;

import com.Brafurries.API.creatorstudio.CreatorStudioCommissionDtos.SaveCommission;
import com.Brafurries.API.creatorstudio.CreatorStudioCommissionDtos.Status;
import com.Brafurries.API.creatorstudio.CreatorStudioPublicDtos.SaveQueue;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Brings a whole board at once, all or nothing, keeping the order the artist
 * arranged by hand. Nothing here is announced in Discord: it is not progress.
 */
@Service
public class CreatorStudioImportService {
    private static final int MAX_ORDERS = 500;
    private static final int MAX_GROUPS = 30;
    private static final int MAX_STEPS = 40;

    private final CreatorStudioAccessService access;
    private final CreatorStudioCommissionService orders;
    private final CreatorStudioQueueService queues;
    private final JdbcTemplate jdbc;

    public CreatorStudioImportService(CreatorStudioAccessService access, CreatorStudioCommissionService orders,
                                      CreatorStudioQueueService queues, JdbcTemplate jdbc) {
        this.access = access;
        this.orders = orders;
        this.queues = queues;
        this.jdbc = jdbc;
    }

    @Transactional
    public ImportResult run(Authentication auth, ImportRequest input) {
        int owner = access.requirePro(auth);
        validate(input);
        // One at a time per artist, so a repeated request finds the first one's orders.
        jdbc.query("SELECT id FROM users WHERE id=? FOR UPDATE", (rs, n) -> rs.getInt("id"), owner);
        int created = 0;
        int skipped = 0;
        for (ImportGroup group : input.groups()) {
            Long queue = queue(auth, owner, group.queue());
            int place = CreatorStudioQueueService.arrange(jdbc, owner, queue);
            for (ImportOrder order : group.orders()) {
                if (exists(owner, order)) {
                    skipped++;
                    continue;
                }
                long id = orders.create(auth, new SaveCommission(order.title().trim(), order.clientName().trim(),
                    order.description() == null || order.description().isBlank() ? null : order.description().trim(),
                    null, order.requestedOn(), order.dueOn(), null, null, queue)).id();
                // How long it has been in progress is unknown, so started_at stays empty.
                jdbc.update("""
                    UPDATE creator_studio_commissions SET queue_order=?,status=?,source_workflow_id=IF(?,NULL,source_workflow_id)
                     WHERE owner_user_id=? AND id=?
                    """, ++place, group.status().name(), hasSteps(order), owner, id);
                if (hasSteps(order)) replaceSteps(owner, id, order.steps());
                created++;
            }
        }
        return new ImportResult(created, skipped);
    }

    private Long queue(Authentication auth, int owner, String name) {
        if (name == null || name.isBlank()) return null;
        return find(owner, name.trim()).stream().findFirst().orElseGet(() -> {
            queues.addQueue(auth, new SaveQueue(name));
            return find(owner, name.trim()).get(0);
        });
    }

    private List<Long> find(int owner, String name) {
        return jdbc.query("SELECT id FROM creator_studio_queues WHERE owner_user_id=? AND name=?",
            (rs, n) -> rs.getLong("id"), owner, name);
    }

    private boolean exists(int owner, ImportOrder order) {
        return !jdbc.query("""
            SELECT id FROM creator_studio_commissions
             WHERE owner_user_id=? AND title=? AND client_name=? AND requested_on=? LIMIT 1
            """, (rs, n) -> rs.getLong("id"), owner, order.title().trim(), order.clientName().trim(), order.requestedOn()).isEmpty();
    }

    /** The order's own checklist wins over the usual process; names already known stay linked. */
    private void replaceSteps(int owner, long id, List<ImportStep> steps) {
        jdbc.update("DELETE FROM creator_studio_commission_steps WHERE owner_user_id=? AND commission_id=?", owner, id);
        for (int i = 0; i < steps.size(); i++) {
            String name = steps.get(i).name().trim();
            // When it was finished is unknown, so completed_at stays empty.
            jdbc.update("""
                INSERT INTO creator_studio_commission_steps(owner_user_id,commission_id,stage_definition_id,name,position,status)
                VALUES (?,?,(SELECT d.id FROM creator_studio_stage_definitions d WHERE d.owner_user_id=? AND d.name=?),?,?,?)
                """, owner, id, owner, name, name, i, steps.get(i).done() ? "DONE" : "PENDING");
        }
    }

    private static boolean hasSteps(ImportOrder order) {
        return order.steps() != null && !order.steps().isEmpty();
    }

    /** Names, dates and texts of each order are checked again by create. */
    private static void validate(ImportRequest input) {
        if (input == null || input.groups() == null || input.groups().isEmpty() || input.groups().size() > MAX_GROUPS) throw invalid();
        int total = 0;
        for (ImportGroup group : input.groups()) {
            // Delivered orders stay out: their delivery date would have to be made up.
            if (group == null || group.status() == null || group.status() == Status.COMPLETED || group.orders() == null) throw invalid();
            total += group.orders().size();
            for (ImportOrder order : group.orders()) {
                if (order == null || order.title() == null || order.title().isBlank() || order.clientName() == null
                    || order.clientName().isBlank() || order.requestedOn() == null) throw invalid();
                if (!hasSteps(order)) continue;
                if (order.steps().size() > MAX_STEPS) throw invalid();
                for (ImportStep step : order.steps())
                    if (step == null || step.name() == null || step.name().isBlank() || step.name().trim().length() > 100) throw invalid();
            }
        }
        if (total == 0) throw invalid();
        if (total > MAX_ORDERS) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Traga até 500 pedidos por vez");
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Confira os pedidos escolhidos");
    }
}
