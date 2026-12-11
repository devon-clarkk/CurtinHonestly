package com.curtinhonestly.backend.repo;

import com.curtinhonestly.backend.domain.User;
import com.curtinhonestly.backend.domain.VerificationPurpose;
import com.curtinhonestly.backend.domain.VerificationToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Optional;

public interface VerificationTokenRepo extends JpaRepository<VerificationToken, String> {

    Optional<VerificationToken> findByTokenHash(String tokenHash);

    /**
     * Invalidate any outstanding unused tokens for a user + purpose, so issuing a
     * fresh link supersedes older ones.
     */
    @Modifying
    @Query("update VerificationToken t set t.usedAt = CURRENT_TIMESTAMP " +
            "where t.user = :user and t.purpose = :purpose and t.usedAt is null")
    void invalidateOutstanding(User user, VerificationPurpose purpose);

    /**
     * Consume a token if, and only if, it is still unused. Returns the number of rows
     * changed: 1 when this call claimed the token, 0 when another request got there
     * first. A conditional update is atomic in the database, which a read-then-save
     * of {@code usedAt} is not.
     */
    @Modifying
    @Query("update VerificationToken t set t.usedAt = :now where t.id = :id and t.usedAt is null")
    int markUsed(String id, Instant now);
}
