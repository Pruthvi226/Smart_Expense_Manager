package com.smartexpensemanager.security;

import com.smartexpensemanager.entity.IdempotencyKey;
import com.smartexpensemanager.exception.IdempotencyException;
import com.smartexpensemanager.service.IdempotencyService;
import com.smartexpensemanager.util.SecurityUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.util.Optional;

@Component
public class IdempotencyFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyFilter.class);
    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final IdempotencyService idempotencyService;
    private final SecurityUtil securityUtil;

    @org.springframework.beans.factory.annotation.Value("${app.distributed.role:legacy}")
    private String role="legacy";
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    public IdempotencyFilter(IdempotencyService idempotencyService, SecurityUtil securityUtil) {
        this.idempotencyService = idempotencyService;
        this.securityUtil = securityUtil;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String keyHeader = request.getHeader(IDEMPOTENCY_KEY_HEADER);
        String method = request.getMethod();

        if (keyHeader == null || keyHeader.isBlank()
                || !("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method))) {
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

        if ("ledger".equals(role)) {
            // A read-only Copilot query is not a financial mutation.
            if (request.getRequestURI().startsWith("/api/v1/ai/")) {
                filterChain.doFilter(wrappedRequest,response);
                return;
            }
            if (transactionManager==null || jdbc==null) {
                response.sendError(503); return;
            }
            executeAtomically(wrappedRequest,wrappedResponse,filterChain,userId,keyHeader,requestHash);
            return;
        }

        Optional<IdempotencyKey> existingKeyOpt = idempotencyService.findKey(userId, keyHeader);
        if (existingKeyOpt.isPresent()) {
            IdempotencyKey existingKey = existingKeyOpt.get();
            if (!requestHash.equals(existingKey.getRequestHash())) {
                response.setStatus(409);
                response.setContentType("application/json");
                response.getWriter().write("{\"status\":409,\"message\":\"Idempotency-Key was already used with a different request\"}");
                return;
            }
            log.info("Duplicate request detected with Idempotency-Key: {}. Returning cached response.", keyHeader);
            response.setStatus(existingKey.getResponseStatus());
            response.setContentType("application/json");
            if (existingKey.getResponseBody() != null) {
                response.getWriter().write(existingKey.getResponseBody());
            }
            return;
        }

        filterChain.doFilter(wrappedRequest, wrappedResponse);

        int status = wrappedResponse.getStatus();
        if (status >= 200 && status < 300) {
            String responseBody = new String(wrappedResponse.getContentAsByteArray());
            try {
                idempotencyService.saveKey(userId, keyHeader, requestHash, status, responseBody);
            } catch (Exception e) {
                log.error("Failed to save idempotency key record: {}", e.getMessage());
            }
        }

        wrappedResponse.copyBodyToResponse();
    }

    /**
     * The ledger holds the same user row lock for the mutation and the idempotency journal.
     * The response is not sent to the caller until the database commit succeeds.
     */
    private void executeAtomically(CachedBodyHttpServletRequest request, ContentCachingResponseWrapper response,
            FilterChain chain, Long uid, String key, String hash) throws IOException, ServletException {
        try {
            new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE",Long.class,uid);
                // Allow reuse after the explicit 24-hour replay retention window.
                jdbc.update("DELETE FROM idempotency_keys WHERE user_id=? AND idempotency_key=? AND expires_at<=?",
                        uid,key,java.time.LocalDateTime.now());
                try {
                    var prior=idempotencyService.findKey(uid,key);
                    if (prior.isPresent()) {
                        var saved=prior.get();
                        response.setContentType("application/json");
                        if (!hash.equals(saved.getRequestHash())) {
                            response.setStatus(409);
                            response.getWriter().write("{\"status\":409,\"message\":\"Idempotency key reused with a different request\"}");
                        } else {
                            response.setStatus(saved.getResponseStatus());
                            if (saved.getResponseBody()!=null) response.getWriter().write(saved.getResponseBody());
                        }
                        return;
                    }
                    chain.doFilter(request,response);
                    if (response.getStatus()>=200 && response.getStatus()<300) {
                        idempotencyService.saveKey(uid,key,hash,response.getStatus(),
                                new String(response.getContentAsByteArray(),java.nio.charset.StandardCharsets.UTF_8));
                    } else {
                        tx.setRollbackOnly();
                    }
                } catch (IOException | ServletException ex) { throw new IllegalStateException("Ledger request failed",ex); }
            });
            response.copyBodyToResponse();
        } catch (RuntimeException ex) {
            // Do not leak driver errors, and do not return an uncommitted success response.
            response.resetBuffer();
            response.setStatus(503);
            response.setContentType("application/json");
            response.getWriter().write("{\"status\":503,\"message\":\"Ledger operation could not commit; retry with the same idempotency key\"}");
            response.copyBodyToResponse();
        }
    }
}
