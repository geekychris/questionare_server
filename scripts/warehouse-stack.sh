#!/usr/bin/env bash
# Start, wait for, or stop the Nessie + MinIO + Trino test stack (warehouse/test-stack).
#   scripts/warehouse-stack.sh up     start it in the background
#   scripts/warehouse-stack.sh wait   block until Trino answers a query (up to ~3 minutes)
#   scripts/warehouse-stack.sh down   stop it and delete its data
set -euo pipefail
cd "$(dirname "$0")/.."
compose=(docker compose -f warehouse/test-stack/docker-compose.yml)
case "${1:-}" in
  up)
    # random per-run MinIO credentials unless the caller already exported some
    export MINIO_ROOT_USER="${MINIO_ROOT_USER:-$(openssl rand -hex 16)}"
    export MINIO_ROOT_PASSWORD="${MINIO_ROOT_PASSWORD:-$(openssl rand -hex 16)}"
    "${compose[@]}" up -d ;;
  down)
    # placeholders only so compose can interpolate the file
    export MINIO_ROOT_USER="${MINIO_ROOT_USER:-unused}" MINIO_ROOT_PASSWORD="${MINIO_ROOT_PASSWORD:-unused}"
    "${compose[@]}" down -v ;;
  wait)
    export MINIO_ROOT_USER="${MINIO_ROOT_USER:-unused}" MINIO_ROOT_PASSWORD="${MINIO_ROOT_PASSWORD:-unused}"
    for i in $(seq 1 90); do
      if "${compose[@]}" exec -T trino trino --execute "SELECT 1" >/dev/null 2>&1; then
        echo "trino is up (jdbc:trino://localhost:18080)"; exit 0
      fi
      sleep 2
    done
    echo "trino did not come up" >&2; "${compose[@]}" logs --tail 40 >&2; exit 1 ;;
  *) echo "usage: $0 up|wait|down" >&2; exit 2 ;;
esac
