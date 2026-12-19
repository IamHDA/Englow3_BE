#!/usr/bin/env bash
# Exercise failure handling without starting containers or accessing credentials.
set -euo pipefail
source_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
sandbox=$(mktemp -d /tmp/englow-deploy-test.XXXXXXXX)
trap 'rm -rf -- "$sandbox"' EXIT
mkdir -p "$sandbox/bin"
cat > "$sandbox/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -eu
echo "$*" >> "$DOCKER_TEST_LOG"
if [[ " $* " == *' pull '* && "${FAIL_PULL:-}" == true ]]; then exit 1; fi
if [[ " $* " == *' up '* && -n "${FAIL_BUNDLE:-}" && "$*" == *"$FAIL_BUNDLE/compose.yaml"* ]]; then exit 1; fi
MOCK
chmod +x "$sandbox/bin/docker"
# Git Bash has no flock. These tests cover deploy decisions, not kernel locks;
# Linux CI uses the real flock executable.
if ! command -v flock >/dev/null 2>&1; then
  printf '#!/usr/bin/env bash\nexit 0\n' > "$sandbox/bin/flock"
  chmod +x "$sandbox/bin/flock"
fi
export PATH="$sandbox/bin:$PATH"
export DOCKER_TEST_LOG="$sandbox/docker.log"
sha_a=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
sha_b=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb

expect_failure() {
  if "$@" > "$sandbox/result.log" 2>&1; then
    echo "Expected failure: $*" >&2
    exit 1
  fi
}

for component in frontend backend; do
  export ENGLOW_DEPLOY_ROOT="$sandbox/$component"
  mkdir -p "$ENGLOW_DEPLOY_ROOT" "$sandbox/$component-a" "$sandbox/$component-b"
  for file in web.env bff.env backend.env ai.env; do
    echo 'PLACEHOLDER=true' > "$ENGLOW_DEPLOY_ROOT/$file"
  done
  for bundle in "$sandbox/$component-a" "$sandbox/$component-b"; do
    cp "$source_dir/deploy.sh" "$bundle/deploy.sh"
    echo 'services: {}' > "$bundle/compose.yaml"
  done
  script_a="$sandbox/$component-a/deploy.sh"
  script_b="$sandbox/$component-b/deploy.sh"
  : > "$DOCKER_TEST_LOG"
  expect_failure bash "$script_a" "$component" invalid owner/repo
  [[ ! -s "$DOCKER_TEST_LOG" ]]
  expect_failure bash "$script_a" "$component" "$sha_a" 'owner/repo;echo bad'
  [[ ! -s "$DOCKER_TEST_LOG" ]]

  # A missing secret file must fail before touching Docker.
  mv "$ENGLOW_DEPLOY_ROOT/web.env" "$ENGLOW_DEPLOY_ROOT/web.saved"
  mv "$ENGLOW_DEPLOY_ROOT/backend.env" "$ENGLOW_DEPLOY_ROOT/backend.saved"
  expect_failure bash "$script_a" "$component" "$sha_a" owner/repo
  [[ ! -s "$DOCKER_TEST_LOG" ]]
  mv "$ENGLOW_DEPLOY_ROOT/web.saved" "$ENGLOW_DEPLOY_ROOT/web.env"
  mv "$ENGLOW_DEPLOY_ROOT/backend.saved" "$ENGLOW_DEPLOY_ROOT/backend.env"

  export FAIL_PULL=true
  expect_failure bash "$script_a" "$component" "$sha_a" owner/repo
  ! grep -q ' up ' "$DOCKER_TEST_LOG"
  unset FAIL_PULL
  bash "$script_a" "$component" "$sha_a" owner/repo > "$sandbox/result.log"
  [[ "$(cat "$ENGLOW_DEPLOY_ROOT/$component/current")" == "$sandbox/$component-a" ]]
  grep -q "sha-$sha_a" "$sandbox/$component-a/images.env"

  # Failed readiness restores the old manifest and leaves current unchanged.
  : > "$DOCKER_TEST_LOG"
  export FAIL_BUNDLE="$sandbox/$component-b"
  expect_failure bash "$script_b" "$component" "$sha_b" owner/repo
  grep -q "$component-a/compose.yaml up -d --wait" "$DOCKER_TEST_LOG"
  [[ "$(cat "$ENGLOW_DEPLOY_ROOT/$component/current")" == "$sandbox/$component-a" ]]
  unset FAIL_BUNDLE
  bash "$script_b" "$component" "$sha_b" owner/repo > "$sandbox/result.log"
  [[ "$(cat "$ENGLOW_DEPLOY_ROOT/$component/current")" == "$sandbox/$component-b" ]]
  [[ "$(cat "$ENGLOW_DEPLOY_ROOT/$component/previous")" == "$sandbox/$component-a" ]]
  echo "PASS: $component validation, pull failure, readiness rollback, release update"
done
