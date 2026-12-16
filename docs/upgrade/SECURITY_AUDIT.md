# V3 Security Audit

## Verified controls

- Spring Security filter chain
- BCrypt password hashing
- Short-lived JWT access tokens
- Refresh-token persistence and rotation
- Secure logout/revocation
- Password reset expiry/single-use support
- Bean validation
- Parameterized SQL and JPA queries
- Object-level user IDs in planning queries
- Correlation and security headers
- CORS and rate-limiting configuration
- Audit and notification records

## V3 planning authorization

Accounts, goals and recurring records are queried only for `SecurityUtil.getCurrentUserId()`. Transfers and goal contributions re-check ownership before mutation.

## Remaining security work

- Actual authenticator-based TOTP enrollment and verification
- HttpOnly cookie evaluation for refresh credentials
- Comprehensive account export/deletion endpoints
- Independent penetration and dependency vulnerability reports
- Production secret rotation and CSP verification

No secrets or real financial records are committed to source control.
