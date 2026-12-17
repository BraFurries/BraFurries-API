package com.Brafurries.API.repository.user;

import com.Brafurries.API.entity.user.UserSocialIdentity;
import com.Brafurries.API.entity.user.User;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface UserSocialIdentityRepository extends JpaRepository<UserSocialIdentity, Long> {
    @EntityGraph(attributePaths = "user")
    Optional<UserSocialIdentity> findByProviderAndProviderSubject(String provider, String providerSubject);

    /**
     * Current locking read, not a cached JPA identity snapshot. Called only
     * after locking the owning User during OAuth login issuance.
     */
    @Query(value = """
        SELECT login_enabled FROM user_social_identities
         WHERE provider = :provider AND provider_subject = :subject AND unlinked_at IS NULL
         FOR UPDATE
        """, nativeQuery = true)
    Optional<Boolean> currentLoginEnabledForUpdate(
        @Param("provider") String provider, @Param("subject") String subject);

    @Query(value = """
        SELECT login_enabled FROM user_social_identities
         WHERE provider = 'google' AND provider_subject = :subject
           AND user_id = :userId AND unlinked_at IS NULL
         FOR UPDATE
        """, nativeQuery = true)
    Optional<Boolean> currentGoogleLoginEnabledForOwner(
        @Param("subject") String subject, @Param("userId") Integer userId);

    @Query("SELECT s FROM UserSocialIdentity s WHERE s.user.id = :userId AND s.unlinkedAt IS NULL")
    List<UserSocialIdentity> findByUserId(@Param("userId") Integer userId);
    @Query("SELECT s FROM UserSocialIdentity s WHERE s.user.id = :userId AND s.provider = :provider AND s.unlinkedAt IS NULL")
    List<UserSocialIdentity> findByUserIdAndProvider(@Param("userId") Integer userId, @Param("provider") String provider);
    @Query(value = """
        SELECT id FROM user_social_identities
         WHERE user_id = :userId AND provider = 'google' AND unlinked_at IS NOT NULL
         FOR UPDATE
        """, nativeQuery = true)
    List<Long> archivedGoogleIdentitiesForUpdate(@Param("userId") Integer userId);
    boolean existsByUser(User user);
}
