# The station

A **station** is the one place that keeps the orders and runs the receipt printer. Devices only
talk to the station. They never need to know which database it uses or which printer it has.

Every setup has exactly one. This guide is for choosing it, installing it and looking after it.

- [Choose one](#choose-one)
- [Station on an Android device](#station-on-an-android-device)
- [Order Pad Station](#order-pad-station): [Windows](#windows), [Linux](#linux), [Docker](#docker), [the GL-MT3000 router](#the-gl-mt3000-router)
- [Sign devices in](#sign-devices-in)
- [Look after it](#look-after-it): [settings](#settings), [the network](#the-network), [update](#update), [back up](#back-up), [move](#move-it-to-another-computer), [remove](#remove)
- [Build it from source](#build-it-from-source)

> **Order Pad Station isn't published for download yet.** Until its first release,
> [build it from source](#build-it-from-source). It has not been through a day of service either:
> see [what has been verified](../README.md#what-has-been-verified).

## Choose one

| | Good for | You need | Receipt printer |
| --- | --- | --- | --- |
| [**Station on an Android device**](#station-on-an-android-device) | One device, or a few sharing one | Only the app | Epson TM-T88V by USB cable or network, or a Star TSP143IIIU by USB cable, which [isn't fully checked yet](../README.md#a-star-tsp143iiiu) |
| [**Order Pad Station for Windows**](#windows) | A shop with a PC that stays on | Windows 10 (1809) or 11, 64-bit | Epson TM-T88V by network |
| [**Order Pad Station for Linux**](#linux) | A small computer set aside for it | systemd, and a 64-bit Intel, AMD or ARM processor | The same |
| [**Order Pad Station for Docker**](#docker) | Someone who already runs Docker | Docker with Compose | The same |

**Start with the Android device.** It needs nothing else, and it is what a new installation does. Choose
Order Pad Station when several devices take orders and none of them should have to stay on for the
others, or when the records should be kept off the devices.

The three Order Pad Stations are one program, and devices can't tell them apart. Order Pad Station
also runs on a [GL-MT3000 travel router](#the-gl-mt3000-router), as an experiment.

Orders don't move from an Android device to Order Pad Station, or back. The device keeps its own, and shows
them again when it goes back to being its own station.

## Station on an Android device

The app needs Android 10 or newer. It is used on a tablet and also fits a phone, upright or sideways.
It hasn't been tried on a Chromebook.

A new installation of the app opens on the order screen and is its own station. Devices that were
signed in to a station before an update stay with it.

**Choose the printer** in **Order tools > Printer**. Until then orders can be built but not
printed, and no order number is used.

| Connected by | Needs |
| --- | --- |
| **USB cable** | A USB-C (OTG) adapter, and the Epson with its [USB port on](../README.md#set-up-the-printer), or a [Star TSP143IIIU](../README.md#a-star-tsp143iiiu). Android asks once whether the app may use the printer. The Tab S6 Lite has one port, so to charge it meanwhile, use a hub that also charges |
| **Network** | The printer's IP address, on the network the device is on |
| **Simulated** | Nothing. It is for practice: nothing comes out on paper |

![The first start: an empty order, with a note that no printer is chosen yet](screenshots/16-first-start.png)

### Let other devices join

It works like pairing a Bluetooth device, but over the Wi-Fi: both devices must be on the
same network, or one on the other's hotspot.

1. On the device with the printer: **Order tools > Other devices > Let a device join**. For 5
   minutes others can find it, and it shows a code.
2. On the other device: **Order tools > Join another station**. Pick the first one from the
   list and type the code.

![Order tools with a code to join, and one device that has](screenshots/17-let-a-device-join.png)

Each code lets in one device, which then stays signed in. Some Wi-Fi networks keep devices from
finding each other; then use **Enter an address instead** with the address shown under the
code. Leave **Station check** empty there, as this code includes it.

- **The first device has to stay on**, in reach and preferably on power: it saves and prints for
  all. A notification shows while it serves others. If it goes away, the others keep the order
  being built and wait. They find it again by themselves if its address changed.
- **Its orders are on that device only,** and can't be backed up. Uninstalling the app, or losing
  the device, loses them.
- Nothing moves between stations. An Android device that joins another one leaves its own orders behind,
  and finds them again with **Sign out of this station**, then **Use this device by itself**.
- An Android device never changes station by itself, or while a print is unsettled.

## Order Pad Station

For all of them: **the computer has to stay on during service, and not go to sleep.** It has to
reach the printer, and devices have to reach it. [Set up the printer](../README.md#set-up-the-printer)
first, and find its address: its status sheet shows it. To try a station without a printer, give
`sim` as the address, and nothing is printed.

Downloads are on the [releases page](https://github.com/castab/madres-order-pad-android/releases),
once there are any.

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

**To let devices find it by name** (optional, Linux only), rather than type its address: a station
with a name announces itself on its network, but Docker's usual network keeps that inside. Put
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

An experiment: the station on the travel router itself, with no computer at all. It has only run on
a virtual router so far. [Its guide](ROUTER.md) has the whole story, its settings included.

## Sign devices in

A code signs in one device, once, within 5 minutes; the device then stays signed in until you sign
it out. Making another code ends the one before. The first 8 characters are the **station check**,
which the app compares with the station's key before it sends the rest.

**If the station has a name,** open **Order tools > Join another station** on the device. The
station is in the list from when a code is made until the code is used, cancelled or too old. Tap it
and type the code.

**Otherwise,** tap **Enter an address instead** there. Type the station's address: an IP address or
a hostname, with a port if it isn't 8443, such as `192.168.1.20` or `station.example.com:443`. Then
the code; leave **Station check** empty.

Every device signed in to the station shows a message when another one joins. If you don't know it,
sign it out with `access revoke`.

A signed-in device can also print codes for others: **Order tools > Print a sign-in code**. Those
are only printed, never shown on its screen. Only an Android device that is
[its own station](#let-other-devices-join) shows a code, for itself.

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

Nothing updates by itself. Update the station before the app: an older app keeps working with a newer
station. Orders, devices and settings are kept.

| | How |
| --- | --- |
| Windows | Run the newer installer |
| Linux | Run the same command as to install it |
| Docker | `docker compose pull`, then `docker compose up -d` |

If an update changes the database, the station first writes a copy beside it, such as
`station-before-v2.db`. An older station refuses the upgraded database.

### Back up

The copy holds the orders and the station's **private key**: keep it somewhere private. It doesn't
hold the settings.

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

Back up, then stop the old station **right away**, so that no order ends up in only one of them. Take
the `backup` folder to the new computer and put it into a station that is still empty: this replaces
whatever that one holds. It is then the same station to the devices; on each, use
[**Change address**](#the-network). The copy is the same for Windows, Linux and Docker.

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

Each of these keeps the orders, and the same station comes back when you install it again. Deleting
them is for good: back up first.

| | Remove it | Delete the orders and key too |
| --- | --- | --- |
| Windows | **Settings > Apps > Order Pad Station** | Say so when it asks |
| Linux | `install.sh` with `--uninstall` | `install.sh` with `--purge` |
| Docker | `docker compose down` | `docker compose down -v` |

On Linux, for example:
`curl -fsSL https://github.com/castab/madres-order-pad-android/releases/latest/download/install.sh | sudo sh -s -- --uninstall`.

## Build it from source

All of these need this repository and [Go](../README.md#prerequisites), except Docker, which brings its own.
Nothing is installed or sent anywhere by building. Start in the repository folder.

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
[Try it on this computer](../README.md#try-it-on-this-computer).
