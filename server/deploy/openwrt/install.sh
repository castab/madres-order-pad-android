#!/bin/sh
# Installs or updates the station from the folder this script is in.
# It does not touch the router's network; see printer-network.sh for that.
set -eu
cd "$(dirname "$0")"

if [ "$(uname -m)" != aarch64 ]; then
	echo "This build is for the GL-MT3000 (aarch64), not $(uname -m)." >&2
	exit 1
fi
if [ ! -f /etc/openwrt_release ]; then
	echo "This is not OpenWrt." >&2
	exit 1
fi

if [ -x /etc/init.d/orderpad ]; then
	/etc/init.d/orderpad stop
fi

mkdir -p /usr/lib/orderpad /etc/orderpad
chmod 700 /etc/orderpad

# Copy beside, then rename, so a program still running can be replaced.
put() {
	cp "$1" "$2.new" && chmod 755 "$2.new" && mv "$2.new" "$2" || {
		rm -f "$2.new"
		return 1
	}
}
put orderpadd /usr/lib/orderpad/orderpadd
put printer-network.sh /usr/lib/orderpad/printer-network.sh
put orderpad.sh /usr/bin/orderpad
put orderpad.init /etc/init.d/orderpad
# Settings already on the router are kept.
[ -f /etc/config/orderpad ] || cp orderpad.config /etc/config/orderpad

/etc/init.d/orderpad enable

# The tablet app, if the package has one; otherwise the one already here stays. The
# station runs without it, so a failed copy must not stop the install. It is large, so
# firmware upgrades don't keep it: run this script again after one.
if [ -f app.apk ]; then
	mkdir -p /usr/lib/orderpad-app
	if ! { put app.apk /usr/lib/orderpad-app/app.apk && put app.json /usr/lib/orderpad-app/app.json; }; then
		echo "The tablet app couldn't be copied, so tablets won't be offered it." >&2
	fi
fi

# What a firmware upgrade that keeps settings must carry over. /etc/config,
# where the settings are, is carried anyway.
for path in /etc/orderpad /usr/lib/orderpad /usr/bin/orderpad /etc/init.d/orderpad \
	/etc/rc.d/S95orderpad /etc/rc.d/K10orderpad /etc/orderpad-network-backup; do
	grep -qxF "$path" /etc/sysupgrade.conf 2>/dev/null || echo "$path" >>/etc/sysupgrade.conf
done

/etc/init.d/orderpad start

tries=0
until /usr/bin/orderpad access status 2>/dev/null; do
	tries=$((tries + 1))
	if [ "$tries" -ge 30 ]; then
		echo "Installed, but the station did not start. See: logread -e orderpad" >&2
		exit 1
	fi
	sleep 1
done
echo "Installed version $(/usr/bin/orderpad version). To pair a tablet: orderpad access mint"
