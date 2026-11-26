#!/usr/bin/env bash
set -Eeuo pipefail

branch="main"
skip_update=false
no_cache=false

usage() {
  cat <<'EOF'
Usage: ./scripts/docker-local.sh [--branch NAME] [--skip-update] [--no-cache]

Fetches the selected branch, rebuilds the backend image, and starts the local
backend and PostgreSQL containers. Local changes block updates unless
--skip-update is supplied.
EOF
}

while (($# > 0)); do
  case "$1" in
    --branch)
      [[ $# -ge 2 ]] || { echo "--branch requires a value" >&2; exit 2; }
      branch="$2"
      shift 2
      ;;
    --skip-update)
      skip_update=true
      shift
      ;;
    --no-cache)
      no_cache=true
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
compose_file="$repo_root/docker-compose.local.yml"
env_file="$repo_root/.env.docker.local"

command -v git >/dev/null 2>&1 || { echo "git is required" >&2; exit 1; }
command -v docker >/dev/null 2>&1 || { echo "docker is required" >&2; exit 1; }
docker info >/dev/null
docker compose version >/dev/null

if [[ "$skip_update" == false ]]; then
  if [[ -n "$(git -C "$repo_root" status --porcelain --untracked-files=normal)" ]]; then
    echo "The working tree has local changes. Commit/stash them, or rerun with --skip-update." >&2
    exit 1
  fi

  git -C "$repo_root" fetch origin "$branch"
  current_branch="$(git -C "$repo_root" branch --show-current)"
  if [[ "$current_branch" != "$branch" ]]; then
    if git -C "$repo_root" show-ref --verify --quiet "refs/heads/$branch"; then
      git -C "$repo_root" switch "$branch"
    else
      git -C "$repo_root" switch --create "$branch" --track "origin/$branch"
    fi
  fi
  git -C "$repo_root" pull --ff-only origin "$branch"
fi

if [[ ! -f "$env_file" ]]; then
  umask 077
  jwt_secret="$(dd if=/dev/urandom bs=48 count=1 2>/dev/null | base64 | tr -d '\r\n')"
  database_password="$(dd if=/dev/urandom bs=24 count=1 2>/dev/null | od -An -tx1 | tr -d ' \r\n')"
  {
    printf '%s\n' "POSTGRES_DB=skilled_services"
    printf '%s\n' "POSTGRES_USER=skilled_services"
    printf '%s\n' "POSTGRES_PASSWORD=$database_password"
    printf '%s\n' "JWT_SECRET_BASE64=$jwt_secret"
    printf '%s\n' "BACKEND_PORT=8082"
    printf '%s\n' "CORS_ALLOWED_ORIGINS=http://localhost:3000,http://localhost:5173,http://localhost:8081"
    printf '%s\n' "GOOGLE_ALLOWED_CLIENT_IDS="
  } > "$env_file"
  echo "Created private local configuration at .env.docker.local"
fi

if ! grep -q '^MESSAGE_ENCRYPTION_KEY_BASE64=' "$env_file"; then
  umask 077
  message_key="$(dd if=/dev/urandom bs=32 count=1 2>/dev/null | base64 | tr -d '\r\n')"
  printf '\n%s\n' "MESSAGE_ENCRYPTION_KEY_BASE64=$message_key" >> "$env_file"
fi

compose=(docker compose --file "$compose_file" --env-file "$env_file")
"${compose[@]}" config --quiet

if [[ "$no_cache" == true ]]; then
  "${compose[@]}" build --no-cache backend
  "${compose[@]}" up --detach --remove-orphans --wait --wait-timeout 180
else
  "${compose[@]}" up --detach --build --remove-orphans --wait --wait-timeout 180
fi

"${compose[@]}" ps
backend_port="$(awk -F= '$1 == "BACKEND_PORT" { print $2; exit }' "$env_file")"
backend_port="${backend_port:-8082}"
echo "Backend is ready: http://localhost:$backend_port"
echo "Swagger UI: http://localhost:$backend_port/swagger-ui.html"
