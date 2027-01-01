# Running the station on a GL-MT3000 router

An experiment: [Order Pad Station](../README.md#what-a-station-is) directly on a GL.iNet
GL-MT3000 (Beryl AX) travel router, whose 64-bit ARM processor runs it without a container. The
usual way is [Docker](../README.md#run-the-station), on any computer. A router can also just be the Wi-Fi between the tablet and a
station that runs elsewhere, and then none of this is needed.

Neither the app nor the station knows which it is. Everything special to the router is in
`server/deploy`: `build.ps1` and `openwrt/`, and `vm/` to try them on.

## Install

**Not yet done on a real router.** The scripts have run on plain OpenWrt 21.02 in a
[virtual router](#practice-on-a-virtual-router), not on GL.iNet's firmware, so treat
the first install as a test.

The router needs its stock firmware (OpenWrt based), SSH as `root` with your admin
password, and its normal router mode. Set a strong admin password: the router's
settings page is open to anyone on its Wi-Fi.

**1. Get the package,** `orderpad-station-gl-mt3000.tar.gz`. None has been published yet; once one
is, it will be on the [releases page](https://github.com/castab/madres-order-pad-android/releases).
Until then build it, which needs Go, from the repository folder:

```powershell
.\server\deploy\build.ps1
```

```powershell
cd server\dist\openwrt
```

**2. Copy it over and install,** from the folder it is in. `-O` is needed because the router has no SFTP:

```powershell
scp -O orderpad-station-gl-mt3000.tar.gz root@192.168.8.1:/tmp/
```

```powershell
ssh root@192.168.8.1 "tar -xzf /tmp/orderpad-station-gl-mt3000.tar.gz -C /tmp && sh /tmp/orderpad-station-gl-mt3000/install.sh"
```

**3. Give the printer its own network.** Connect to the router **over Wi-Fi** for
this: its LAN port stops being part of the LAN. The first command only shows what
would change.

```powershell
ssh root@192.168.8.1 "/usr/lib/orderpad/printer-network.sh"
```

```powershell
ssh root@192.168.8.1 "/usr/lib/orderpad/printer-network.sh apply"
```

```powershell
ssh root@192.168.8.1 reboot
```

Then cable the printer to the router's LAN port and power it on. It should be set
to get its address automatically (the factory setting). The router hands out only
`192.168.192.168`, which is also Epson's default address, and the station looks for
it there. For a printer somewhere else, see [Settings](#settings).

To put the LAN port back, run `printer-network.sh undo`, then reboot.

**4. Check the fence** from a computer on the router's Wi-Fi. This must fail:

```powershell
Test-NetConnection 192.168.192.168 -Port 9100
```

**5. Sign the tablet in** as the [README](../README.md#sign-tablets-in) says, at the
router's address, usually `192.168.8.1:8443`, or by the name in its [settings](#settings). The station's commands are shorter here:

| Command | Does |
| --- | --- |
| `orderpad access mint`, `cancel`, `status`, `revoke` | Sign-in codes and tablets |
| `orderpad backup /tmp/backup` | Copies the database and certificate into a new folder |
| `orderpad settings` | Shows what it runs with. To change that, see [Settings](#settings) |
| `logread -e orderpad` | The station's log: no names, orders or codes |

To update later, repeat steps 1 and 2. Orders, tablets and settings are kept.

**Back up** before a firmware upgrade or a factory reset, and copy the folder off
the router (`scp -O -r root@192.168.8.1:/tmp/backup .`). It contains the station's
private key. A firmware upgrade that keeps settings should keep the station; one
that does not, or a reset, erases it.

If an update changes the database, the station first writes a copy beside it, such as
`station-before-v2.db`. An older station refuses the upgraded database. To go back,
stop the station, put that copy in place of `station.db`, delete `station.db-wal` and
`station.db-shm`, and install the older station; orders taken since are lost.

## Settings

The station takes the same settings here as [in its container](../README.md#backend-settings).
On the router they are in `/etc/config/orderpad`, which updates leave alone:

| Setting | Holds | In the container |
| --- | --- | --- |
| `printer` | The receipt printer: an IP address or a hostname, with `:PORT` if it isn't 9100; or `sim`. As installed, `192.168.192.168` | `ORDERPAD_PRINTER` |
| `listen` | Where tablets connect, as `ADDRESS:PORT`. Empty means the router's LAN address, port 8443 | `ORDERPAD_PUBLISH` |
| `name` | The name tablets on the router's Wi-Fi find the station by. As installed, `Order station`. Empty, or missing as in settings from an earlier version, means it isn't announced | `ORDERPAD_NAME` |

For example, to use another printer:

```powershell
ssh root@192.168.8.1 "uci set orderpad.main.printer=PRINTER && uci commit orderpad && /etc/init.d/orderpad restart"
```

The data folder is always `/etc/orderpad`, so that firmware upgrades keep it.

## Practice on a virtual router

`server\deploy\vm` runs OpenWrt 21.02.7 on an emulated 64-bit ARM machine inside a
Docker container, to try the router scripts without a router. Its network is laid out
like the GL-MT3000's: the router at `192.168.8.1`, the LAN port `eth1`, the internet
port `eth2`. It is plain OpenWrt, not GL.iNet's firmware, and has no Wi-Fi or printer.

It needs Docker Desktop. The first run downloads two OpenWrt files (13 MB) to
`server\dist\openwrt-vm` and checks them, then builds an image of about 280 MB, which
downloads Alpine Linux and its QEMU too. From the repository folder:

```powershell
.\server\deploy\vm\vm.ps1
```

Build a package and install it:

```powershell
.\server\deploy\build.ps1
```

```powershell
.\server\deploy\vm\vm.ps1 install
```

There is no printer, so have the station simulate one:

```powershell
docker exec orderpad-openwrt-vm ssh router "uci set orderpad.main.printer=sim && uci commit orderpad && /etc/init.d/orderpad restart"
```

The station is then at `127.0.0.1:28443` on this computer; a tablet emulator should
reach it at `10.0.2.2:28443` (not yet tried). `ssh router` runs a command on the
virtual router, so the commands above work there too:

```powershell
docker exec orderpad-openwrt-vm ssh router "orderpad access mint -no-print"
```

For a shell on it:

```powershell
docker exec -it orderpad-openwrt-vm ssh router
```

Shut it down with the first command below; `vm.ps1` starts it again as it was. The
second throws it away, for a fresh one next time.

```powershell
docker exec orderpad-openwrt-vm ssh router poweroff
```

```powershell
docker rm -f orderpad-openwrt-vm
```
