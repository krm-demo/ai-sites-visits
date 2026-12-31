#!/usr/bin/env bash
# Registers a site (or updates it): its page views start counting within 5 minutes, no redeploy.
#
#   scripts/add-site.sh <site-id> <time-zone> <origin> [<origin>...]
#
# Examples:
#   scripts/add-site.sh krm-demo.org America/New_York https://krm-demo.org
#   scripts/add-site.sh facade-service-pro.com Europe/Madrid https://facade-service-pro.com https://www.facade-service-pro.com
#
# <time-zone> decides where the site's "day" starts (IANA name). Only pages served from the listed origins
# are counted; GitHub Pages previews and local files are not, unless they are registered as a site of their own.
#
# Environment, both optional:
#   LEAST=1      show reading times from this number of readers on (10 without it)
#   REFRESH=60   count the public reading times anew after this many seconds (3600 without it)
set -euo pipefail

SITE="${1:?usage: scripts/add-site.sh <site-id> <time-zone> <origin>...}"
ZONE="${2:?time zone, e.g. Europe/Madrid}"
shift 2
[ $# -gt 0 ] || { echo "at least one origin, e.g. https://$SITE" >&2; exit 1; }
TABLE="${TABLE:-sites-visits}"

ORIGINS=$(printf '"%s",' "$@")
EXTRA=""
[ -z "${LEAST:-}" ] || EXTRA+=",\"least\":{\"N\":\"$LEAST\"}"
[ -z "${REFRESH:-}" ] || EXTRA+=",\"refresh\":{\"N\":\"$REFRESH\"}"
ITEM=$(printf '{"pk":{"S":"SITE"},"sk":{"S":"%s"},"zone":{"S":"%s"},"origins":{"SS":[%s]}%s}' \
  "$SITE" "$ZONE" "${ORIGINS%,}" "$EXTRA")

aws dynamodb put-item --region us-east-1 --table-name "$TABLE" --item "$ITEM"
echo "registered $SITE ($ZONE): $*"
