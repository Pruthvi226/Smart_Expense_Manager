package com.smartexpensemanager.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record GoalContributionRequest(
        @NotNull @Positive BigDecimal amount,
        @Size(max = 500) String note
) {}
