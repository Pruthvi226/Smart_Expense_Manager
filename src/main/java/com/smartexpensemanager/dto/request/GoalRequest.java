package com.smartexpensemanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public record GoalRequest(
        @NotBlank @Size(max = 150) String name,
        @NotBlank @Size(max = 30) String goalType,
        @NotNull @Positive BigDecimal targetAmount,
        LocalDate deadline
) {}
