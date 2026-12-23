package com.smartexpensemanager.service.impl;

import com.smartexpensemanager.entity.RefreshToken;
import com.smartexpensemanager.entity.User;
import com.smartexpensemanager.exception.ResourceNotFoundException;
import com.smartexpensemanager.exception.TokenRefreshException;
import com.smartexpensemanager.repository.RefreshTokenRepository;
import com.smartexpensemanager.repository.UserRepository;
import com.smartexpensemanager.service.RefreshTokenService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class RefreshTokenServiceImpl implements RefreshTokenService {

    public RefreshTokenServiceImpl(RefreshTokenRepository refreshTokenRepository, UserRepository userRepository) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.userRepository = userRepository;
    }

    @Value("${app.jwtRefreshExpirationMs:604800000}")
    private Long refreshTokenDurationMs;

    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRepository userRepository;

    @Override
    @Transactional
    public Optional<RefreshToken> findByToken(String token) {
        return refreshTokenRepository.findByToken(digest(token));
    }

    @Override
    @Transactional
    public RefreshToken createRefreshToken(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

        return rotate(RefreshToken.builder().user(user).build());
    }

    private static String digest(String secret) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Override
    @Transactional
    public RefreshToken rotate(RefreshToken token) {
        String secret = UUID.randomUUID().toString();
        token.setToken(digest(secret));
        token.setExpiryDate(Instant.now().plusMillis(refreshTokenDurationMs));
        RefreshToken saved = refreshTokenRepository.save(token);
        saved.setIssuedSecret(secret);
        return saved;
    }

    @Override
    @Transactional
    public void revoke(Long userId, String sessionId) {
        refreshTokenRepository.deleteByUser_IdAndSessionId(userId, sessionId);
    }

    @Override
    @Transactional
    public RefreshToken verifyExpiration(RefreshToken token) {
        if (token.getExpiryDate().compareTo(Instant.now()) < 0 || token.isRevoked()) {
            refreshTokenRepository.delete(token);
            throw new TokenRefreshException(token.getToken(), "Refresh token was expired or revoked. Please make a new signin request");
        }
        return token;
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 3600000, initialDelay = 3600000)
    @Transactional
    public void purgeExpired() {
        refreshTokenRepository.purgeExpired(Instant.now());
    }

    @Override
    @Transactional
    public int deleteByUserId(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));
        return refreshTokenRepository.deleteByUser(user);
    }
}
