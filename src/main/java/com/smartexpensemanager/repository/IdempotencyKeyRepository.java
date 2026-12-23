package com.smartexpensemanager.repository;

import com.smartexpensemanager.entity.IdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, Long> {
    Optional<IdempotencyKey> findByUserIdAndIdempotencyKey(Long userId, String idempotencyKey);

    @Modifying
    @org.springframework.data.jpa.repository.Query("""
        delete from IdempotencyKey k where k.userId = :uid and k.idempotencyKey = :key
        and k.expiresAt <= :now
        """)
    void removeExpired(Long uid, String key, LocalDateTime now);

    @Modifying
    void deleteByExpiresAtBefore(LocalDateTime now);
}
