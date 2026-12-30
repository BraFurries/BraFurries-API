package com.Brafurries.API.creatorstudio;

import static org.junit.jupiter.api.Assertions.*;

import com.Brafurries.API.creatorstudio.CreatorStudioCommissionDtos.Status;
import com.Brafurries.API.creatorstudio.CreatorStudioNoticeText.Options;
import com.Brafurries.API.creatorstudio.CreatorStudioNoticeText.Order;
import com.Brafurries.API.creatorstudio.CreatorStudioNoticeText.Step;
import com.Brafurries.API.creatorstudio.CreatorStudioPublicDtos.PublicMode;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CreatorStudioNoticeTextTest {
    private static final Options PT = new Options("Zyria", false, true, true, true, "https://site/fila/zyria");

    private static Order order(PublicMode mode, Status status, int done) {
        String[] names = {"Sketch", "Lineart", "Cor_base", "Final"};
        return new Order("Duda_2 [x]", "Fullbody", mode, status, java.util.stream.IntStream.range(0, 4)
            .mapToObj(i -> new Step(i, names[i], i < done, i == done)).toList());
    }

    @Test
    void saysWhichStepsWereCompletedAndWhereTheOrderIs() {
        var one = CreatorStudioNoticeText.compose(Status.IN_PROGRESS, Set.of(0L), order(PublicMode.NAME, Status.IN_PROGRESS, 2), PT);
        assertEquals("Zyria completou \"Lineart\"", one.title());
        assertEquals("**Duda\\_2 \\[x\\]**\nAgora em Cor\\_base. 2 de 4 etapas prontas\n\n[Ver a fila](https://site/fila/zyria)", one.description());
        var three = CreatorStudioNoticeText.compose(Status.QUEUED, Set.of(), order(PublicMode.NAME, Status.IN_PROGRESS, 3), PT);
        assertEquals("Zyria completou \"Sketch\", \"Lineart\" e \"Cor\\_base\"", three.title());
        var english = CreatorStudioNoticeText.compose(Status.IN_PROGRESS, Set.of(), order(PublicMode.NAME, Status.IN_PROGRESS, 4),
            new Options("Zyria", true, false, true, true, null));
        assertEquals("Zyria completed 4 steps", english.title());
        assertEquals("**Duda\\_2 \\[x\\]**\nAll steps done", english.description());
    }

    @Test
    void anonymousOrdersNeverCarryTheirName() {
        var notice = CreatorStudioNoticeText.compose(Status.IN_PROGRESS, Set.of(), order(PublicMode.ANONYMOUS, Status.COMPLETED, 4), PT);
        assertEquals("Zyria finalizou um pedido", notice.title());
        assertTrue(notice.description().startsWith("**Anônimo (Fullbody)**"));
        assertFalse((notice.title() + notice.description()).contains("Duda"));
        assertNull(CreatorStudioNoticeText.compose(Status.IN_PROGRESS, Set.of(), order(PublicMode.HIDDEN, Status.COMPLETED, 4), PT));
    }

    @Test
    void undoneOrUnwantedChangesSayNothing() {
        assertNull(CreatorStudioNoticeText.compose(Status.IN_PROGRESS, Set.of(0L, 1L), order(PublicMode.NAME, Status.IN_PROGRESS, 2), PT));
        assertNull(CreatorStudioNoticeText.compose(Status.IN_PROGRESS, Set.of(0L, 1L), order(PublicMode.NAME, Status.IN_PROGRESS, 1), PT));
        assertNull(CreatorStudioNoticeText.compose(Status.QUEUED, Set.of(), order(PublicMode.NAME, Status.IN_PROGRESS, 0),
            new Options("Zyria", false, false, true, true, null)));
        assertEquals("Zyria começou um pedido", CreatorStudioNoticeText.compose(Status.QUEUED, Set.of(),
            order(PublicMode.NAME, Status.IN_PROGRESS, 0), PT).title());
    }
}
