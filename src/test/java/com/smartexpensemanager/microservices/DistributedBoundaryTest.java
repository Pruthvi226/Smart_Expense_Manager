package com.smartexpensemanager.microservices;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DistributedBoundaryTest {
    @Test void identityCannotAccessFinancialRoutes() {
        assertTrue(DistributedBoundary.apiAllowed("identity","/api/v1/auth/login"));
        assertTrue(DistributedBoundary.apiAllowed("identity","/api/users/profile"));
        assertFalse(DistributedBoundary.apiAllowed("identity","/api/v1/expenses"));
        assertFalse(DistributedBoundary.apiAllowed("identity","/api/internal/v1/ledger/deletion"));
    }
    @Test void ledgerCannotAccessIdentityRoutes() {
        assertTrue(DistributedBoundary.apiAllowed("ledger","/api/v1/planning/transfers"));
        assertTrue(DistributedBoundary.apiAllowed("ledger","/api/v1/ai/query"));
        assertFalse(DistributedBoundary.apiAllowed("ledger","/api/v1/auth/login"));
        assertFalse(DistributedBoundary.apiAllowed("ledger","/api/v1/users/profile"));
        assertFalse(DistributedBoundary.apiAllowed("ledger","/api/v1/expenses-other"));
    }
    @Test void tokenChecksRejectMissingWeakOrWrongCredentials() {
        String token="a".repeat(64);
        assertTrue(DistributedBoundary.credentialMatches(token,token));
        assertFalse(DistributedBoundary.credentialMatches(token,token+"x"));
        assertFalse(DistributedBoundary.credentialMatches(token,null));
        assertFalse(DistributedBoundary.credentialMatches("short","short"));
    }
}
