package com.smartexpensemanager.service.impl;

import com.smartexpensemanager.dto.request.UpdateProfileRequest;
import com.smartexpensemanager.dto.request.DeleteAccountRequest;
import com.smartexpensemanager.dto.request.TotpVerifyRequest;
import com.smartexpensemanager.dto.response.UserResponse;
import com.smartexpensemanager.entity.User;
import com.smartexpensemanager.exception.DuplicateEmailException;
import com.smartexpensemanager.exception.ResourceNotFoundException;
import com.smartexpensemanager.repository.UserRepository;
import com.smartexpensemanager.service.UserService;
import com.smartexpensemanager.util.SecurityUtil;
import org.springframework.stereotype.Service;
import com.smartexpensemanager.security.TotpService;
import com.smartexpensemanager.exception.InvalidCredentialsException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final SecurityUtil securityUtil;
    private final TotpService totpService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.smartexpensemanager.microservices.MicroserviceClient remote;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.smartexpensemanager.microservices.MicroserviceOutbox outbox;

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;

    public UserServiceImpl(UserRepository userRepository, SecurityUtil securityUtil, TotpService totpService,
                           JdbcTemplate jdbcTemplate, PasswordEncoder passwordEncoder, ObjectMapper objectMapper) {
        this.userRepository = userRepository;
        this.securityUtil = securityUtil;
        this.totpService = totpService;
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.objectMapper = objectMapper;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public UserResponse getProfile(Long userId) {
        securityUtil.validateUserAccess(userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        return mapToUserResponse(user);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public UserResponse updateProfile(Long userId, UpdateProfileRequest request) {
        securityUtil.validateUserAccess(userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        String email = request.getEmail().trim().toLowerCase(java.util.Locale.ROOT);
        if (!user.getEmail().equals(email) &&
            userRepository.existsByEmail(email)) {
            throw new DuplicateEmailException("Email already exists");
        }

        user.setName(request.getName());
        user.setEmail(email);
        User updatedUser = userRepository.save(user);
        return mapToUserResponse(updatedUser);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> setupTotp(Long userId) {
        securityUtil.validateUserAccess(userId);
        User user = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        String secret = totpService.generateSecret();
        user.setTotpSecret(secret);
        user.setTotpEnabled(false);
        userRepository.save(user);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("enabled", false);
        response.put("secret", secret);
        response.put("provisioningUri", totpService.provisioningUri(user.getEmail(), secret));
        return response;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> enableTotp(Long userId, TotpVerifyRequest request) {
        securityUtil.validateUserAccess(userId);
        User user = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (!totpService.verify(user.getTotpSecret(), request.code())) {
            throw new InvalidCredentialsException("Authenticator code is invalid");
        }
        user.setTotpEnabled(true);
        userRepository.save(user);
        return Map.of("enabled", true);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void disableTotp(Long userId, TotpVerifyRequest request) {
        securityUtil.validateUserAccess(userId);
        User user = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (!totpService.verify(user.getTotpSecret(), request.code())) {
            throw new InvalidCredentialsException("Authenticator code is invalid");
        }
        user.setTotpEnabled(false);
        user.setTotpSecret(null);
        user.setTotpRecoveryCodes(null);
        userRepository.save(user);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public Map<String, Object> getSecurityStatus(Long userId) {
        securityUtil.validateUserAccess(userId);
        User user = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        return Map.of("totpEnabled", Boolean.TRUE.equals(user.getTotpEnabled()));
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public byte[] exportAccount(Long userId) {
        securityUtil.validateUserAccess(userId);
        User user = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        Map<String, Object> archive = new LinkedHashMap<>();
        archive.put("exportedAt", Instant.now().toString());
        archive.put("profile", Map.of(
                "id", user.getId(),
                "name", user.getName(),
                "email", user.getEmail(),
                "role", user.getRole().name()));
        archive.put("expenses", jdbcTemplate.queryForList("SELECT * FROM expenses WHERE user_id = ?", userId));
        archive.put("incomes", jdbcTemplate.queryForList("SELECT * FROM incomes WHERE user_id = ?", userId));
        archive.put("budgets", jdbcTemplate.queryForList("SELECT * FROM budgets WHERE user_id = ?", userId));
        archive.put("accounts", jdbcTemplate.queryForList("SELECT * FROM accounts WHERE user_id = ?", userId));
        archive.put("goals", jdbcTemplate.queryForList("SELECT * FROM financial_goals WHERE user_id = ?", userId));
        archive.put("recurringTransactions", jdbcTemplate.queryForList("SELECT * FROM recurring_transactions WHERE user_id = ?", userId));
        archive.put("notifications", remote == null ? jdbcTemplate.queryForList("SELECT * FROM notifications WHERE user_id = ?", userId) : remote.export(userId));
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(archive);
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to export account archive", exception);
        }
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void deleteAccount(Long userId, DeleteAccountRequest request) {
        securityUtil.validateUserAccess(userId);
        User user = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (!passwordEncoder.matches(request.password(), user.getPassword())) {
            throw new InvalidCredentialsException("Password confirmation is required");
        }
        jdbcTemplate.update("DELETE FROM goal_contributions WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM recurring_executions WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM recurring_transactions WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM account_transfers WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM financial_goals WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM accounts WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM idempotency_keys WHERE user_id = ?", userId);
        if (outbox != null) outbox.deleteUser(userId);
        jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM audit_logs WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM budgets WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM expenses WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM incomes WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM categories WHERE user_id = ?", userId);
        userRepository.delete(user);
        userRepository.flush();
    }

    private UserResponse mapToUserResponse(User user) {
        return UserResponse.builder()
                .id(user.getId())
                .name(user.getName())
                .email(user.getEmail())
                .role(user.getRole().toString())
                .createdAt(user.getCreatedAt())
                .build();
    }
}
