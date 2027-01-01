#!/bin/sh
# Installs, updates or removes Order Pad Station on Linux with systemd.
#
#   curl -fsSL https://github.com/castab/madres-order-pad-android/releases/latest/download/install.sh | sudo sh
#
# or, without internet, from the unpacked archive: sudo ./install.sh
# With options, after a pipe: ... | sudo sh -s -- --printer 192.168.1.50 --name Kitchen
set -eu

usage='Usage: install.sh [OPTIONS]
  --printer ADDRESS  the receipt printer, an IP address or a hostname, or sim to print nothing
  --name NAME        the name that tablets on the same network find the station by
  --version X.Y.Z    the version to download, rather than the latest
  --uninstall        remove the station, and keep its orders, settings and key
  --purge            remove the station with its orders, settings and key
  --yes              do not ask before --purge
Run it again to update. Settings and orders are kept.'

releases=https://github.com/castab/madres-order-pad-android/releases
program=/usr/local/bin/orderpad-station
unit=/etc/systemd/system/orderpad-station.service
settings=/etc/orderpad-station
data=/var/lib/orderpad-station
account=orderpad-station
work=

say() { printf '%s\n' "$*"; }
fail() {
	printf '%s\n' "$*" >&2
	exit 1
}

# ask QUESTION: reads an answer from the person, even when this script comes through a pipe.
ask() {
	# In a shell of its own, which a terminal that can't be opened would end.
	(: </dev/tty) 2>/dev/null || return 1
	printf '%s' "$1" >/dev/tty
	IFS= read -r answer </dev/tty || return 1
}

check_system() {
	if [ -f /etc/openwrt_release ]; then
		fail "This is OpenWrt, which needs the router package instead: $releases (orderpad-station-gl-mt3000.tar.gz). Nothing was changed."
	fi
	[ "$(uname -s)" = Linux ] || fail "This is for Linux."
	[ -d /run/systemd/system ] || fail "This needs a system that runs systemd. Order Pad Station for Docker runs anywhere else."
	[ "$(id -u)" = 0 ] || fail "Run this as root, such as with sudo."
}

# download ARCH: fetches and checks the archive, then goes on with the script inside it.
download() {
	command -v curl >/dev/null || fail "This needs curl. Install it, or download the archive by hand: $releases"
	archive="orderpad-station-linux-$1.tar.gz"
	from="$releases/latest/download"
	[ -z "$version" ] || from="$releases/download/station-v$version"
	# For trying this script against files that aren't published.
	from="${ORDERPAD_STATION_DOWNLOADS:-$from}"
	work="$(mktemp -d)"
	trap 'rm -rf "$work"' EXIT
	say "Downloading $archive"
	curl -fsSL -o "$work/$archive" "$from/$archive" || fail "The download failed: $from/$archive"
	curl -fsSL -o "$work/SHA256SUMS" "$from/SHA256SUMS" || fail "The download failed: $from/SHA256SUMS"
	(cd "$work" && grep " [ *]\{0,1\}$archive\$" SHA256SUMS >expected && sha256sum -c expected >/dev/null 2>&1) ||
		fail "The download isn't what was published. Nothing was changed."
	tar -xzf "$work/$archive" -C "$work"
}

# Copy beside, then rename, so a program still running can be replaced.
put() {
	cp "$1" "$3.new"
	chmod "$2" "$3.new"
	chown 0:0 "$3.new"
	mv -f "$3.new" "$3"
}

install_station() {
	case "$(uname -m)" in
	x86_64 | amd64) arch=amd64 ;;
	aarch64 | arm64) arch=arm64 ;;
	*) fail "There is no build for this processor ($(uname -m)), only for 64-bit Intel, AMD and ARM." ;;
	esac

	# In an unpacked archive, the program is beside this script.
	files=
	case "$0" in
	*/install.sh | install.sh)
		here="$(cd "$(dirname "$0")" && pwd)"
		[ ! -f "$here/orderpad-station" ] || files="$here"
		;;
	esac
	if [ -z "$files" ]; then
		download "$arch"
		files="$work/orderpad-station-linux-$arch"
	elif [ -n "$version" ]; then
		fail "--version is for downloading. This archive holds one version only."
	fi
	new="$files/orderpad-station"
	chmod 755 "$new" 2>/dev/null || true
	"$new" version >/dev/null 2>&1 || fail "The program in $files doesn't run on this computer."

	# Ask and check everything before changing anything.
	known=
	if [ -f "$settings/station.conf" ]; then
		known="$(sed -n 's/^[[:space:]]*ORDERPAD_PRINTER[[:space:]]*=[[:space:]]*//p' "$settings/station.conf" | tail -n 1 | tr -d '[:space:]')"
	fi
	if [ -z "$printer" ] && [ -z "$known" ]; then
		while :; do
			ask "The receipt printer's IP address or hostname, or sim to print nothing: " ||
				fail "Name the printer with --printer ADDRESS, or --printer sim to print nothing."
			printer="$answer"
			[ -z "$printer" ] || ! "$new" service check -printer "$printer" || break
		done
		if [ -z "$name_given" ] && ask "The station's name, which tablets show when they join [Order Pad Station]: "; then
			name="${answer:-Order Pad Station}"
			name_given=yes
		fi
	fi
	[ -z "$printer" ] || "$new" service check -printer "$printer" || fail "Nothing was changed."
	[ -z "$name_given" ] || "$new" service check -name "$name" || fail "Nothing was changed."

	if ! id "$account" >/dev/null 2>&1; then
		useradd --system --user-group --no-create-home --home-dir "$data" --shell /usr/sbin/nologin "$account"
	fi
	mkdir -p "$settings" "$(dirname "$program")"
	chmod 755 "$settings"
	[ -f "$settings/station.conf" ] || put "$files/station.conf" 644 "$settings/station.conf"
	put "$new" 755 "$program"
	put "$files/orderpad-station.service" 644 "$unit"
	[ -z "$printer" ] || "$program" settings -no-restart printer "$printer" >/dev/null
	[ -z "$name_given" ] || "$program" settings -no-restart name "$name" >/dev/null

	systemctl daemon-reload
	systemctl enable --quiet orderpad-station
	say "Starting the station..."
	systemctl restart orderpad-station
	tries=0
	until "$program" access status >/dev/null 2>&1; do
		tries=$((tries + 1))
		if [ "$tries" -ge 60 ]; then
			journalctl -u orderpad-station -n 10 --no-pager >&2 || true
			fail "Installed, but the station did not start. See: journalctl -u orderpad-station"
		fi
		sleep 1
	done

	say
	say "Order Pad Station $("$program" version) is running, and starts with this computer."
	"$program" settings
	say
	say "To let a tablet join:   sudo orderpad-station access mint -no-print"
	say "For everything else:    sudo orderpad-station menu"
	firewall_hint
}

# Only says what to do: this computer's firewall is its owner's business.
firewall_hint() {
	if command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q '^Status: active'; then
		say
		say "A firewall is on. To let tablets through, and find the station by name:"
		say "  sudo ufw allow 8443/tcp"
		say "  sudo ufw allow 5353/udp"
	elif command -v firewall-cmd >/dev/null && firewall-cmd --state >/dev/null 2>&1; then
		say
		say "A firewall is on. To let tablets through, and find the station by name:"
		say "  sudo firewall-cmd --permanent --add-port=8443/tcp --add-service=mdns"
		say "  sudo firewall-cmd --reload"
	fi
}

remove_station() {
	if [ -n "$purge" ] && [ -z "$yes" ] && { [ -d "$data" ] || [ -d "$settings" ]; }; then
		ask "This deletes every order, the settings and the station's key for good. Type delete to go on: " ||
			fail "Nobody is here to ask. Add --yes to delete the orders, settings and key."
		[ "$answer" = delete ] || fail "Nothing was changed."
	fi
	if [ -f "$unit" ]; then
		# A print that has started may finish first.
		systemctl disable --now --quiet orderpad-station || fail "The station could not be stopped."
		rm -f "$unit"
		systemctl daemon-reload
		systemctl reset-failed orderpad-station 2>/dev/null || true
	fi
	rm -f "$program"
	if [ -n "$purge" ]; then
		rm -rf "$data" "$settings"
		if id "$account" >/dev/null 2>&1; then
			userdel "$account"
		fi
		say "Order Pad Station is removed, with its orders, settings and key."
	elif [ ! -d "$data" ] && [ ! -d "$settings" ]; then
		say "Order Pad Station isn't on this computer."
	else
		say "Order Pad Station is removed. Its orders and key are still in $data,"
		say "and its settings in $settings. To delete them too, use --purge."
	fi
}

# In a function, so that a script that arrived only in part does nothing.
main() {
	printer='' name='' name_given='' version='' uninstall='' purge='' yes=''
	while [ $# -gt 0 ]; do
		case "$1" in
		--printer | --name | --version)
			[ $# -ge 2 ] || fail "$usage"
			case "$1" in
			--printer) printer="$2" ;;
			--name) name="$2" name_given=yes ;;
			--version) version="${2#station-v}" ;;
			esac
			shift
			;;
		--uninstall) uninstall=yes ;;
		--purge) uninstall=yes purge=yes ;;
		--yes) yes=yes ;;
		-h | --help)
			say "$usage"
			exit 0
			;;
		*) fail "$usage" ;;
		esac
		shift
	done
	# Settings in the caller's environment are not the service's.
	unset ORDERPAD_PRINTER ORDERPAD_NAME ORDERPAD_LISTEN ORDERPAD_DATA
	check_system
	if [ -n "$uninstall" ]; then
		remove_station
	else
		install_station
	fi
}

main "$@"
