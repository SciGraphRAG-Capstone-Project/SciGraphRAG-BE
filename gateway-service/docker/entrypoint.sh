#!/bin/sh
set -eu

if [ -n "${GATEWAY_JWT_PUBLIC_KEY:-}" ]; then
  umask 077
  printf '%s\n' "$GATEWAY_JWT_PUBLIC_KEY" > /tmp/scigraphrag-gateway-public-key.pem
  export GATEWAY_JWT_PUBLIC_KEY_FILE=file:/tmp/scigraphrag-gateway-public-key.pem
fi

exec java -XX:MaxRAMPercentage=75 -jar /app/app.jar
