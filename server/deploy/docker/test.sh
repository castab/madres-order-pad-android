#!/bin/sh
# Starts ghcr.io/castab/orderpad-station:VERSION, built or downloaded before, the way
# compose.yaml does, with the simulated printer. It uses a project and a volume of its own,
# and removes only those: a station already on this computer isn't touched.
#
#   test.sh VERSION
set -eu
version="$1"
server="$(cd "$(dirname "$0")/../.." && pwd)"
work="$(mktemp -d)"
# Away from server/, so that a real .env isn't read.
cp "$server/compose.yaml" "$work/"
cd "$work"
export ORDERPAD_VERSION="$version" ORDERPAD_PRINTER=sim ORDERPAD_PUBLISH=127.0.0.1:18443
compose() { docker compose -p orderpad-image-test "$@"; }
finish() {
	code=$?
	[ "$code" = 0 ] || compose logs --tail 40 || true
	compose down -v --timeout 10 >/dev/null 2>&1 || true
	cd / && rm -rf "$work"
}
trap finish EXIT
fail() {
	echo "FAILED: $*" >&2
	exit 1
}
station() { compose exec -T station orderpad-station "$@"; }
check() { station access status | sed -n 's/^Station check: //p'; }

if ORDERPAD_PRINTER='' compose config >/dev/null 2>&1; then fail "it has to ask for a printer"; fi
# Waits until the station says that it is healthy.
compose up -d --wait --wait-timeout 90
[ "$(station version)" = "$version" ] || fail "it is another version"
curl -fsk https://127.0.0.1:18443/v1/health | grep -qF '"ok":true' || fail "it doesn't answer"
station access mint -no-print >/dev/null || fail "no sign-in code"
first="$(check)"
[ -n "$first" ] || fail "it has no station check"
compose up -d --wait --wait-timeout 90 --force-recreate
[ "$(check)" = "$first" ] || fail "a new container became another station"
echo "The image works."
