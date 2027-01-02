# Set up and maintain a station

One station saves all the orders for an event, assigns numbers and runs the printer.
Choose where to keep those orders before taking the first one.

[Choose one](#choose-one) · [Pair devices](#sign-devices-in) · [Network](#the-network) · [Update](#update) · [Back up](#back-up) · [Move](#move-it-to-another-computer) · [Remove](#remove)

## Choose one

| Where to run it | When to choose it | Printer |
| --- | --- | --- |
| [Station on an Android device](#station-on-an-android-device) | Start here for one device, or let others join while the host stays powered on. | Epson TM-T88V over USB or Ethernet. Star TSP143IIIU over USB with [limited testing](../README.md#a-star-tsp143iiiu). |
| [Order Pad Station on Windows](#windows) | A dedicated PC running 64-bit Windows 10 (1809 or newer) or 11. | Network Epson TM-T88V |
| [Order Pad Station on Linux](#linux) | A systemd host with a 64-bit Intel, AMD or ARM processor. | Network Epson TM-T88V |
| [Order Pad Station in Docker](#docker) | A host that already runs Docker with Compose. | Network Epson TM-T88V |

The standalone options keep records on a computer and let individual Android
devices come and go. The [GL-MT3000 router](#the-gl-mt3000-router) is experimental.
See [test coverage](VERIFICATION.md#standalone-order-pad-station) before choosing hardware.

**Switching stations does not move orders.** An Android host keeps its own records
when it joins a different station. They become visible again when it returns to
standalone use. To relocate an existing computer station and keep its identity,
[move it using a backup](#move-it-to-another-computer).

## Station on an Android device

[Install Madres Order Pad](../README.md#install-and-update-the-app). A new installation
starts with its own station. An update keeps the existing station selection.

Choose **Order tools → Printer**. You can build an order before selecting a
printer. Printing and numbering start only after you choose one.

| Connected by | Needs |
| --- | --- |
| **USB cable** | A USB-C (OTG) adapter, and the Epson with its [USB port on](../README.md#set-up-the-printer), or a [Star TSP143IIIU](../README.md#a-star-tsp143iiiu). Android asks once whether the app may use the printer. The Tab S6 Lite has one port, so to charge it meanwhile, use a hub that also charges |
| **Network** | The printer's IP address, on the network the device is on |
| **Simulated** | Nothing. It is for practice: nothing comes out on paper |

![The first start: an empty order, with a note that no printer is chosen yet](screenshots/16-first-start.png)

### Let other devices join

Connect both devices to the same local Wi-Fi or to one device's hotspot.

1. On the host, open **Order tools → Other devices → Let a device join**.
2. On the second device, open **Order tools → Join another station**.
3. Select the host by name and enter the code shown on its screen. Each code
   admits one device and expires after five minutes. Repeat for each additional device.

![Order tools with a code to join, and one device that has](screenshots/17-let-a-device-join.png)

If the host is missing from the list, use **Enter an address instead**. Enter the
address shown beneath the code. The code includes the station check, so leave
**Station check** empty.

Keep the host powered on and within Wi-Fi range. A notification indicates that
it is serving other devices. If the host goes offline, each device keeps its draft
and waits. Devices can rediscover the host if its address changes.

**The host stores the only copy of its orders.** Android stations have no backup
or automatic failover. Uninstalling the app or losing the device loses those orders.

To return a client to its own station, resolve any pending print, choose
**Sign out of this station**, then **Use this device by itself**.

## Order Pad Station

Keep the computer powered on and awake throughout service. It needs access to the
[network printer](../README.md#set-up-the-printer), and Android devices need access
to the computer. Use the address on the Epson status sheet, or enter `sim` to practice
without printing.

**Check availability first.** Use the [station releases](https://github.com/castab/madres-order-pad-android/releases)
for packaged downloads. If the files are unavailable, [build from source](#build-it-from-source).
The installation steps below assume you have the corresponding package or image.

### Windows

1. Run `OrderPadStation-Setup-X.Y.Z.exe`. It isn't signed, so Windows may warn about an unknown
   publisher.
2. It asks for the printer's address, or whether to only practice, and for the station's name, which
   devices show when they join.
3. Open **Order Pad Station** from the Start menu, choose **Let a device join**, and
   [sign the device in](#sign-devices-in).

It runs as a service: it starts with the computer, before anyone signs in, and again after a
crash. Only administrators can open its menu or its folder. Windows Firewall lets in devices on
the computer's own networks, and no others.

To install it without questions, run the installer with
`/VERYSILENT /SUPPRESSMSGBOXES /PRINTER=192.168.1.50 /NAME=Kitchen`.

### Linux

1. Run this, and answer its questions about the printer and the station's name:

   ```sh
   curl -fsSL https://github.com/castab/madres-order-pad-android/releases/latest/download/install.sh | sudo sh
   ```

   Without internet, unpack `orderpad-station-linux-amd64.tar.gz` (or `-arm64`, for ARM) and run
   `sudo ./install.sh` in its folder.
2. If a firewall is on, the installer says which commands open it. It doesn't change it.
3. Make a code, and [sign the device in](#sign-devices-in):

   ```sh
   sudo orderpad-station access mint -no-print
   ```

It runs as a systemd service under an account of its own. `sudo orderpad-station menu` has
everything else. To install it without questions, add the answers:
`... | sudo sh -s -- --printer 192.168.1.50 --name Kitchen`.

### Docker

1. Put `compose.yaml` from the releases page in an empty folder. Beside it, make a file named `.env`
   with the printer's address:

   ```ini
   ORDERPAD_PRINTER=192.168.1.50
   ```
2. Start it in that folder. From then on it starts with Docker:

   ```powershell
   docker compose up -d
   ```
3. Make a code, and [sign the device in](#sign-devices-in) with the computer's address:

   ```powershell
   docker compose exec station orderpad-station access mint -no-print
   ```

**Optional discovery on Linux.** Docker normally keeps the station’s announcements
inside its network. To let devices find the station by name, put
[`compose.host.yaml`](../server/compose.host.yaml) in the folder too and add `ORDERPAD_NAME=Kitchen`
to `.env`. Then name both files each time:

```powershell
docker compose -f compose.yaml -f compose.host.yaml up -d
```

That puts the container straight on the computer's network, and its port is then `ORDERPAD_LISTEN`,
not `ORDERPAD_PUBLISH`. **Docker Desktop is different:** even with host networking turned on in its
settings, devices reach the station by its address but don't find it by name, because the container
has no direct access to the computer's network. On Windows, [the installer](#windows) does better.

### The GL-MT3000 router

The [experimental router deployment](ROUTER.md) runs the station directly on the
travel router. Testing so far covers a virtual router only.

## Sign devices in

1. Open a pairing window on the host. For Android, [show a code](#let-other-devices-join).
   For Order Pad Station, choose **Let a device join** or run `orderpad-station access mint`.
   A connected client can also request a paper code under **Order tools → Print a sign-in code**.
2. On the device joining, choose **Order tools → Join another station**.
   Select the station by name while the code is active. If it is missing, use
   **Enter an address instead** with an IP address or hostname. Port 8443 is the
   default. Include other ports explicitly, for example `station.example.com:443`.
3. Enter the full code. Its first eight characters identify the station, so leave
   **Station check** empty. If the code expires, request another.

Codes are single-use and valid for five minutes. Creating a new one cancels the
previous one. Devices stay signed in until revoked or signed out. A join notification
appears on each connected device. If you see an unfamiliar device on a standalone
station, use [`access status` and `access revoke`](#look-after-it).

## Look after it

The Start menu entry on Windows, or `orderpad-station menu`, covers the usual things. These are the
commands behind it:

| Command | Does |
| --- | --- |
| `orderpad-station access mint` | Prints a sign-in slip (`-no-print` shows the code instead) |
| `orderpad-station access cancel` | Ends an unused code. Devices stay signed in |
| `orderpad-station access status` | Lists devices and unused codes |
| `orderpad-station access revoke ID` (or `all`) | Signs devices out and cancels unused codes |
| `orderpad-station settings` | Shows the settings, and where the records and log are |
| `orderpad-station backup FOLDER` | Copies the records and key into a new folder |

How to run them, and where things are:

| | Windows | Linux | Docker |
| --- | --- | --- | --- |
| Commands | In PowerShell as administrator, with `& "$env:ProgramFiles\Order Pad Station\orderpad-station.exe"` for `orderpad-station` | After `sudo` | After `docker compose exec station` |
| Settings | `C:\ProgramData\Order Pad Station\station.conf` | `/etc/orderpad-station/station.conf` | `.env`, beside `compose.yaml` |
| Records and key | `C:\ProgramData\Order Pad Station\data` | `/var/lib/orderpad-station` | The volume `orderpad_data` |
| Log | `C:\ProgramData\Order Pad Station\logs\station.log` | `journalctl -u orderpad-station` | `docker compose logs` |

The log holds no names, orders or codes.

### Settings

**On Windows and Linux,** use the menu, or `orderpad-station settings printer ADDRESS` (or `name`, or
`listen`). It checks the new value and restarts the station. **With Docker,** change `.env` and run
`docker compose up -d` again. The app knows none of these, only the station's address.

| Setting | Holds |
| --- | --- |
| `ORDERPAD_PRINTER` | The receipt printer: an IP address or a hostname, with `:PORT` if it isn't 9100; or `sim`. Required |
| `ORDERPAD_NAME` | The name devices find it by. Without one it isn't announced. With Docker, only with `compose.host.yaml` |
| `ORDERPAD_LISTEN` | Where devices connect: `:PORT` or `ADDRESS:PORT`. Usually `:8443`. With Docker, only with `compose.host.yaml` |
| `ORDERPAD_PUBLISH` | Only with Docker: where devices connect, as a port, or `ADDRESS:PORT` to serve one network only. Usually `8443` |
| `ORDERPAD_VERSION` | Only with Docker: which version to run; without it, the latest |

Run by hand, the program takes `-printer`, `-listen`, `-name` and `-data`, or `ORDERPAD_PRINTER`,
`ORDERPAD_LISTEN`, `ORDERPAD_NAME` and `ORDERPAD_DATA`.

### The network

- Give the station a fixed address, or a hostname the device's network can look up. With no
  internet, that lookup has to come from the local network too.
- To be found by name, the station and the device have to be on the same network. Some Wi-Fi
  networks block this; then type the address.
- The app checks the station's own key, so nothing in between may end the HTTPS connection.
  A reverse proxy or tunnel must pass it through as plain TCP.
- Don't open the station to the internet. The printer accepts anyone who can reach its port
  9100, so keep it off networks that guests use.

**If the same station gets another address,** open **Order tools > Station > Change address** on the
device. It looks for the station there first, and changes nothing unless it finds the one it is
signed in to. The sign-in, the order being built and a print still waiting for its answer are kept.
A station that announces itself, such as an Android device that serves others, is followed to a new address
without this.

For a **different** station, sign out, then sign in to it with one of its codes.

### Update

Update the standalone station manually **before** updating the Android app.
Older app versions can use a newer station. An in-place update keeps orders,
paired devices and settings. The built-in station updates with the Android app.

| | How |
| --- | --- |
| Windows | Run the newer installer |
| Linux | Run the same command as to install it |
| Docker | `docker compose pull`, then `docker compose up -d` for a published image. For a [local build](#build-it-from-source), rebuild instead |

If an update changes the database, the station first writes a copy beside it, such as
`station-before-v2.db`. An older station refuses the upgraded database.

### Back up

Store the backup securely. It contains the orders and the station's **private key**.
Record the settings separately. Only standalone stations support this procedure.

- **Windows and Linux:** choose **Back up** in the menu, or name a new folder:
  `orderpad-station backup FOLDER`.
- **Docker:** make the copy inside the container, then take it out:

  ```powershell
  docker compose exec station orderpad-station backup /tmp/backup
  ```

  ```powershell
  docker compose cp station:/tmp/backup backup
  ```

### Move it to another computer

Pause orders, [back up](#back-up), then stop the old station immediately.
Copy the `backup` folder to the destination. **Restore only to an empty station.**
Restoring replaces its records and identity. Use the steps for the destination
platform, then [change the address](#the-network) on each Android device.

**Windows.** [Install it](#windows), then in PowerShell as administrator, in the folder that holds `backup`:

```powershell
Stop-Service OrderPadStation
```

```powershell
Copy-Item backup\* "$env:ProgramData\Order Pad Station\data" -Force
```

```powershell
Start-Service OrderPadStation
```

**Linux.** [Install it](#linux), then in the folder that holds `backup`:

```sh
sudo systemctl stop orderpad-station
```

```sh
sudo sh -c 'install -o orderpad-station -g orderpad-station -m 600 backup/* /var/lib/orderpad-station/'
```

```sh
sudo systemctl start orderpad-station
```

**Docker.** Set up `compose.yaml` and `.env`, put `backup` beside them, and fill the new volume before
the first start:

```powershell
docker compose run --rm --user root --entrypoint sh -v "${PWD}/backup:/backup:ro" station -c "cp /backup/* /data/ && chown 10001:10001 /data/* && chmod 600 /data/*"
```

```powershell
docker compose up -d
```

### Remove

Standard removal keeps orders and the station identity for reinstallation.
**The last column permanently erases both.** [Back up](#back-up) before choosing it.

| | Remove it | Delete the orders and key too |
| --- | --- | --- |
| Windows | **Settings > Apps > Order Pad Station** | Say so when it asks |
| Linux | `install.sh` with `--uninstall` | `install.sh` with `--purge` |
| Docker | `docker compose down` | `docker compose down -v` |

On Linux, for example:
`curl -fsSL https://github.com/castab/madres-order-pad-android/releases/latest/download/install.sh | sudo sh -s -- --uninstall`.

## Build it from source

Start at the repository root with [Go installed](DEVELOPMENT.md#prerequisites).
Docker supplies its own Go toolchain. The package builds below produce files locally.

| | Build | Then use |
| --- | --- | --- |
| Windows | `.\server\deploy\windows\build.ps1 -Version 1.0.0`, with [Inno Setup](https://jrsoftware.org/isinfo.php) 6.4 or newer | `server\dist\windows\OrderPadStation-Setup-1.0.0.exe` |
| Linux | `sh server/deploy/linux/build.sh 1.0.0` | The archives in `server/dist/linux` |
| Router | `.\server\deploy\build.ps1` | [The router's guide](ROUTER.md#install) |

Anyone may use Inno Setup free of charge. Its authors [ask](https://jrsoftware.org/isorder.php), but don't
require, that businesses earning over USD 5,000 a year buy a license, whatever the price of what they
make with it.

**With Docker,** work in the `server` folder, where `.env.example` lists the settings. Copy it, and set
the printer in the copy:

```powershell
Copy-Item .env.example .env
```

```powershell
docker compose -f compose.yaml -f compose.build.yaml up -d --build
```

Run the second again after `git pull` to update. Wherever this guide starts, pulls or moves the
station with `docker compose`, name both files the same way, and `compose.host.yaml` after them if you use it.

To run it straight from its source, without installing anything, see
[Try it on this computer](DEVELOPMENT.md#try-it-on-this-computer).
