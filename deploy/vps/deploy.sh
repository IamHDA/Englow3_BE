#!/usr/bin/env bash
set -euo pipefail
umask 077

component=${1:?Usage: deploy.sh frontend|backend COMMIT_SHA owner/repository}
revision=${2:?Commit SHA required}
repository=${3:?Image repository required}
[[ "$revision" =~ ^[0-9a-f]{40}$ ]] || { echo 'Invalid commit SHA' >&2; exit 1; }
[[ "$repository" =~ ^[a-z0-9_.-]+/[a-z0-9_.-]+$ ]] || { echo 'Invalid image repository' >&2; exit 1; }
case "$component" in
  frontend) env_files=(web.env bff.env); images=(WEB_IMAGE BFF_IMAGE); suffixes=(-web -bff) ;;
  backend) env_files=(backend.env ai.env); images=(BACKEND_IMAGE AI_IMAGE); suffixes=('' -ai-service) ;;
  *) echo 'Unknown deployment component' >&2; exit 1 ;;
esac

export ENGLOW_ENV_DIR=${ENGLOW_DEPLOY_ROOT:-/opt/englow3-testing}
bundle=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
project_dir="$ENGLOW_ENV_DIR/$component"
for env_file in "${env_files[@]}"; do
  [[ -s "$ENGLOW_ENV_DIR/$env_file" ]] || { echo "Missing $ENGLOW_ENV_DIR/$env_file" >&2; exit 1; }
done
mkdir -p "$project_dir"
# Both repositories serialize their updates, including health checks and rollback.
exec 9>"$ENGLOW_ENV_DIR/deploy.lock"
flock -w 600 9
docker network inspect englow3-testing >/dev/null 2>&1 || docker network create englow3-testing >/dev/null

for index in 0 1; do
  printf '%s=ghcr.io/%s%s:sha-%s\n' "${images[$index]}" "$repository" "${suffixes[$index]}" "$revision"
done > "$bundle/images.env"

compose=(docker compose --env-file "$bundle/images.env" -f "$bundle/compose.yaml")
"${compose[@]}" config --quiet
# Pull everything before replacing a healthy container.
"${compose[@]}" pull
previous=''
if [[ -f "$project_dir/current" ]]; then
  IFS= read -r previous < "$project_dir/current"
fi
if ! "${compose[@]}" up -d --wait --wait-timeout 240; then
  echo 'Deployment failed its health checks.' >&2
  if [[ -n "$previous" && "$previous" != "$bundle" && -f "$previous/images.env" ]]; then
    echo 'Restoring the previous application images (database migrations are not rolled back).' >&2
    docker compose --env-file "$previous/images.env" -f "$previous/compose.yaml" up -d --wait --wait-timeout 240
  fi
  exit 1
fi
if [[ -n "$previous" && "$previous" != "$bundle" ]]; then
  printf '%s\n' "$previous" > "$project_dir/previous.tmp"
  mv -f "$project_dir/previous.tmp" "$project_dir/previous"
fi
printf '%s\n' "$bundle" > "$project_dir/current.tmp"
mv -f "$project_dir/current.tmp" "$project_dir/current"
"${compose[@]}" ps
echo "Deployed $component at $revision"
