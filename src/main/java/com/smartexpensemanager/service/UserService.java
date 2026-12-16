package com.smartexpensemanager.service;

import com.smartexpensemanager.dto.request.UpdateProfileRequest;
import com.smartexpensemanager.dto.request.DeleteAccountRequest;
import com.smartexpensemanager.dto.request.TotpVerifyRequest;
import com.smartexpensemanager.dto.response.UserResponse;
import java.util.Map;

public interface UserService {
    UserResponse getProfile(Long userId);
    UserResponse updateProfile(Long userId, UpdateProfileRequest request);
    Map<String, Object> setupTotp(Long userId);
    Map<String, Object> enableTotp(Long userId, TotpVerifyRequest request);
    void disableTotp(Long userId, TotpVerifyRequest request);
    Map<String, Object> getSecurityStatus(Long userId);
    byte[] exportAccount(Long userId);
    void deleteAccount(Long userId, DeleteAccountRequest request);
}
