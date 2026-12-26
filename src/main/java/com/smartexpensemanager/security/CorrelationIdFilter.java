package com.smartexpensemanager.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

@Component
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final String CORRELATION_ID_HEADER = "X-Correlation-ID";
    public static final String CORRELATION_ID_KEY = "correlationId";

    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final Logger ACCESS = LoggerFactory.getLogger("sem.request");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String correlationId = request.getHeader(CORRELATION_ID_HEADER);
        if (correlationId == null || !SAFE_ID.matcher(correlationId).matches()) {
            correlationId = UUID.randomUUID().toString();
        }

        long started = System.nanoTime();
        String previous = MDC.get(CORRELATION_ID_KEY);
        MDC.put(CORRELATION_ID_KEY, correlationId);
        response.setHeader(CORRELATION_ID_HEADER, correlationId);

        boolean completed = false;
        try {
            filterChain.doFilter(request, response);
            completed = true;
        } finally {
            try {
                String method = switch (request.getMethod()) {
                    case "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS" -> request.getMethod();
                    default -> "OTHER";
                };
                // Only allowlisted values and numbers. Never log paths, parameters or bodies.
                ACCESS.info("{\"event\":\"access\",\"correlationId\":\"{}\",\"method\":\"{}\",\"status\":{},\"durationUs\":{}}",
                        correlationId, method, completed ? response.getStatus() : 500,
                        (System.nanoTime() - started) / 1000);
            } finally {
                if (previous == null) MDC.remove(CORRELATION_ID_KEY);
                else MDC.put(CORRELATION_ID_KEY, previous);
            }
        }
    }
}
