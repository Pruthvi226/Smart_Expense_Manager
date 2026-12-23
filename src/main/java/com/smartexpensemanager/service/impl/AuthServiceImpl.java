package com.smartexpensemanager.service.impl;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.smartexpensemanager.dto.request.*;
import com.smartexpensemanager.dto.response.*;
import com.smartexpensemanager.entity.RefreshToken;
import com.smartexpensemanager.entity.User;
import com.smartexpensemanager.event.UserRegisteredEvent;
import com.smartexpensemanager.exception.DuplicateEmailException;
import com.smartexpensemanager.exception.InvalidCredentialsException;
import com.smartexpensemanager.exception.ResourceNotFoundException;
import com.smartexpensemanager.exception.TokenRefreshException;
import com.smartexpensemanager.kafka.KafkaProducerService;
import com.smartexpensemanager.repository.UserRepository;
import com.smartexpensemanager.security.JwtTokenProvider;
import com.smartexpensemanager.service.AuthService;
import com.smartexpensemanager.service.RefreshTokenService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.Locale;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.beans.factory.annotation.Value;
import com.smartexpensemanager.event.PasswordResetRequestedEvent;
import com.smartexpensemanager.security.TotpService;

@Service
public class AuthServiceImpl implements AuthService {

    public AuthServiceImpl(UserRepository userRepository, PasswordEncoder passwordEncoder, JwtTokenProvider jwtTokenProvider, RefreshTokenService refreshTokenService, KafkaProducerService kafkaProducerService, ApplicationEventPublisher eventPublisher, TotpService totpService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.refreshTokenService = refreshTokenService;
        this.kafkaProducerService = kafkaProducerService;
        this.eventPublisher = eventPublisher;
        this.totpService = totpService;
    }

    private static final Logger log = LoggerFactory.getLogger(AuthServiceImpl.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final RefreshTokenService refreshTokenService;
    private final KafkaProducerService kafkaProducerService;
    private final ApplicationEventPublisher eventPublisher;
    private final TotpService totpService;

    @Value("${app.public-base-url}")
    private String publicBaseUrl;

    private static final int MAX_FAILED_ATTEMPTS = 5;

    @Override
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String email = normalizeEmail(request.getEmail());
        if (userRepository.existsByEmail(email)) {
            throw new DuplicateEmailException("Email is already registered");
        }

        User user = User.builder()
                .name(request.getName())
                .email(email)
                .password(passwordEncoder.encode(request.getPassword()))
                .role(User.Role.USER)
                .failedLoginAttempts(0)
                .accountNonLocked(true)
                .build();

        User savedUser = userRepository.save(user);

        kafkaProducerService.publishUserRegistered(new UserRegisteredEvent(
                savedUser.getId(), savedUser.getName(), savedUser.getEmail()));

        RefreshToken refreshToken = refreshTokenService.createRefreshToken(savedUser.getId());
        String accessToken = jwtTokenProvider.generateTokenFromUserId(savedUser.getId(), savedUser.getEmail(), refreshToken.getSessionId());

        UserResponse userResponse = UserResponse.builder()
                .id(savedUser.getId())
                .name(savedUser.getName())
                .email(savedUser.getEmail())
                .role(savedUser.getRole().name())
                .createdAt(savedUser.getCreatedAt())
                .build();

        return AuthResponse.builder()
                .token(accessToken)
                .refreshToken(refreshToken.getIssuedSecret())
                .sessionId(refreshToken.getSessionId())
                .user(userResponse)
                .build();
    }

    @Override
    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public AuthResponse login(LoginRequest request) {
        User user = userRepository.findByEmail(normalizeEmail(request.getEmail()))
                .orElseThrow(() -> new InvalidCredentialsException("Invalid email or password"));

        if (Boolean.FALSE.equals(user.getAccountNonLocked())) {
            if (user.getLockTime() != null && user.getLockTime().plusMinutes(15).isBefore(LocalDateTime.now())) {
                user.setAccountNonLocked(true);
                user.setFailedLoginAttempts(0);
                user.setLockTime(null);
            } else {
                throw new InvalidCredentialsException("Account is locked due to 5 failed login attempts. Please try again after 15 minutes.");
            }
        }

        if (!passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            int newAttempts = user.getFailedLoginAttempts() + 1;
            user.setFailedLoginAttempts(newAttempts);
            if (newAttempts >= MAX_FAILED_ATTEMPTS) {
                user.setAccountNonLocked(false);
                user.setLockTime(LocalDateTime.now());
                log.warn("Account locked for user ID {}", user.getId());
            }
            userRepository.save(user);
            throw new InvalidCredentialsException("Invalid email or password");
        }

        if (Boolean.TRUE.equals(user.getTotpEnabled())) {
            if (!totpService.verify(user.getTotpSecret(), request.getTotpCode())) {
                throw new InvalidCredentialsException("A valid authenticator code is required");
            }
        }

        user.setFailedLoginAttempts(0);
        userRepository.save(user);

        RefreshToken refreshToken = refreshTokenService.createRefreshToken(user.getId());
        String accessToken = jwtTokenProvider.generateTokenFromUserId(user.getId(), user.getEmail(), refreshToken.getSessionId());

        UserResponse userResponse = UserResponse.builder()
                .id(user.getId())
                .name(user.getName())
                .email(user.getEmail())
                .role(user.getRole().name())
                .createdAt(user.getCreatedAt())
                .build();

        return AuthResponse.builder()
                .token(accessToken)
                .refreshToken(refreshToken.getIssuedSecret())
                .sessionId(refreshToken.getSessionId())
                .user(userResponse)
                .build();
    }

    @Override
    @Transactional
    public TokenRefreshResponse refreshToken(RefreshTokenRequest request) {
        String requestRefreshToken = request.getRefreshToken();

        return refreshTokenService.findByToken(requestRefreshToken)
                .map(refreshTokenService::verifyExpiration)
                .filter(token -> request.getSessionId().equals(token.getSessionId()))
                .map(token -> {
                    User user = token.getUser();
                    if (Boolean.FALSE.equals(user.getAccountNonLocked())) {
                        throw new TokenRefreshException("", "Account is locked. Please sign in again later.");
                    }
                    String accessToken = jwtTokenProvider.generateTokenFromUserId(user.getId(), user.getEmail(), token.getSessionId());
                    RefreshToken newRefreshToken = refreshTokenService.rotate(token);
                    return TokenRefreshResponse.builder()
                            .accessToken(accessToken)
                            .refreshToken(newRefreshToken.getIssuedSecret())
                            .tokenType("Bearer")
                            .build();
                })
                .orElseThrow(() -> new TokenRefreshException(requestRefreshToken, "Refresh token is not in database!"));
    }

    @Override
    @Transactional
    public ApiResponse logout(Long userId, String sessionId) {
        refreshTokenService.revoke(userId, sessionId);
        return new ApiResponse(true, "User logged out successfully");
    }

    @Override
    @Transactional
    public ApiResponse forgotPassword(ForgotPasswordRequest request) {
        userRepository.findByEmail(normalizeEmail(request.getEmail())).ifPresent(user -> {
            String token = UUID.randomUUID().toString();
            user.setResetPasswordToken(hashResetToken(token));
            user.setResetPasswordTokenExpiresAt(LocalDateTime.now().plusHours(1));
            userRepository.save(user);
            String link = publicBaseUrl.replaceAll("/+$", "") + "/reset-password?token=" + token;
            eventPublisher.publishEvent(new PasswordResetRequestedEvent(user.getEmail(), link));
        });
        return new ApiResponse(true, "If that email is registered, a password reset link will be sent.");
    }

    @Override
    @Transactional
    public ApiResponse resetPassword(ResetPasswordRequest request) {
        User user = userRepository.findByResetPasswordToken(hashResetToken(request.getToken()))
                .orElseThrow(() -> new InvalidCredentialsException("Reset link is invalid or expired"));

        if (user.getResetPasswordTokenExpiresAt() == null || user.getResetPasswordTokenExpiresAt().isBefore(LocalDateTime.now())) {
            throw new InvalidCredentialsException("Reset token has expired");
        }

        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        user.setResetPasswordToken(null);
        user.setResetPasswordTokenExpiresAt(null);
        user.setFailedLoginAttempts(0);
        user.setAccountNonLocked(true);
        user.setLockTime(null);
        userRepository.save(user);
        refreshTokenService.deleteByUserId(user.getId());

        return new ApiResponse(true, "Password reset successfully. You may now login.");
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String hashResetToken(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
