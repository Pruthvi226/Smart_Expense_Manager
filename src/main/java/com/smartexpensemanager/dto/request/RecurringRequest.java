package com.smartexpensemanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public record RecurringRequest(
        @NotBlank @Size(max = 150) String name,
        @NotBlank @Size(max = 20) String type,
        @NotNull @Positive BigDecimal amount,
        @NotBlank @Size(max = 100) String category,
        @NotBlank @Size(max = 20) String frequency,
        @NotNull LocalDate nextRunDate,
        Long accountId
) {}
