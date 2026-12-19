#!/usr/bin/env bash
set -euo pipefail
file="${1:-.env.distributed}"
if [[ -e "$file" ]]; then
  echo "Refusing to overwrite $file" >&2; exit 1
fi
umask 077
{
  for key in SEM_IDENTITY_DB_PASSWORD SEM_IDENTITY_ROOT_PASSWORD SEM_LEDGER_DB_PASSWORD SEM_LEDGER_ROOT_PASSWORD SEM_SERVICE_TOKEN SEM_GATEWAY_TOKEN SEM_DELETION_TOKEN; do
    printf '%s=%s\n' "$key" "$(openssl rand -hex 32)"
  done
  for key in SEM_IDENTITY_JWT_SECRET SEM_LEDGER_JWT_SECRET; do
    printf '%s=%s\n' "$key" "$(openssl rand -hex 48)"
  done
  printf 'SEM_DISTRIBUTED_PORT=3200\nSEM_DISTRIBUTED_PUBLIC_URL=http://localhost:3200\n'
} > "$file"
echo "Generated $file with distinct staging credentials; do not commit it."
