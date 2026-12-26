#!/bin/sh
# Boots OpenWrt as a stand-in for the router. Its three network ports: eth0 reaches this
# container, eth1 has the name of the GL-MT3000's LAN port, eth2 is the internet port.
# The router inside can't reach anything outside (restrict=on).
set -eu
cd /vm
[ -p console.in ] || mkfifo console.in console.out

# boot NETWORK: runs the machine, taking over the shell that calls it. NETWORK is the
# first three parts of the router's LAN address.
boot() {
	exec qemu-system-aarch64 -M virt -cpu cortex-a53 -smp 2 -m 512 -display none -monitor none \
		-serial pipe:console \
		-kernel Image -append "root=/dev/vda rootwait" \
		-drive file=disk.img,format=raw,if=none,id=disk -device virtio-blk-device,drive=disk \
		-netdev "user,id=eth0,net=$1.0/24,host=$1.2,restrict=on,hostfwd=tcp:127.0.0.1:2222-$1.1:22,hostfwd=tcp:127.0.0.1:18443-$1.1:8443" \
		-device virtio-net-pci,netdev=eth0,romfile= \
		-netdev hubport,id=eth1,hubid=1 -device virtio-net-pci,netdev=eth1,romfile= \
		-netdev user,id=eth2,net=10.9.2.0/24,restrict=on -device virtio-net-pci,netdev=eth2,romfile=
}

# The first start makes the disk and lays the network out like the GL-MT3000's: its
# address, the LAN port in the LAN, the internet on a third port. That takes a boot at
# OpenWrt's own address. A first start that was cut short begins again.
if [ ! -f ready ]; then
	# OpenWrt's images carry data after the gzip stream, which gunzip complains about.
	gunzip -c rootfs.img.gz >disk.img 2>/dev/null || [ -s disk.img ]
	cat console.out >>console.log &
	boot 192.168.1 &
	machine=$!
	tries=0
	until ssh router true >/dev/null 2>&1; do
		tries=$((tries + 1))
		if [ "$tries" -ge 90 ]; then
			echo "OpenWrt did not come up; see /vm/console.log" >&2
			exit 1
		fi
		sleep 2
	done
	ssh router 'uci set network.lan.ipaddr=192.168.8.1 &&
		uci add_list network.@device[0].ports=eth1 &&
		uci set network.wan.device=eth2 &&
		uci set network.wan6.device=eth2 &&
		uci commit network'
	ssh router poweroff || true
	wait "$machine"
	touch ready
fi

cat console.out >>console.log &
# QEMU shows the router the caller's own address, and it answers addresses off its LAN
# through the internet port. Relaying through loopback makes every caller look local.
nc -lk -p 8443 -e nc 127.0.0.1 18443 &
boot 192.168.8
