#!/usr/bin/env bash
# Loads the demo data (200 sample response events + their campaigns and recipients) into the warehouse through the
# real sink, then runs the example queries. Needs Docker and the local stack:
#   export MINIO_ROOT_USER=$(openssl rand -hex 16) MINIO_ROOT_PASSWORD=$(openssl rand -hex 16) WAREHOUSE_PSEUDONYM_SALT=$(openssl rand -hex 32)
#   docker compose -f docker-compose.yml -f docker-compose.warehouse.yml up -d --build      # app + MinIO + Nessie + Trino
#   docs/examples/warehouse/seed.sh
# The labeling example data (docs/examples/labeling) can be queried the same way once loaded: queries/free-text-for-labeling.sql.
set -euo pipefail
cd "$(dirname "$0")/../../.."
here=docs/examples/warehouse
compose=(docker compose -f docker-compose.yml -f docker-compose.warehouse.yml)

python3 "$here/generate-seed.py"

echo "== 1. events -> outbox -> sink (creates the Iceberg tables on the first pass)"
"${compose[@]}" run --rm --no-deps -v "$PWD/$here:/seed:ro" backend --seed-events=/seed/seed-events.jsonl --seed-exit

echo "== 2. demo dimension rows (campaigns, recipients)"
"${compose[@]}" exec -T trino trino < "$here/seed-dimensions.sql"

for q in response-rate-by-campaign nps-by-segment free-text-for-labeling; do
  echo "== $q"
  "${compose[@]}" exec -T trino trino --output-format ALIGNED < "$here/queries/$q.sql" | head -20
done
