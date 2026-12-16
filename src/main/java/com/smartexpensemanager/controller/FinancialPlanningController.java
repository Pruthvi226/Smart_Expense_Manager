package com.smartexpensemanager.controller;

import com.smartexpensemanager.dto.request.*;
import com.smartexpensemanager.service.FinancialPlanningService;
import com.smartexpensemanager.util.SecurityUtil;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/planning")
@Tag(name = "Financial Planning", description = "Accounts, transfers, savings goals, and recurring transactions")
public class FinancialPlanningController {
    private final FinancialPlanningService service;
    private final SecurityUtil securityUtil;

    public FinancialPlanningController(FinancialPlanningService service, SecurityUtil securityUtil) {
        this.service = service;
        this.securityUtil = securityUtil;
    }

    @GetMapping("/accounts")
    public List<Map<String, Object>> accounts() {
        return service.accounts(securityUtil.getCurrentUserId());
    }

    @PostMapping("/accounts")
    public ResponseEntity<Void> createAccount(@Valid @RequestBody AccountRequest request) {
        service.createAccount(securityUtil.getCurrentUserId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping("/transfers")
    public ResponseEntity<Void> transfer(@Valid @RequestBody AccountTransferRequest request) {
        service.transfer(securityUtil.getCurrentUserId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @GetMapping("/transfers")
    public List<Map<String, Object>> transfers() {
        return service.transferHistory(securityUtil.getCurrentUserId());
    }

    @GetMapping("/goals")
    public List<Map<String, Object>> goals() {
        return service.goals(securityUtil.getCurrentUserId());
    }

    @PostMapping("/goals")
    public ResponseEntity<Void> createGoal(@Valid @RequestBody GoalRequest request) {
        service.createGoal(securityUtil.getCurrentUserId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping("/goals/{id}/contributions")
    public ResponseEntity<Void> contribute(@PathVariable Long id, @Valid @RequestBody GoalContributionRequest request) {
        service.contributeToGoal(securityUtil.getCurrentUserId(), id, request);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @GetMapping("/recurring")
    public List<Map<String, Object>> recurring() {
        return service.recurring(securityUtil.getCurrentUserId());
    }

    @PostMapping("/recurring")
    public ResponseEntity<Void> createRecurring(@Valid @RequestBody RecurringRequest request) {
        service.createRecurring(securityUtil.getCurrentUserId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PatchMapping("/recurring/{id}")
    public ResponseEntity<Void> setRecurringActive(@PathVariable Long id, @RequestParam boolean active) {
        service.setRecurringActive(securityUtil.getCurrentUserId(), id, active);
        return ResponseEntity.noContent().build();
    }
}
