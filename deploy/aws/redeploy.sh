#!/usr/bin/env bash
# Run from the existing EC2 checkout after pulling a reviewed release.
# Keeps the database, volumes, .env.aws, and Caddy container intact.
set -Eeuo pipefail
cd "$(git rev-parse --show-toplevel)"
test -f .env.aws && test -f compose.aws.yml || {
  echo "Missing the existing EC2 .env.aws or compose.aws.yml; refusing to deploy." >&2
  exit 1
}
compose=(sudo docker compose --env-file .env.aws -f compose.aws.yml)
"${compose[@]}" config --quiet
old_container=$("${compose[@]}" ps -q app)
if [[ -z "$old_container" ]]; then
  echo "Existing app container not found; refusing automatic rollback deployment." >&2
  exit 1
fi
old_image=$(sudo docker inspect --format '{{.Image}}' "$old_container")
image_ref=$(sudo docker inspect --format '{{.Config.Image}}' "$old_container")
rollback_tag="smart-expense-manager:aws-rollback-$(date -u +%Y%m%d%H%M%S)"
sudo docker image tag "$old_image" "$rollback_tag"

echo "Building update; previous image retained as $rollback_tag"
"${compose[@]}" build app
if "${compose[@]}" up -d --no-deps --wait --wait-timeout 180 app &&
   curl --fail --silent --show-error --max-time 10 http://127.0.0.1:3000/actuator/health/readiness | grep -q '"status":"UP"'; then
  "${compose[@]}" ps
  echo "Application readiness passed. Test public HTTPS and Copilot with a test account."
  echo "Rollback image retained: $rollback_tag"
else
  echo "Candidate failed readiness; restoring previous app image (database untouched)." >&2
  "${compose[@]}" logs --tail=60 app || true
  sudo docker image tag "$old_image" "$image_ref"
  "${compose[@]}" up -d --no-deps --no-build --force-recreate --wait --wait-timeout 180 app
  exit 1
fi
