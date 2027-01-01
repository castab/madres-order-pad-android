#!/bin/sh
# Tries install.sh for real, with the simulated printer: installs, updates and removes the
# station, AND DELETES ITS DATA. Only for a computer that is thrown away afterwards, such as
# GitHub's. As root, with CI=true, curl and python3:
#
#   test.sh FIRST SECOND VERSION
#
# Both are folders that build.sh made: FIRST of version 0.0.1, and SECOND of VERSION.
set -eu
[ "${CI:-}" = true ] || {
	echo "This installs a station and deletes its data. Set CI=true on a computer that may lose it." >&2
	exit 1
}
first="$(cd "$1" && pwd)"
second="$(cd "$2" && pwd)"
version="$3"
data=/var/lib/orderpad-station
settings=/etc/orderpad-station
for path in "$data" "$settings" /usr/local/bin/orderpad-station; do
	[ ! -e "$path" ] || {
		echo "A station is already installed here ($path)." >&2
		exit 1
	}
done

work="$(mktemp -d)"
server=''
finish() {
	code=$?
	[ -z "$server" ] || kill "$server" 2>/dev/null || true
	if [ "$code" != 0 ]; then
		echo "The station's log:"
		journalctl -u orderpad-station -n 40 --no-pager || true
	fi
	rm -rf "$work"
}
trap finish EXIT

step() { printf '\n== %s\n' "$*"; }
fail() {
	echo "FAILED: $*" >&2
	exit 1
}
# refuses WORDS COMMAND...: the command must fail, and say the words.
refuses() {
	words="$1"
	shift
	if "$@" >"$work/said" 2>&1; then
		cat "$work/said"
		fail "this should have been refused: $*"
	fi
	grep -qF "$words" "$work/said" || {
		cat "$work/said"
		fail "it should have said: $words"
	}
	echo "refused: $words"
}
# shows WORDS COMMAND...: the command must succeed, and say the words.
shows() {
	words="$1"
	shift
	"$@" >"$work/said" 2>&1 || {
		cat "$work/said"
		fail "$*"
	}
	grep -qF "$words" "$work/said" || {
		cat "$work/said"
		fail "it should have said: $words"
	}
	echo "said: $words"
}
check() { orderpad-station access status | sed -n 's/^Station check: //p'; }
# Nobody is at the terminal.
alone() { setsid "$@" </dev/null; }
nothing_installed() {
	for path in "$data" "$settings" /usr/local/bin/orderpad-station /etc/systemd/system/orderpad-station.service; do
		[ ! -e "$path" ] || fail "$path was left"
	done
}

(cd "$first" && exec python3 -m http.server --bind 127.0.0.1 8765 >/dev/null 2>&1) &
server=$!
export ORDERPAD_STATION_DOWNLOADS=http://127.0.0.1:8765
tries=0
until curl -fs "$ORDERPAD_STATION_DOWNLOADS/SHA256SUMS" >/dev/null; do
	tries=$((tries + 1))
	[ "$tries" -lt 50 ] || fail "the downloads aren't served"
	sleep 0.2
done

step "It refuses, and changes nothing"
refuses "Name the printer with --printer" alone sh "$first/install.sh"
refuses "isn't an IP address or a hostname" sh "$first/install.sh" --printer a/b
# Through a pipe, as that user may not be able to open the file.
refuses "as root" setpriv --reuid=65534 --regid=65534 --clear-groups sh -s -- --printer sim <"$first/install.sh"
mkdir "$work/bad"
cp "$first"/*.tar.gz "$work/bad/"
sed 's/^................/0000000000000000/' "$first/SHA256SUMS" >"$work/bad/SHA256SUMS"
refuses "isn't what was published" env ORDERPAD_STATION_DOWNLOADS="file://$work/bad" sh "$first/install.sh" --printer sim
touch /etc/openwrt_release
refuses "router package" sh "$first/install.sh" --printer sim
rm /etc/openwrt_release
nothing_installed

step "It installs through a pipe from a web address"
curl -fsSL "$ORDERPAD_STATION_DOWNLOADS/install.sh" | sh -s -- --printer sim --name 'Test kitchen'
shows 0.0.1 orderpad-station version
shows 'Test kitchen' orderpad-station settings
[ "$(systemctl is-enabled orderpad-station)" = enabled ] || fail "it won't start with the computer"
[ "$(systemctl show -P User orderpad-station)" = orderpad-station ] || fail "it has the wrong account"
shows '"ok":true' curl -fsk https://127.0.0.1:8443/v1/health
station="$(check)"
[ -n "$station" ] || fail "it has no station check"

step "Other people are kept out"
refuses "run this with sudo" setpriv --reuid=65534 --regid=65534 --clear-groups orderpad-station access status
refuses "Permission denied" setpriv --reuid=65534 --regid=65534 --clear-groups cat "$data/key.pem"

step "Codes, a backup and settings"
orderpad-station access mint >/dev/null || fail "no sign-in code"
orderpad-station backup "$work/copy" >/dev/null || fail "no backup"
for file in station.db cert.pem key.pem; do
	[ -s "$work/copy/$file" ] || fail "the backup has no $file"
done
shows "running with it" orderpad-station settings printer printer.example
shows "printer.example:9100" orderpad-station settings
refuses "isn't an IP address or a hostname" orderpad-station settings printer 'x y'

step "It comes back after a crash"
systemctl kill -s KILL orderpad-station
tries=0
until [ "$(systemctl show -P NRestarts orderpad-station)" -ge 1 ] && orderpad-station access status >/dev/null 2>&1; do
	tries=$((tries + 1))
	[ "$tries" -lt 60 ] || fail "it stayed down"
	sleep 0.5
done

step "An update, without internet, keeps the station and its settings"
case "$(uname -m)" in
x86_64) arch=amd64 ;;
*) arch=arm64 ;;
esac
tar -xzf "$second/orderpad-station-linux-$arch.tar.gz" -C "$work"
"$work/orderpad-station-linux-$arch/install.sh" >/dev/null
shows "$version" orderpad-station version
shows "printer.example:9100" orderpad-station settings
[ "$(check)" = "$station" ] || fail "it became another station"

step "Removing it keeps the orders"
shows "still in $data" sh "$second/install.sh" --uninstall
[ ! -e /usr/local/bin/orderpad-station ] || fail "the program was left"
[ -s "$data/station.db" ] || fail "the orders are gone"
"$work/orderpad-station-linux-$arch/install.sh" >/dev/null
[ "$(check)" = "$station" ] || fail "it came back as another station"

step "A backup moves it to another computer"
sh "$second/install.sh" --purge --yes >/dev/null
"$work/orderpad-station-linux-$arch/install.sh" --printer sim >/dev/null
[ "$(check)" != "$station" ] || fail "the key wasn't deleted"
# As docs/STATION.md says to.
systemctl stop orderpad-station
install -o orderpad-station -g orderpad-station -m 600 "$work"/copy/* "$data/"
systemctl start orderpad-station
tries=0
until [ "$(check 2>/dev/null)" = "$station" ]; do
	tries=$((tries + 1))
	[ "$tries" -lt 60 ] || fail "it isn't the station that was backed up"
	sleep 0.5
done
echo "it is the same station"

step "Deleting the orders has to be asked for"
refuses "Add --yes" alone sh "$second/install.sh" --purge
[ "$(check)" = "$station" ] || fail "something was deleted"
sh "$second/install.sh" --purge --yes
nothing_installed
if id orderpad-station >/dev/null 2>&1; then fail "its account was left"; fi

printf '\nAll passed.\n'
