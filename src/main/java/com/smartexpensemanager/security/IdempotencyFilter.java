package com.smartexpensemanager.security;

import com.smartexpensemanager.entity.IdempotencyKey;
import com.smartexpensemanager.service.IdempotencyService;
import com.smartexpensemanager.util.SecurityUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.dao.DataIntegrityViolationException;

@Component
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final IdempotencyService idempotencyService;
    private final SecurityUtil securityUtil;

    private final PlatformTransactionManager transactions;

    public IdempotencyFilter(IdempotencyService idempotencyService, SecurityUtil securityUtil,
                             PlatformTransactionManager transactions) {
        this.transactions = transactions;
        this.idempotencyService = idempotencyService;
        this.securityUtil = securityUtil;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String keyHeader = request.getHeader(IDEMPOTENCY_KEY_HEADER);
        String method = request.getMethod();

        // Never store login secrets, logout responses or administrative operations.
        if (!request.getRequestURI().substring(request.getContextPath().length()).matches("/api/(v1/)?(expenses|incomes|budgets|accounts|goals|recurring|categories|planning)(/.*)?")
                || keyHeader == null || keyHeader.isBlank()
                || !("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method))) {
            filterChain.doFilter(request, response);
            return;
        }

        Long userId = securityUtil.getCurrentUserIdQuietly();
        if (userId == null) {
            filterChain.doFilter(request, response);
            return;
        }

        if (keyHeader.length() > 128) {
            response.setStatus(400);
            response.setContentType("application/json");
            response.getWriter().write("{\"status\":400,\"message\":\"Idempotency-Key cannot exceed 128 characters\"}");
            return;
        }

        CachedBodyHttpServletRequest wrappedRequest = new CachedBodyHttpServletRequest(request);
        ContentCachingResponseWrapper wrappedResponse = new ContentCachingResponseWrapper(response);

        String requestHash = idempotencyService.computeHash(
                method + " " + request.getRequestURI() + "?" + request.getQueryString(), wrappedRequest.getCachedBodyAsString());

        var previous = idempotencyService.findKey(userId, keyHeader);
        if (previous.isPresent()) {
            replay(response, previous.get(), requestHash);
            return;
        }

        // The unique insert, application write and replay body commit together.
        // A competing insert waits for commit or rollback in the database.
        // READ_COMMITTED avoids gap locks on an absent key during expiry cleanup in InnoDB.
        var definition = new DefaultTransactionDefinition();
        definition.setIsolationLevel(DefaultTransactionDefinition.ISOLATION_READ_COMMITTED);
        var tx = transactions.getTransaction(definition);
        try {
            IdempotencyKey reservation;
            try {
                reservation = idempotencyService.reserve(userId, keyHeader, requestHash);
            } catch (DataIntegrityViolationException duplicate) {
                transactions.rollback(tx);
                replay(response, idempotencyService.findKey(userId, keyHeader).orElseThrow(() -> duplicate), requestHash);
                return;
            }
            filterChain.doFilter(wrappedRequest, wrappedResponse);
            int status = wrappedResponse.getStatus();
            if (status >= 200 && status < 300) {
                reservation.setResponseStatus(status);
                reservation.setResponseBody(new String(wrappedResponse.getContentAsByteArray(),
                        java.nio.charset.StandardCharsets.UTF_8));
                transactions.commit(tx);
            } else {
                transactions.rollback(tx);
            }
        } finally {
            if (!tx.isCompleted()) transactions.rollback(tx);
        }
        wrappedResponse.copyBodyToResponse();
    }

    private void replay(HttpServletResponse response, IdempotencyKey existingKey, String requestHash)
            throws IOException {
        if (!requestHash.equals(existingKey.getRequestHash())) {
            response.setStatus(409);
            response.setContentType("application/json");
            response.getWriter().write("{\"status\":409,\"message\":\"Idempotency-Key was already used with a different request\"}");
            return;
        }
        response.setStatus(existingKey.getResponseStatus());
        response.setContentType("application/json");
        if (existingKey.getResponseBody() != null) {
            response.getWriter().write(existingKey.getResponseBody());
        }
    }
}
