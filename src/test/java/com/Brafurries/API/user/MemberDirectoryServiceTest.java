package com.Brafurries.API.user;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserCommunityStatus;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MemberDirectoryServiceTest {
    @Mock CommunityAuthorizationService authorization;
    @Mock MemberDirectoryRepository directory;
    @Mock com.Brafurries.API.repository.user.UserRepository users;
    @Mock com.Brafurries.API.repository.user.UserCommunityStatusRepository memberships;
    @Mock com.Brafurries.API.repository.user.UserDiscordRepository discordAccounts;
    @Mock com.Brafurries.API.repository.user.UserTelegramRepository telegramAccounts;
    @Mock com.Brafurries.API.repository.community.CommunityTeamRoleRepository roles;
    @Mock com.Brafurries.API.repository.community.CommunityTeamRoleAssignmentRepository assignments;
    @Mock CommunityNetworkAvailabilityService networkAvailability;
    @Mock CommunityMembershipStatusResolver statusResolver;
    @Mock com.Brafurries.API.admin.AdminUserCommunityContextService communityContext;
    @InjectMocks MemberDirectoryService service;
    @Mock Authentication auth;

    private void viewer(CommunityCapability... capabilities) {
        var community = new Community();
        community.setId(11);
        when(authorization.requireCapability(auth, 11, CommunityCapability.MEMBERS_VIEW))
            .thenReturn(new CommunityAuthorizationService.CommunityAccessContext(
                community, new User(), false, false, true, Set.of(capabilities), List.of(), java.util.Map.of(),
                Set.of()));
    }

    @Test void moderationFiltersRequireMemberDetails() {
        viewer(CommunityCapability.MEMBERS_VIEW);
        assertThrows(ResponseStatusException.class,
            () -> service.list(auth, 11, 1, 20, null, "banned"));
        verifyNoInteractions(directory);
    }

    @Test void listHidesModerationTotalsWithoutMemberDetails() {
        viewer(CommunityCapability.MEMBERS_VIEW);
        var result = service.list(auth, 11, 1, 20, "  @lobo ", null);
        assertNull(result.summary().withActiveBans());
        verify(directory).count(eq(11), eq("lobo"), eq(MemberDirectoryRepository.Filter.ALL), any());
        verify(directory, never()).counts(any(), any(), any());
    }

    @Test void dossierOmitsEverySectionTheViewerCannotSee() {
        viewer(CommunityCapability.MEMBERS_VIEW);
        var membership = mock(UserCommunityStatus.class);
        var member = new User();
        member.setId(5);
        when(membership.getUser()).thenReturn(member);
        when(memberships.findAllByUserIdAndCommunityIdOrderByMemberSinceAscIdAsc(5, 11))
            .thenReturn(List.of(membership));
        var dossier = service.dossier(auth, 11, 5);
        assertNull(dossier.moderation());
        assertNull(dossier.context());
        assertNull(dossier.events());
        assertNull(dossier.birthday());
        assertNull(dossier.roles());
        assertNull(dossier.applications());
        verifyNoInteractions(directory, communityContext);
    }

    @Test void membersOfOtherCommunitiesAreNotFound() {
        viewer(CommunityCapability.MEMBERS_VIEW, CommunityCapability.MEMBER_DETAILS_VIEW);
        assertThrows(ResponseStatusException.class, () -> service.dossier(auth, 11, 999));
        verifyNoInteractions(directory, communityContext);
    }
}
