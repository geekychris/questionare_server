#!/usr/bin/env bash
# Screenshot of a respondent's personal link on a phone (the one screen of the example that needs no sign-in).
#   examples/event-feedback/screenshots.sh <personal link> [output.png]
# Get an unanswered link from POST /api/campaigns/<id>/links (for example on a second campaign for the same survey),
# because the example's own campaign has been answered in full. Needs Node 18+ and a Chromium that Playwright can install.
# The author screens (builder, campaign, tracking) need a browser session: backend/src/main/web `npm run screenshots` takes those.
set -euo pipefail
LINK="${1:?usage: screenshots.sh <personal link> [output.png]}"
OUT="${2:-$(cd "$(dirname "$0")/../.." && pwd)/docs/screenshots/example-respondent-phone.png}"
npx --yes playwright@1 screenshot --device="iPhone 13" --wait-for-timeout=1500 --full-page "$LINK" "$OUT"
echo "wrote $OUT"
