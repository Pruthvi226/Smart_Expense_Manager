package com.smartexpensemanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record AccountRequest(
        @NotBlank @Size(max = 100) String name,
        @NotBlank @Size(max = 30) String type,
        @NotNull BigDecimal openingBalance,
        @Size(max = 150) String institution
) {}
