package com.smartexpensemanager.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import com.smartexpensemanager.microservices.DistributedBoundary;
import com.smartexpensemanager.microservices.DistributedLedgerService;

public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private final JwtTokenProvider tokenProvider;
    private final CustomUserDetailsService customUserDetailsService;

    public JwtAuthenticationFilter(JwtTokenProvider tokenProvider, CustomUserDetailsService customUserDetailsService) {
        this.tokenProvider = tokenProvider;
        this.customUserDetailsService = customUserDetailsService;
    }

    private String role="legacy", gatewayToken="", deletionToken="";
    private DistributedLedgerService ledger;

    public void configureDistributed(String role, String gatewayToken, String deletionToken, DistributedLedgerService ledger) {
        if (!java.util.Set.of("legacy","identity","ledger").contains(role))
            throw new IllegalArgumentException("Unknown distributed service role");
        if ("ledger".equals(role) && (gatewayToken.length()<32 || deletionToken.length()<32 || gatewayToken.equals(deletionToken) || ledger==null))
            throw new IllegalArgumentException("Distinct distributed service tokens of at least 32 characters required");
        this.role=role; this.gatewayToken=gatewayToken; this.deletionToken=deletionToken; this.ledger=ledger;
    }
    private void reject(HttpServletResponse response, int code) throws IOException {
        response.setStatus(code);
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":"+code+",\"message\":\"Request rejected by service boundary\"}");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path=request.getRequestURI();
        if ("ledger".equals(role) && !DistributedBoundary.health(path)) {
            if (path.equals("/api/internal/v1/ledger/deletion") && "POST".equals(request.getMethod())) {
                if (!DistributedBoundary.credentialMatches(deletionToken,request.getHeader("X-SEM-Deletion-Token"))) {
                    reject(response,401); return;
                }
                filterChain.doFilter(request,response); return;
            }
            if (!(DistributedBoundary.apiAllowed(role,path) || path.equals("/api/internal/v1/ledger/export"))) {
                reject(response,404); return;
            }
            if (!DistributedBoundary.credentialMatches(gatewayToken,request.getHeader("X-SEM-Gateway-Token"))) {
                reject(response,401); return;
            }
            long actor;
            try { actor=Long.parseLong(request.getHeader("X-SEM-Actor")); }
            catch (Exception ex) { reject(response,401); return; }
            if (!ledger.ensureActor(actor)) { reject(response,401); return; }
            UserDetails details=customUserDetailsService.loadUserById(actor);
            var auth=new UsernamePasswordAuthenticationToken(details,null,details.getAuthorities());
            SecurityContextHolder.getContext().setAuthentication(auth);
            filterChain.doFilter(request,response);
            return;
        }
        if ("identity".equals(role) && !DistributedBoundary.health(path) &&
                !DistributedBoundary.apiAllowed(role,path)) {
            reject(response,404); return;
        }
        try {
            String jwt = getJwtFromRequest(request);

            if (StringUtils.hasText(jwt) && tokenProvider.validateToken(jwt)) {
                Long userId = tokenProvider.getUserIdFromJWT(jwt);
                UserDetails userDetails = customUserDetailsService.loadUserById(userId);
                if (!userDetails.isAccountNonLocked() || !userDetails.isEnabled()
                        || !userDetails.isAccountNonExpired() || !userDetails.isCredentialsNonExpired()) {
                    filterChain.doFilter(request, response);
                    return;
                }
                UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                        userDetails, null, userDetails.getAuthorities());
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        } catch (Exception ex) {
            log.debug("Authentication rejected ({})", ex.getClass().getSimpleName());
        }

        filterChain.doFilter(request, response);
    }

    private String getJwtFromRequest(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }
}
