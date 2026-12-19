#!/usr/bin/env bash
set -euo pipefail
umask 077
component=${1:?Component required}
revision=${2:?Commit SHA required}
repository=${3:?Image repository required}
[[ "$component" == frontend || "$component" == backend ]]
[[ "$revision" =~ ^[0-9a-f]{40}$ ]]
[[ "$repository" =~ ^[a-z0-9_.-]+/[a-z0-9_.-]+$ ]]
: "${VPS_HOST:?Configure VPS_HOST}"
: "${VPS_USER:?Configure VPS_USER}"
: "${VPS_SSH_KEY:?Configure VPS_SSH_KEY}"
: "${VPS_SSH_KNOWN_HOSTS:?Configure VPS_SSH_KNOWN_HOSTS}"
: "${GHCR_TOKEN:?Registry token required}"
: "${GHCR_USER:?Registry user required}"
[[ "$GHCR_USER" =~ ^[a-zA-Z0-9_-]+(\[bot\])?$ ]]
port=${VPS_PORT:-26266}
[[ "$port" =~ ^[0-9]+$ ]]
ssh_dir=$(mktemp -d)
trap 'rm -f -- "$ssh_dir/key" "$ssh_dir/known_hosts"; rmdir -- "$ssh_dir"' EXIT
printf '%s\n' "$VPS_SSH_KEY" | tr -d '\r' > "$ssh_dir/key"
printf '%s\n' "$VPS_SSH_KNOWN_HOSTS" > "$ssh_dir/known_hosts"
ssh_options=(-i "$ssh_dir/key" -p "$port" -o BatchMode=yes -o ConnectTimeout=15 -o ServerAliveInterval=15 -o ServerAliveCountMax=3 -o StrictHostKeyChecking=yes -o "UserKnownHostsFile=$ssh_dir/known_hosts")
remote="$VPS_USER@$VPS_HOST"
remote_dir=$(ssh "${ssh_options[@]}" "$remote" "install -d -m 750 /opt/englow3-testing/$component/releases; mktemp -d /opt/englow3-testing/$component/releases/$revision.XXXXXXXX")
[[ "$remote_dir" =~ ^/opt/englow3-testing/$component/releases/$revision\.[a-zA-Z0-9]+$ ]]
bundle=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
tar -C "$bundle" -czf - compose.yaml deploy.sh | ssh "${ssh_options[@]}" "$remote" "tar -xzf - -C '$remote_dir'"
# Each repository uses its own short-lived GITHUB_TOKEN, including for private
# GHCR images. Never install a permanent PAT or copy the SSH key onto the VPS.
printf '%s' "$GHCR_TOKEN" | ssh "${ssh_options[@]}" "$remote" "install -d -m 700 '$remote_dir/registry'; docker --config '$remote_dir/registry' login ghcr.io -u '$GHCR_USER' --password-stdin"
ssh "${ssh_options[@]}" "$remote" "trap 'rm -f -- \"$remote_dir/registry/config.json\"; rmdir -- \"$remote_dir/registry\"' EXIT; DOCKER_CONFIG='$remote_dir/registry' bash '$remote_dir/deploy.sh' '$component' '$revision' '$repository'"
