package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.Brafurries.API.user.recruitment.RecruitmentProcessPurgeService.PurgeRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class RecruitmentProcessPurgeServiceTest {
    @Mock CommunityAuthorizationService authorization;
    @Mock RecruitmentProcessPurgeRepository repository;
    @Mock CommunityAuditLogRepository audits;
    @Mock Authentication auth;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    RecruitmentProcessPurgeService service;

    @BeforeEach void setup() {
        service = new RecruitmentProcessPurgeService(new RecruitmentFeatureGate(true, 11),
            authorization, repository, audits, encoder);
    }

    private void actor(boolean owner, boolean admin, boolean active, String password) {
        var community = new Community(); community.setId(11);
        var user = new User(); user.setId(77);
        user.setPasswordHash(password == null ? null : encoder.encode(password));
        when(authorization.requireCapability(auth, 11, CommunityCapability.RECRUITMENT_MANAGE_PROCESSES))
            .thenReturn(new CommunityAuthorizationService.CommunityAccessContext(community, user, owner,
                admin, active, Set.of(CommunityCapability.RECRUITMENT_MANAGE_PROCESSES),
                List.of(), Map.of(), Set.of()));
    }

    private static HttpStatus status(Runnable call) {
        return (HttpStatus) assertThrows(ResponseStatusException.class, call::run).getStatusCode();
    }

    @Test void deletesAfterPasswordAndTitleConfirmationAndAudits() {
        actor(false, true, true, "s3cret");
        when(repository.lockedTitle(11, 70L)).thenReturn("Seleção");
        Map<String, Integer> removed = new LinkedHashMap<>();
        removed.put("applications", 3); removed.put("process", 1);
        when(repository.purge(11, 70L)).thenReturn(removed);
        var result = service.purge(auth, 11, 70L, new PurgeRequest("s3cret", " Seleção "));
        assertEquals(3, result.applicationsRemoved());
        verify(audits).save(argThat(a -> "RECRUITMENT_PROCESS_PURGED".equals(a.getAction())
            && "70".equals(a.getTargetId())));
    }

    @Test void wrongPasswordDeletesNothing() {
        actor(true, false, true, "s3cret");
        assertEquals(HttpStatus.FORBIDDEN,
            status(() -> service.purge(auth, 11, 70L, new PurgeRequest("nope", "Seleção"))));
        verifyNoInteractions(repository, audits);
    }

    @Test void accountWithoutPasswordCannotConfirm() {
        actor(true, false, true, null);
        assertEquals(HttpStatus.FORBIDDEN,
            status(() -> service.purge(auth, 11, 70L, new PurgeRequest("x", "Seleção"))));
        verifyNoInteractions(repository, audits);
    }

    @Test void plainManagerIsNotEnough() {
        actor(false, false, true, "s3cret");
        assertEquals(HttpStatus.FORBIDDEN,
            status(() -> service.purge(auth, 11, 70L, new PurgeRequest("s3cret", "Seleção"))));
        verifyNoInteractions(repository, audits);
    }

    @Test void inactiveAdminIsRefused() {
        actor(false, true, false, "s3cret");
        assertEquals(HttpStatus.FORBIDDEN,
            status(() -> service.purge(auth, 11, 70L, new PurgeRequest("s3cret", "Seleção"))));
        verifyNoInteractions(repository, audits);
    }

    @Test void titleMustMatchExactly() {
        actor(true, false, true, "s3cret");
        when(repository.lockedTitle(11, 70L)).thenReturn("Seleção");
        assertEquals(HttpStatus.BAD_REQUEST,
            status(() -> service.purge(auth, 11, 70L, new PurgeRequest("s3cret", "selecao"))));
        verify(repository, never()).purge(anyInt(), anyLong());
        verifyNoInteractions(audits);
    }

    @Test void missingProcessIsNotFound() {
        actor(true, false, true, "s3cret");
        when(repository.lockedTitle(11, 70L)).thenReturn(null);
        assertEquals(HttpStatus.NOT_FOUND,
            status(() -> service.purge(auth, 11, 70L, new PurgeRequest("s3cret", "Seleção"))));
    }

    @Test void unexpectedDependentDataAbortsWithConflict() {
        actor(true, false, true, "s3cret");
        when(repository.lockedTitle(11, 70L)).thenReturn("Seleção");
        when(repository.purge(11, 70L)).thenThrow(new DataIntegrityViolationException("fk"));
        assertEquals(HttpStatus.CONFLICT,
            status(() -> service.purge(auth, 11, 70L, new PurgeRequest("s3cret", "Seleção"))));
        verifyNoInteractions(audits);
    }

    @Test void tenantGateBlocksBeforeAuthorization() {
        assertEquals(HttpStatus.NOT_FOUND,
            status(() -> service.purge(auth, 12, 70L, new PurgeRequest("s3cret", "Seleção"))));
        verifyNoInteractions(authorization, repository, audits);
    }
}
