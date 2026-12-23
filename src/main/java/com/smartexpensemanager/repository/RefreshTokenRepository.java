package com.smartexpensemanager.repository;

import com.smartexpensemanager.entity.RefreshToken;
import com.smartexpensemanager.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    Optional<RefreshToken> findByToken(String token);
    interface ActiveAccount {
        String getEmail();
        String getRole();
    }

    @org.springframework.data.jpa.repository.Query("""
        select u.email as email, u.role as role from RefreshToken r join r.user u
        where r.sessionId = :sid and u.id = :uid and u.accountNonLocked = true
          and r.revoked = false and r.expiryDate > :now
        """)
    Optional<ActiveAccount> active(String sid, Long uid, java.time.Instant now);

    @Modifying
    @org.springframework.data.jpa.repository.Query("delete from RefreshToken r where r.expiryDate <= :now or r.sessionId is null")
    int purgeExpired(java.time.Instant now);

    long deleteByUser_IdAndSessionId(Long userId, String sessionId);

    @Modifying
    int deleteByUser(User user);
}
