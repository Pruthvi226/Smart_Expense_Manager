package com.smartexpensemanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class AiQueryRequest {
    @NotBlank(message = "Query text is required")
    @Size(max = 500, message = "Query cannot exceed 500 characters")
    private String query;

    public AiQueryRequest() {}
    public AiQueryRequest(String query) { this.query = query; }

    public String getQuery() { return query; }
    public void setQuery(String query) { this.query = query; }
}
