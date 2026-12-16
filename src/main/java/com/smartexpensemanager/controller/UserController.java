package com.smartexpensemanager.controller;

import com.smartexpensemanager.dto.request.UpdateProfileRequest;
import com.smartexpensemanager.dto.response.ApiResponse;
import com.smartexpensemanager.dto.response.UserResponse;
import com.smartexpensemanager.service.UserService;
import com.smartexpensemanager.util.SecurityUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import com.smartexpensemanager.dto.request.DeleteAccountRequest;
import com.smartexpensemanager.dto.request.TotpVerifyRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({"/api/v1/users", "/api/users"})
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "User", description = "User profile management endpoints")
public class UserController {

    private final UserService userService;
    private final SecurityUtil securityUtil;

    public UserController(UserService userService, SecurityUtil securityUtil) {
        this.userService = userService;
        this.securityUtil = securityUtil;
    }

    @GetMapping("/profile")
    @Operation(summary = "Get current user profile")
    public ResponseEntity<ApiResponse<UserResponse>> getProfile() {
        Long userId = securityUtil.getCurrentUserId();
        UserResponse response = userService.getProfile(userId);
        return ResponseEntity.ok(ApiResponse.success("Profile retrieved successfully", response));
    }

    @PutMapping("/profile")
    @Operation(summary = "Update current user profile")
    public ResponseEntity<ApiResponse<UserResponse>> updateProfile(@Valid @RequestBody UpdateProfileRequest request) {
        Long userId = securityUtil.getCurrentUserId();
        UserResponse response = userService.updateProfile(userId, request);
        return ResponseEntity.ok(ApiResponse.success("Profile updated successfully", response));
    }

    @GetMapping("/security/totp")
    public ResponseEntity<ApiResponse<Map<String, Object>>> totpStatus() {
        return ResponseEntity.ok(ApiResponse.success("Security status", userService.getSecurityStatus(securityUtil.getCurrentUserId())));
    }

    @PostMapping("/security/totp/setup")
    public ResponseEntity<ApiResponse<Map<String, Object>>> setupTotp() {
        return ResponseEntity.ok(ApiResponse.success("TOTP setup created", userService.setupTotp(securityUtil.getCurrentUserId())));
    }

    @PostMapping("/security/totp/enable")
    public ResponseEntity<ApiResponse<Map<String, Object>>> enableTotp(@Valid @RequestBody TotpVerifyRequest request) {
        return ResponseEntity.ok(ApiResponse.success("TOTP enabled", userService.enableTotp(securityUtil.getCurrentUserId(), request)));
    }

    @PostMapping("/security/totp/disable")
    public ResponseEntity<ApiResponse<Void>> disableTotp(@Valid @RequestBody TotpVerifyRequest request) {
        userService.disableTotp(securityUtil.getCurrentUserId(), request);
        return ResponseEntity.ok(ApiResponse.success("TOTP disabled", null));
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> exportAccount() {
        byte[] archive = userService.exportAccount(securityUtil.getCurrentUserId());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"smart-expense-account-export.json\"")
                .contentType(MediaType.APPLICATION_JSON)
                .body(archive);
    }

    @DeleteMapping("/account")
    public ResponseEntity<ApiResponse<Void>> deleteAccount(@Valid @RequestBody DeleteAccountRequest request) {
        userService.deleteAccount(securityUtil.getCurrentUserId(), request);
        return ResponseEntity.ok(ApiResponse.success("Account deleted", null));
    }
}
