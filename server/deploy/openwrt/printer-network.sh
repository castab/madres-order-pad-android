#!/bin/sh
# Gives the printer the router's LAN port as a network of its own, so that only
# the station can reach it and no device on the Wi-Fi can. The printer's port
# 9100 and settings page accept anyone who can reach them.
#
#   printer-network.sh          show what would change
#   printer-network.sh apply    make the change (then reboot)
#   printer-network.sh undo     put the LAN port back (then reboot)
#
# Connect over Wi-Fi to run it: the LAN port stops being part of the LAN.
set -eu

PORT="${PORT:-eth1}" # the GL-MT3000's LAN port
ADDRESS=192.168.192.1
# Epson's default address. It is the only one handed out, so the printer is in
# the same place whether it asked the router or fell back to its default.
PRINTER=192.168.192.168
BACKUP=/etc/orderpad-network-backup

fail() {
	echo "$1 Nothing was changed." >&2
	exit 1
}

bridge="$(uci show network | sed -n "s/^network\.\(.*\)\.name='br-lan'\$/\1/p" | head -n 1)"
[ -n "$bridge" ] || fail "There is no br-lan bridge in /etc/config/network."

in_bridge() {
	for port in $(uci -q get "network.$bridge.ports" || true); do
		[ "$port" = "$PORT" ] && return 0
	done
	return 1
}

applied() {
	[ "$(uci -q get network.printer || true)" = interface ]
}

check() {
	applied && fail "The printer network is already set up."
	in_bridge || fail "$PORT is not in the LAN bridge."
	[ "$(uci -q get network.wan.device || true)" != "$PORT" ] || fail "$PORT is the internet port."
	case "$(uci -q get network.lan.ipaddr || true)" in
	192.168.192.*) fail "The LAN already uses 192.168.192.x." ;;
	esac
}

plan() {
	cat <<EOF
This takes $PORT out of the LAN and makes it the printer's own network:
  the router is $ADDRESS there and hands out one address, $PRINTER
  nothing is forwarded to or from it, so Wi-Fi devices cannot reach the printer
  the printer can reach nothing on the router except to get its address
Anything wired to that port loses the LAN.
EOF
}

apply() {
	check
	mkdir -p "$BACKUP"
	for file in network dhcp firewall; do
		[ -e "$BACKUP/$file" ] || cp "/etc/config/$file" "$BACKUP/$file"
	done

	was_empty="$(uci -q get "network.$bridge.bridge_empty" || true)"
	uci del_list "network.$bridge.ports=$PORT"
	# The LAN must come up for the Wi-Fi with no wired port left in it.
	uci set "network.$bridge.bridge_empty=1"
	uci set network.printer=interface
	# What undo puts back. OpenWrt ignores the option.
	uci set "network.printer.lan_bridge_empty=${was_empty:-unset}"
	uci set network.printer.proto=static
	uci set "network.printer.device=$PORT"
	uci set "network.printer.ipaddr=$ADDRESS"
	uci set network.printer.netmask=255.255.255.0

	uci set dhcp.printer=dhcp
	uci set dhcp.printer.interface=printer
	uci set "dhcp.printer.start=${PRINTER##*.}"
	uci set dhcp.printer.limit=1
	uci set dhcp.printer.leasetime=5m

	uci set firewall.printer=zone
	uci set firewall.printer.name=printer
	uci add_list firewall.printer.network=printer
	uci set firewall.printer.input=REJECT
	uci set firewall.printer.output=ACCEPT
	uci set firewall.printer.forward=REJECT
	uci set firewall.printer_dhcp=rule
	uci set firewall.printer_dhcp.name=Printer-gets-its-address
	uci set firewall.printer_dhcp.src=printer
	uci set firewall.printer_dhcp.proto=udp
	uci set firewall.printer_dhcp.dest_port=67
	uci set firewall.printer_dhcp.target=ACCEPT
	# Said outright, whatever the router's default for forwarding is.
	uci set firewall.printer_fence=rule
	uci set firewall.printer_fence.name=Nothing-reaches-the-printer
	uci set 'firewall.printer_fence.src=*'
	uci set firewall.printer_fence.dest=printer
	uci set firewall.printer_fence.proto=all
	uci set firewall.printer_fence.target=REJECT

	uci commit network
	uci commit dhcp
	uci commit firewall
	echo "Done. Plug the printer into the router's LAN port, then: reboot"
	echo "The settings from before are in $BACKUP."
}

undo() {
	applied || fail "The printer network is not set up."
	was_empty="$(uci -q get network.printer.lan_bridge_empty || true)"
	case "$was_empty" in
	unset) uci -q delete "network.$bridge.bridge_empty" || true ;;
	?*) uci set "network.$bridge.bridge_empty=$was_empty" ;;
	esac
	for section in network.printer dhcp.printer firewall.printer firewall.printer_dhcp firewall.printer_fence; do
		uci -q delete "$section" || true
	done
	in_bridge || uci add_list "network.$bridge.ports=$PORT"
	uci commit network
	uci commit dhcp
	uci commit firewall
	echo "Done. The LAN port is back in the LAN after: reboot"
}

case "${1:-}" in
"")
	check
	plan
	echo "To do it: $0 apply"
	;;
apply) apply ;;
undo) undo ;;
*)
	echo "usage: $0 [apply|undo]" >&2
	exit 2
	;;
esac
