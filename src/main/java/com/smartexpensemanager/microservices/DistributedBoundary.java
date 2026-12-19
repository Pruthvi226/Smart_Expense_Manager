package com.smartexpensemanager.microservices;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

/** Explicit service capabilities, independent of the gateway routing table. */
public final class DistributedBoundary {
    private static final Set<String> IDENTITY = Set.of("auth","users","admin","notifications");
    private static final Set<String> LEDGER = Set.of("expenses","incomes","categories","budgets","planning","dashboard","analytics","ai");
    private DistributedBoundary() {}
    public static boolean health(String path) {
        return path.equals("/actuator/health") || path.startsWith("/actuator/health/");
    }
    public static boolean apiAllowed(String role, String path) {
        String prefix = path.startsWith("/api/v1/") ? "/api/v1/" : path.startsWith("/api/") ? "/api/" : null;
        if (prefix==null) return false;
        String segment = path.substring(prefix.length()).split("/",2)[0];
        return "identity".equals(role) ? IDENTITY.contains(segment) : "ledger".equals(role) && LEDGER.contains(segment);
    }
    public static boolean credentialMatches(String expected, String presented) {
        return expected!=null && expected.length()>=32 && presented!=null &&
            MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),presented.getBytes(StandardCharsets.UTF_8));
    }
}
