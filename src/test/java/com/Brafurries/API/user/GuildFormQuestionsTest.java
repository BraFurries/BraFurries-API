package com.Brafurries.API.user;

import static org.junit.jupiter.api.Assertions.*;

import com.Brafurries.API.user.dto.GuildFormDtos.FormQuestion;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class GuildFormQuestionsTest {
    private static FormQuestion choice(List<String> options, Integer most) {
        return new FormQuestion("anything", "CHOICE", "Dias", null, true, options, most);
    }

    private static void rejected(List<FormQuestion> questions) {
        assertThrows(ResponseStatusException.class, () -> GuildFormService.questions(questions));
    }

    @Test void numbersQuestionsAndDropsWhatTheTypeDoesNotUse() {
        List<FormQuestion> questions = GuildFormService.questions(List.of(
            new FormQuestion("x", "LONG", " Conte ", "", false, List.of("a", "b"), 9), choice(List.of(" A ", "B"), null)));
        assertEquals(new FormQuestion("q1", "LONG", "Conte", null, false, null, null), questions.get(0));
        assertEquals(new FormQuestion("q2", "CHOICE", "Dias", null, true, List.of("A", "B"), 1), questions.get(1));
    }

    @Test void refusesWhatDiscordCannotShow() {
        FormQuestion valid = new FormQuestion(null, "SHORT", "Nome", null, true, null, null);
        rejected(null);
        rejected(List.of());
        rejected(Collections.singletonList(null));
        rejected(Collections.nCopies(6, valid));
        rejected(List.of(new FormQuestion(null, "FILE", "Nome", null, true, null, null)));
        rejected(List.of(new FormQuestion(null, "SHORT", "x".repeat(46), null, true, null, null)));
        rejected(List.of(choice(List.of("A"), 1)));
        rejected(List.of(choice(List.of("A", "A "), 1)));
        rejected(List.of(choice(List.of("A", "B"), 3)));
        rejected(List.of(choice(Collections.nCopies(26, "A"), 1)));
    }
}
