# V3 Deployment Guide

Use the existing `render.yaml` and `deploy/render/Dockerfile`.

## Required

- External MySQL database
- `JWT_SECRET` of at least 64 UTF-8 bytes
- `SPRING_DATASOURCE_URL`
- `SPRING_DATASOURCE_USERNAME`
- `SPRING_DATASOURCE_PASSWORD`
- Public CA secret file for public MySQL TLS

## Verification

Build the image and run the cloud-free profile test:

```powershell
docker build -f deploy/render/Dockerfile -t smart-expense-manager:render-free .
mvn -Dtest=CloudFreeProfileTest test
```

After deployment, verify readiness, account isolation, login/refresh, transaction persistence, planning accounts, atomic transfers, goal contributions and recurring data.
