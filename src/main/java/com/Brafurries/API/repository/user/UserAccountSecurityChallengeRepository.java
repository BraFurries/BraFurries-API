package com.Brafurries.API.repository.user;

import com.Brafurries.API.entity.user.UserAccountSecurityChallenge;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface UserAccountSecurityChallengeRepository extends JpaRepository<UserAccountSecurityChallenge, Long> {
    Optional<UserAccountSecurityChallenge> findByTokenHashAndPurpose(String hash, String purpose);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<UserAccountSecurityChallenge> findByUserIdAndTokenHashAndPurposeAndUsedAtIsNull(Integer userId, String hash, String purpose);
    List<UserAccountSecurityChallenge> findByUserIdAndPurposeAndUsedAtIsNull(Integer userId, String purpose);
    long deleteByExpiresAtBeforeAndUsedAtIsNull(Instant now);
}
