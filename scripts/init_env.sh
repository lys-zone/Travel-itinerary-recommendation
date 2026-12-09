#!/usr/bin/env sh
# Generate .env with random secrets for Docker deployment.
# Usage: sh scripts/init_env.sh
#        sh scripts/init_env.sh --force
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
TEMPLATE="$ROOT/.env.example"
TARGET="$ROOT/.env"
TMP="$TARGET.tmp"

if [ ! -f "$TEMPLATE" ]; then
  echo ".env.example is missing." >&2
  exit 1
fi
if [ -f "$TARGET" ] && [ "${1:-}" != "--force" ]; then
  echo ".env already exists. Use --force to overwrite it." >&2
  exit 1
fi

random_secret() {
  LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c "$1"
}

mysql_pwd=$(random_secret 24)
redis_pwd=$(random_secret 24)
rabbit_pwd=$(random_secret 24)
jwt_secret=$(random_secret 48)

sed -e "s|^MYSQL_ROOT_PASSWORD=.*|MYSQL_ROOT_PASSWORD=${mysql_pwd}|" \
    -e "s|^REDIS_PASSWORD=.*|REDIS_PASSWORD=${redis_pwd}|" \
    -e "s|^RABBITMQ_PASSWORD=.*|RABBITMQ_PASSWORD=${rabbit_pwd}|" \
    -e "s|^JWT_SECRET=.*|JWT_SECRET=${jwt_secret}|" \
    "$TEMPLATE" > "$TMP"
mv "$TMP" "$TARGET"
chmod 600 "$TARGET" 2>/dev/null || true

echo ".env created:"
echo "  MYSQL_ROOT_PASSWORD=${mysql_pwd}"
echo "  REDIS_PASSWORD=${redis_pwd}"
echo "  RABBITMQ_PASSWORD=${rabbit_pwd}"
echo "  JWT_SECRET=${jwt_secret}"
echo "Next: docker compose up -d --build"
