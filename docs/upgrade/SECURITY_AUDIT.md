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
- Authenticator-app TOTP setup and verification
- Password-confirmed account deletion
- Database-backed complete JSON account export

## V3 planning authorization

Accounts, goals and recurring records are queried only for `SecurityUtil.getCurrentUserId()`. Transfers and goal contributions re-check ownership before mutation.

## Remaining security work

- HttpOnly cookie evaluation for refresh credentials
- Independent penetration and dependency vulnerability reports
- Production secret rotation and CSP verification

No secrets or real financial records are committed to source control.
