# Madres Order Pad

An order pad for Madres Taco Shop that works with no internet connection:

- an **Android tablet** app (Samsung Galaxy Tab S6 Lite) that takes the order, and
- a **station** that saves, numbers and prints it.

## What a station is

A **station** is the one place that keeps the orders and runs the receipt printer. Devices only
talk to the station. They never need to know which database it uses or which printer it has.

Every setup has one, and there are two kinds:

| | Runs on | For | Receipt printer |
| --- | --- | --- | --- |
| [**Station on a tablet**](#use-a-tablet-by-itself), built into the app | The tablet itself. Other tablets can join it | One tablet, or a few | Epson TM-T88V by USB cable or network, or a Star TSP143IIIU by USB cable, which [isn't fully checked yet](#a-star-tsp143iiiu) |
| [**Order Pad Station**](#run-the-station), a **standalone** station | [Docker](#run-the-station), [Windows or Linux](#install-it-on-windows-or-linux), on any computer the tablets can reach. Also, as an experiment, [a GL-MT3000 router](docs/ROUTER.md) | Many tablets, or records kept off the tablets | Epson TM-T88V by network |

A tablet that is the station is wired to the printer itself, so only there does the app ask for a
printer's model and connection.

```mermaid
flowchart LR
    tablet["<b>Tablet</b><br/>builds the order"]
    station["<b>Station</b><br/>database,<br/>order numbers, menu,<br/>tally, ticket layout"]
    printer["<b>TM-T88V printer</b>"]
    tablet -- "HTTPS, to an IP address<br/>or hostname" --> station
    station -- "Ethernet, port 9100" --> printer
```

The app talks to its built-in station in the same way. No prices, no accounts, no browser pages. The behavioral reference is
[castab/madres-order-pad at 517679c](https://github.com/castab/madres-order-pad/tree/517679c3996a044cceef1b340bfa479507aac972).

**Taking an order.** Each tap adds a taco, and toppings can differ from taco to taco.

![The order screen with three asada tacos, one of them without onion](docs/screenshots/02-split-one-taco.png)

**The kitchen ticket,** as previewed on the tablet: what to cook, then a block for
each plate. In the order, white on black only ever means a topping is left off.

![Preview of a ticket for two plates, with NO ONION and PLAIN in white on black](docs/screenshots/08-ticket-preview.png)

**The order queue,** for whoever is cooking or handing out.

![The order queue with four open orders, their waiting times and the last orders done](docs/screenshots/13-order-queue.png)

These are from a tablet emulator with a simulated printer.

> **This has not been through a day of service.** The station has printed on a real
> TM-T88V from a Windows computer, and the app runs on the real tablet against a station
> there. See
> [what has been verified](#what-has-been-verified) and the unchecked
> [hardware test sheet](docs/HARDWARE_TEST_SHEET.md).

- [Operator checklist](docs/OPERATOR_CHECKLIST.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Running the station on a GL-MT3000 router](docs/ROUTER.md)
- [More screenshots](docs/screenshots)
- [Privacy policy](docs/privacy.html), also [in the app](#website-and-privacy-policy)

| Folder | Holds |
| --- | --- |
| `android/` | The tablet app (Gradle project) |
| `server/` | Order Pad Station (Go module), which is also built into the app, its container, router scripts and test fixtures |
| `docs/` | These notes, and the [website](#website-and-privacy-policy) |

## Prerequisites

- Windows with Android Studio (built with 2026.2.3), Android SDK Platform 37.0 and
  Build Tools 36.0.0, and `android\local.properties` with `sdk.dir` (Android Studio
  writes it when you open the `android` folder).
- JDK 17 or newer in `JAVA_HOME` (built with JDK 25.0.2).
- Docker with Compose, such as Docker Desktop, to run the station.
- Go 1.27 or newer: `winget install GoLang.Go`. The app needs it too, to build the station in.
- Android NDK 28.2.13676358, for the same reason. Android Studio's SDK Manager has it under
  **SDK Tools > NDK (Side by side)**, with **Show Package Details** ticked.
- Internet for the first build, to download dependencies.

Android versions are in [libs.versions.toml](android/gradle/libs.versions.toml):
Gradle 9.7.1, Android Gradle Plugin 9.5.3, Kotlin 2.4.20, Compose BOM 2026.09.00,
OkHttp 5.5.1; `minSdk` 29 (Android 10), `targetSdk` 36, `compileSdk` 37.

## Set up the printer

**Turn the TM-T88V's DIP switch 2-1 ON**, once, with the power off; the switches are
under a cover on its base. As delivered (OFF) the printer says nothing over
Ethernet while its cover is open or its paper is out, so the station can only report
that it didn't answer. Epson's
[technical reference](https://files.support.epson.com/pdf/pos/bulk/tm-t88v_trg_en_revf.pdf)
describes the switch on pages 55, 60 and 62.

**With an Ethernet board in the printer, USB is off** until the printer is fixed to its built-in
USB port. Its automatic mode, as delivered, then uses only the board (page 66 of the same
guide). To change it, use the Feed button, following what the printer prints (pages 68 and 71 to
73): turn it on holding **Feed**, hold **Feed** again when it pauses, press it three times and
hold for the settings, then pick the interface. While it is fixed to USB, nothing can print over
Ethernet; choose **Automatic** the same way to go back.

### A Star TSP143IIIU

> **Not fully checked yet.** On a real one (2026-12-29) tickets print, the printer confirms them,
> and the app says when the cover is open. Long names, two orders in a row, running out of paper,
> and losing power or the cable have only been tried against a pretend printer, so have another
> way to take orders if you use it for service. It is written from Star's
> [published commands](https://www.starmicronics.com/support/Mannualfolder/star_graphic_cm_en.pdf).
> An answer from the printer that the app doesn't know means that nothing is printed, and the
> message shows it.

It works only on the USB port of a tablet that is its own station, and needs no settings. This
printer has no letters of its own, so the station draws each ticket. The layout and sizes are the
same as on the Epson, but the lettering looks different, and it doesn't say when paper is low.

## Use a tablet by itself

A new installation opens on the order screen and is its own station. Tablets that were
signed in to a station before an update stay with it.

**Choose the printer** in **Order tools > Printer**. Until then orders can be built but not
printed, and no order number is used.

| Connected by | Needs |
| --- | --- |
| **USB cable** | A USB-C (OTG) adapter, and the Epson with its [USB port on](#set-up-the-printer), or a [Star TSP143IIIU](#a-star-tsp143iiiu). Android asks once whether the app may use the printer. The Tab S6 Lite has one port, so to charge it meanwhile, use a hub that also charges |
| **Network** | The printer's IP address, on the network the tablet is on |
| **Simulated** | Nothing. It is for practice: nothing comes out on paper |

![The first start: an empty order, with a note that no printer is chosen yet](docs/screenshots/16-first-start.png)

### Let other tablets join

It works like pairing a Bluetooth device, but over the Wi-Fi: both tablets must be on the
same network, or one on the other's hotspot.

1. On the tablet with the printer: **Order tools > Other tablets > Let a tablet join**. For 5
   minutes others can find it, and it shows a code.
2. On the other tablet: **Order tools > Join another station**. Pick the first one from the
   list and type the code.

![Order tools with a code to join, and one tablet that has](docs/screenshots/17-let-a-tablet-join.png)

Each code lets in one tablet, which then stays signed in. Some Wi-Fi networks keep tablets from
finding each other; then use **Enter an address instead** with the address shown under the
code. Leave **Station check** empty there, as this code includes it.

- **The first tablet has to stay on**, in reach and preferably on power: it saves and prints for
  all. A notification shows while it serves others. If it goes away, the others keep the order
  being built and wait. They find it again by themselves if its address changed.
- **Its orders are on that tablet only.** Uninstalling the app, or losing the tablet, loses them.
- Nothing moves between stations. A tablet that joins another one leaves its own orders behind,
  and finds them again with **Sign out of this station**, then **Use this tablet by itself**.
- A tablet never changes station by itself, or while a print is unsettled.

## Try it on this computer

For development, the station also runs straight from its source, on Windows too.

**1. Start the station** from the `server` folder. This one prints nothing:

```powershell
go run ./cmd/orderpad-station serve -printer sim -listen 127.0.0.1:8443 -data data
```

For the real printer, connect it to your network and use its address instead of
`sim` (`-printer PRINTER_IP`; the printer's status sheet shows it).

**2. Make a sign-in code**, in a second terminal in the `server` folder:

```powershell
go run ./cmd/orderpad-station access mint -no-print -data data
```

**3. Start the tablet emulator** and install the app from the `android` folder. A
virtual device named `Madres_Tab_S6_Lite` (2000×1200, 240 dpi, API 37) exists on
the development computer.

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe" -avd Madres_Tab_S6_Lite
```

```powershell
.\gradlew.bat installDebug
```

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -e shell am start -n com.madrestacoshop.orderpad/.MainActivity
```

**4. Sign in**: **Order tools > Join another station > Enter an address instead**, with address
`10.0.2.2:8443` (how the emulator reaches this computer), and the code from
step 2.

To try only the app, skip steps 1, 2 and 4 and choose the simulated printer.

With `-printer sim`, **Order tools** (the gear at the top right) can make the printer
run out of paper, unplug, break mid-send or run slowly, to practice recovery.

## The order queue

A list of the orders still to make, from **every tablet**, for whoever is cooking or
handing out. It is off until you switch it on in **Order tools > Order queue**, which
switches it for every tablet. **Order | Queue** then appears at the top of the screen,
and flipping between them leaves the order being built as it was.

- An order appears on every tablet as soon as it is saved, even if its ticket failed
  to print; its card says so. Oldest first, back to 4:00 AM.
- Its wait turns yellow at 5 minutes and red at 10.
- **Done** takes it off every tablet. **Undo** returns it to its place, from the message
  at the top or from **Recently done**, a row along the bottom with the last 8.
- Only orders sent while the queue is on join it. Those sent while it is off still
  print, count in **Today** and show in **Recent**.
- Switching it off keeps what was unfinished: switch it on again the same day and those
  orders are back. **Mark all done** clears them.

## Run the station

**Order Pad Station for Docker** runs on anything with Docker that stays on during service and
can reach the printer: a small computer, a server, a laptop. Tablets only need to reach its
address. **No version has been published for download yet**, so these commands build it from
source. Once one is, leave `-f compose.yaml -f compose.build.yaml` and `--build` out of them, and
`compose.yaml` from the [releases](https://github.com/castab/madres-order-pad-android/releases)
with a `.env` beside it is all it takes. From the `server` folder:

**1. Name the printer.** Copy the settings file, then set `ORDERPAD_PRINTER` in `.env` to
the printer's IP address or hostname (its status sheet shows the address), or leave `sim`
to print nothing:

```powershell
Copy-Item .env.example .env
```

**2. Build and start it:**

```powershell
docker compose -f compose.yaml -f compose.build.yaml up -d --build
```

It starts again by itself with Docker. To update it, run the same command after `git pull`:
orders, tablets and settings are kept, and an older app keeps working with a newer station.

**3. Make a sign-in code** and [sign the tablet in](#sign-tablets-in):

```powershell
docker compose exec station orderpad-station access mint -no-print
```

**4. Let tablets find it by name** (optional). Without this, tablets sign in by typing the
address. A station with a name announces itself on its network, but Docker's usual network
keeps that inside. On Linux, set `ORDERPAD_NAME` in `.env`, then put the container straight
on the computer's network ("host mode") by naming both files each time:

```powershell
docker compose -f compose.yaml -f compose.build.yaml -f compose.host.yaml up -d --build
```

The port is then `ORDERPAD_LISTEN`, not `ORDERPAD_PUBLISH`. The same goes for any system that can
give a container or a virtual machine its own place on the network (Proxmox, Kubernetes), and
nothing is needed but the name where the station runs without a container. **Docker Desktop
is different:** even with host networking turned on in its settings, tablets reach the station by
its address but don't find it by name, because the container has no direct access to the
computer's network. There, type the address, or run the station
[without a container](#backend-settings). Tablets have to be on the same network, and some Wi-Fi networks block this.

### Install it on Windows or Linux

Without Docker, Order Pad Station installs as a service that starts with the computer, before
anyone signs in. **The installers aren't published for download yet**; they are built from source.
Once they are, they will be on the [releases page](https://github.com/castab/madres-order-pad-android/releases).

| | Windows 10 (1809) or 11, 64-bit | Linux with systemd, 64-bit Intel, AMD or ARM |
| --- | --- | --- |
| Build, from the repository folder | `.\server\deploy\windows\build.ps1 -Version 1.0.0`, with [Inno Setup](https://jrsoftware.org/isinfo.php) 6.4 or newer | `sh server/deploy/linux/build.sh 1.0.0` |
| Install | Run `server\dist\windows\OrderPadStation-Setup-1.0.0.exe`. It isn't signed, so Windows may warn about an unknown publisher | Unpack `server/dist/linux/orderpad-station-linux-amd64.tar.gz` (or `-arm64`) and run `sudo ./install.sh` in it |
| Without questions | `/VERYSILENT /SUPPRESSMSGBOXES /PRINTER=192.168.1.50 /NAME=Kitchen` | `--printer 192.168.1.50 --name Kitchen` |
| Let a tablet join, change the printer, back up | **Order Pad Station** in the Start menu | `sudo orderpad-station menu` |
| Settings, records and key | `C:\ProgramData\Order Pad Station` | `/etc/orderpad-station`, `/var/lib/orderpad-station` |
| Log | `logs\station.log` in that folder | `journalctl -u orderpad-station` |
| Update | Install the newer one over it. Everything is kept | The same |
| Remove | **Settings > Apps**. It asks whether to delete the orders too | `sudo ./install.sh --uninstall`, or `--purge` to delete the orders too |

Only administrators can use the commands or read the folders. The Windows installer lets devices
on the computer's own networks through Windows Firewall, and no others. On Linux, the installer
says what to open if it sees a firewall. Keep the computer from going to sleep during service.

Anyone may use Inno Setup free of charge. Its authors [ask](https://jrsoftware.org/isorder.php), but don't require, that
businesses earning over USD 5,000 a year buy a license, whatever the price of what they make with it.

### Backend settings

These belong to the station. The app knows none of them, only the station's address.

| Setting | Holds |
| --- | --- |
| `ORDERPAD_PRINTER` | The receipt printer: an IP address or a hostname, with `:PORT` if it isn't 9100; or `sim`. Required |
| `ORDERPAD_PUBLISH` | Where tablets connect: a port, or `ADDRESS:PORT` to serve one network only. Usually `8443` |
| `ORDERPAD_NAME` | The name tablets find it by. Without one it isn't announced. Only with `compose.host.yaml` |
| `ORDERPAD_LISTEN` | Where it listens with `compose.host.yaml`: `:PORT` or `ADDRESS:PORT`. Usually `:8443` |
| `ORDERPAD_VERSION` | Which published version to run; without it, the latest. With `compose.build.yaml`, the version it reports, such as the output of `git describe --always` |

On the router the same settings are in [a file there](docs/ROUTER.md#settings). Run by hand,
the program takes `-printer`, `-listen`, `-name` and `-data`, or
`ORDERPAD_PRINTER`, `ORDERPAD_LISTEN`, `ORDERPAD_NAME` and `ORDERPAD_DATA`.
`orderpad-station settings` shows what a running station uses. On an installed one,
`orderpad-station settings printer ADDRESS` (or `name`, or `listen`) changes it and restarts the station.

**The database has no address to set.** It is an SQLite file that only the station opens,
kept with the station's key in the Docker volume `orderpad_data`. `docker compose down -v`
**deletes it**.

### On a network

- Give the station a fixed address, or a hostname the tablet's network can look up. With no
  internet, that lookup has to come from the local network too.
- The app checks the station's own key, so nothing in between may end the HTTPS connection.
  A reverse proxy or tunnel must pass it through as plain TCP.
- Don't open the station to the internet. The printer accepts anyone who can reach its port
  9100, so keep it off networks that guests use.

### Back up and move

```powershell
docker compose exec station orderpad-station backup /tmp/backup
```

```powershell
docker compose cp station:/tmp/backup backup
```

The folder holds the orders and the station's private key: keep it somewhere private. Git
ignores it here.

**To move the station,** make a backup and stop the old station right away
(`docker compose stop`), so that no order ends up in only one of them. Copy the folder into
`server` on the new computer, set up `.env`, and fill the new, still empty volume before the
first start:

```powershell
docker compose -f compose.yaml -f compose.build.yaml run --rm --build --user root --entrypoint sh -v "${PWD}/backup:/backup:ro" station -c "cp /backup/* /data/ && chown 10001:10001 /data/* && chmod 600 /data/*"
```

```powershell
docker compose -f compose.yaml -f compose.build.yaml up -d
```

It is then the same station to the tablets: on each, use
[**Change address**](#when-the-station-moves).

If an update changes the database, the station first writes a copy beside it, such as
`station-before-v2.db`. An older station refuses the upgraded database.

### On a GL-MT3000 router

The station can also run on the router itself, without Docker: see
[docs/ROUTER.md](docs/ROUTER.md).

## Sign tablets in

A code signs in one tablet, once, within 5 minutes; the tablet then stays signed in
until you sign it out. Making another code ends the one before. The first 8 characters are the
**station check**, which the app compares with the station's key before it sends the rest.

If the station [has a name](#run-the-station), open **Order tools > Join another
station**. It is in the list from when a code is made until the code is used, cancelled or too
old. Tap it and type the code.

Otherwise tap **Enter an address instead** there. Type the station's **address**: an IP address or a hostname, with a
port if it isn't 8443, such as `192.168.1.20` or `station.example.com:443`. Then the
code; leave **Station check** empty.

Every tablet signed in to the station shows a message when another one joins. If you don't know
it, sign it out with `access revoke`.

In the `server` folder, after `docker compose exec station`:

| Command | Does |
| --- | --- |
| `orderpad-station access mint` | Prints a sign-in slip (`-no-print` shows the code instead) |
| `orderpad-station access cancel` | Ends an unused code. Tablets stay signed in |
| `orderpad-station access status` | Lists tablets and unused codes |
| `orderpad-station access revoke ID` (or `all`) | Signs tablets out and cancels unused codes |
| `orderpad-station menu` | Offers these from a numbered list |

`docker compose logs` shows the station's log: no names, orders or codes.

A signed-in tablet can also print slips: **Order tools > Print a sign-in code**.
Those codes are only printed, never shown on its screen. Only a tablet that is
[its own station](#let-other-tablets-join) shows a code, for itself.

### When the station moves

If the **same** station gets another address, open **Order tools > Station > Change
address** on the tablet. It looks for the station there first, and changes nothing unless it
finds the one it is signed in to. The sign-in, the order being built and a print still
waiting for its answer are kept.

A station that announces itself, such as a tablet that serves others, is followed to a new
address without this.

For a **different** station, sign out, then sign in to it with one of its codes.

## Build, test and lint

From the `android` folder:

```powershell
.\gradlew.bat clean :app:assembleDebug
```

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
```

None of this needs a signing key. `:app:lintRelease` checks the release variant without one too;
only packaging a release [needs the key](#sign-a-release).


```powershell
.\gradlew.bat connectedDebugAndroidTest
```

The last needs an emulator or device, and **removes the app from it afterwards**,
along with its sign-in and any order in progress.

One more test drives a real station with its simulated printer, and is skipped
unless a station is named. Start the station as above, make a code, put both
values in place of the X's, then:

```powershell
.\gradlew.bat connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.madrestacoshop.orderpad.LiveStationTest" "-Pandroid.testInstrumentationRunnerArguments.stationAddress=10.0.2.2:8443" "-Pandroid.testInstrumentationRunnerArguments.stationCode=XXXX-XXXX-XXXXX-XXXXX"
```

The same test also runs against the station built into the app, with
`"-Pandroid.testInstrumentationRunnerArguments.ownStation=true"` in place of the station's
two. It uses the app's own records and resets their counters, so only run it on an emulator.

The app holds the station for both `arm64-v8a` (tablets) and `x86_64` (emulators). While
working, `-PorderpadAbis=x86_64` builds just that one, in about half the time. Release builds
need both.

After changing how releases are signed, run this. It builds temporary copies with throwaway
keys, takes two to three minutes and needs no real key. It is a Java program, for any system:

```powershell
java tools/CheckReleaseSigning.java
```

From the `server` folder:

```powershell
go test ./...
```

```powershell
go vet ./...
```

On every push, [GitHub](.github/workflows/test.yml) runs these on Linux and Windows. It also installs,
updates and removes the station there for real, with the simulated printer. The app's tests only run by hand.

`server/testdata/golden` holds the exact lines and printer bytes the Go tests require
of the station. The text rules and slips are as the earlier Kotlin formatter produced
them; the kitchen tickets are the station's own layout.

## Publish a station release

GitHub builds the downloads: the Windows installer, the Linux archives and `install.sh`, the router
package, `compose.yaml`, and the container image `ghcr.io/castab/orderpad-station`. The app isn't
among them: it is [signed and built by hand](#sign-a-release).

**1. Tag a commit on `main`** with the next version. This starts [the release build](.github/workflows/release.yml):

```powershell
git tag station-v1.0.0 origin/main
```

```powershell
git push origin station-v1.0.0
```

It runs the tests, installs, updates and removes the station from the very files it will offer,
pushes the image under its version number, and leaves a **draft** release that only you can see. A
version with a suffix, such as `station-v1.0.0-beta.1`, becomes a preview, which nobody gets
without asking for it by name.

**2. Make the image public,** the first time only, if the build warns that it isn't: on GitHub, your
profile > **Packages** > **orderpad-station** > **Package settings** > **Change visibility**.

**3. Read the draft and publish it,** on the releases page. From then on it is the latest version
for everyone: `install.sh` downloads it, and [a second build](.github/workflows/release-latest.yml)
moves the image's `latest` to it. Nothing updates a station by itself.

If a build fails, nothing was offered to anyone. Run it again from its page if the cause was
passing; otherwise fix it on `main` and use the next version. A version that is published can't be
built again.

Pushing a branch that changes the packaging runs the same build as a trial that publishes nothing. Its files
are at the bottom of the run's page for 7 days.

## Website and privacy policy

`docs/index.html` is a short public page about the app, and `docs/privacy.html` is its privacy
policy. It is for information only: the app is distributed through Google Play internal testing,
and the site offers no download. Both pages are plain HTML, with no scripts or outside requests.

In the app, the same policy is under **Order tools > Privacy policy**. It needs no network,
printer or station.

![The privacy policy open in the app, on a tablet in airplane mode](docs/screenshots/18-privacy-policy.png)

**To edit the policy,** change `docs/privacy.html`, its date included, and nothing else: the
build copies its text into the app. Then check it, from `android`:

```powershell
.\gradlew.bat testDebugUnitTest
```

The build takes what is inside `<article id="policy">`, and stops with a message rather than
leave something out. The file has to be well-formed XML (close every tag, such as `<br />`, and
write `&#160;`, not `&nbsp;`). The article can hold `header`, `div` and `section`, with `h1`,
`h2` and `p` in them, and `strong`, `em` and `time` within those. The app shows their text
without bold or italics. For anything else, such as a list or a link, teach
`GeneratePrivacyPolicy` in `android/app/build.gradle.kts` and the app's reader first.

**How a change reaches people:** the website changes when GitHub Pages deploys the commit. An
installed app keeps the copy it was built with until it is updated.

**Publish the site** in the repository's **Settings > Pages**: **Deploy from a branch**, `main`,
`/docs`, **Save**. That serves everything in `docs/`, the other notes and screenshots included.
`docs/.nojekyll` has the files served as they are. The default addresses are
<https://castab.github.io/madres-order-pad-android/> and
<https://castab.github.io/madres-order-pad-android/privacy.html>.

## Sign a release

A release is built as an APK, to install by USB, or as an Android App Bundle (AAB), to upload
to Google Play. Both are signed with your **upload key**. Without it their tasks fail, rather
than make an unsigned or debug-signed release. Commands here run from the `android` folder, in
PowerShell; for macOS and Linux, see [the end of this section](#on-macos-and-linux).

| Key | Signs |
| --- | --- |
| **Debug key**, made by the Android tools on each computer | Debug builds only |
| **Upload key**, which you make once and keep | The release APK and AAB built here. It shows Google Play that an upload is yours |
| **App signing key**, which Google makes and keeps | The APKs that Google Play delivers. The first Play release is planned with Google's generated key |

Keep the older keys, this computer's `%USERPROFILE%\.android\debug.keystore` included: they
identify apps already installed by USB, and may be needed to move those over.

### Where the keys are kept

The preferred place is one **master keystore** for all of Supernet Tech's apps, with a separate
upload key for each app under its own alias:

| | |
| --- | --- |
| Master keystore | `%USERPROFILE%\.android\keystores\supernet-tech.p12`, in PKCS12 format |
| This app's alias | `madres-order-pad-upload` |
| This app's certificate | `CN=Madres Order Pad Upload, OU=Software Development, O=Supernet Tech, ST=California, C=US` |
| Each key | RSA 4096, SHA256withRSA, valid for 10,000 days |

This is only a convention. The build takes whatever keystore and alias it is
[given](#name-the-key), so an app can have a keystore of its own instead.

The keys in a PKCS12 keystore share its password, so whoever has the master password can sign
as every app. Keep the master keystore on this computer and in its backups, and nowhere else;
[give a build server](#export-one-apps-key) only its own app's key.

`keytool` asks for passwords as it needs them. Don't put them in the commands, which PowerShell
keeps in its history.

### Create the master keystore and its first key

Do this once. It stops if the keystore is already there; then
[add a key to it](#add-another-apps-key) instead:

```powershell
$keystoreDirectory = Join-Path $env:USERPROFILE '.android\keystores'
New-Item -ItemType Directory -Path $keystoreDirectory -Force | Out-Null
$keystore = Join-Path $keystoreDirectory 'supernet-tech.p12'
if (Test-Path -LiteralPath $keystore) { throw 'The master keystore already exists. Add a key to it instead.' }

& "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -v `
    -keystore $keystore -storetype PKCS12 `
    -alias madres-order-pad-upload -keyalg RSA -keysize 4096 `
    -sigalg SHA256withRSA -validity 10000 `
    -dname "CN=Madres Order Pad Upload, OU=Software Development, O=Supernet Tech, ST=California, C=US"
```

Then [back it up](#back-up-the-master-keystore).

### List and inspect its keys

```powershell
$keystore = Join-Path $env:USERPROFILE '.android\keystores\supernet-tech.p12'
& "$env:JAVA_HOME\bin\keytool.exe" -list -keystore $keystore
```

Each line gives an alias, and must say `PrivateKeyEntry` for a key that signs an app. For one
key's owner, dates, algorithm and fingerprints:

```powershell
& "$env:JAVA_HOME\bin\keytool.exe" -list -v -keystore $keystore -alias madres-order-pad-upload
```

### Add another app's key

[Back up the keystore](#back-up-the-master-keystore), and list its keys as above to see that
the new alias isn't taken. Capitals don't make an alias different. Then, with the other app's
alias and name in the first and last lines:

```powershell
$alias = 'another-app-upload'
$keystore = Join-Path $env:USERPROFILE '.android\keystores\supernet-tech.p12'
if (-not (Test-Path -LiteralPath $keystore)) { throw 'There is no master keystore here. Check the path.' }

& "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -v `
    -keystore $keystore -storetype PKCS12 `
    -alias $alias -keyalg RSA -keysize 4096 `
    -sigalg SHA256withRSA -validity 10000 `
    -dname "CN=Another App Upload, OU=Software Development, O=Supernet Tech, ST=California, C=US"
```

This leaves the other keys as they were. If the alias is taken, `keytool` says that it already
exists and changes nothing: choose another alias. Never use `-delete` to free it, since a
deleted key comes back only from a backup.

### Back up the master keystore

Back it up after creating it and **after every key you add or change**: an older backup lacks
the newer keys. Keep encrypted copies away from this computer, outside any repository, and the
password and aliases in a password manager, apart from the copies. With the backup drive's
folder in the first line, this makes a dated copy and lists the keys in it:

```powershell
$backupDirectory = 'E:\keystore-backups'
$keystore = Join-Path $env:USERPROFILE '.android\keystores\supernet-tech.p12'
$backup = Join-Path $backupDirectory "supernet-tech-$(Get-Date -Format yyyyMMdd-HHmmss).p12"
Copy-Item -LiteralPath $keystore -Destination $backup -ErrorAction Stop
& "$env:JAVA_HOME\bin\keytool.exe" -list -keystore $backup
```

### Name the key

```powershell
if (-not (Test-Path -LiteralPath .\keystore.properties)) {
    Copy-Item .\keystore.properties.example .\keystore.properties
}
git check-ignore -v -- keystore.properties
notepad.exe .\keystore.properties
```

`git check-ignore` must print a rule: the file holds the passwords **as plain text** and must
never be committed. Fill in all four:

```properties
ORDERPAD_KEYSTORE=C:/Users/<username>/.android/keystores/supernet-tech.p12
ORDERPAD_KEYSTORE_PASSWORD=<keystore-password>
ORDERPAD_KEY_ALIAS=madres-order-pad-upload
ORDERPAD_KEY_PASSWORD=<key-password>
```

- `ORDERPAD_KEY_ALIAS` chooses this app's key from those in the keystore. The build uses no other.
- With the commands above, the two passwords are the same: the keystore's.
- Use forward slashes in the path. A relative path starts at the `android` folder.
- It is a Java properties file, in UTF-8: write a `\` in a password as `\\`, and a space at its
  start as `\ `. Spaces at the end count. Don't add quotes.

**Or use the environment,** as a build server would: define all four names as environment
variables. If even one is defined, blank or not, the file is ignored and all four must come
from there. To go back to the file, clear them:

```powershell
Remove-Item Env:ORDERPAD_KEYSTORE, Env:ORDERPAD_KEYSTORE_PASSWORD, Env:ORDERPAD_KEY_ALIAS, Env:ORDERPAD_KEY_PASSWORD -ErrorAction SilentlyContinue
```

**If you used `%USERPROFILE%\.gradle\gradle.properties` before,** the build no longer reads the
key from there, nor from `-P` or `local.properties`. Copy the four values to
`keystore.properties`, check a release as below, then delete the old lines yourself.

### Build and check it

```powershell
.\gradlew.bat :app:signingReport
```

```powershell
.\gradlew.bat :app:assembleRelease
```

```powershell
.\gradlew.bat :app:bundleRelease
```

| File, in `android` | For |
| --- | --- |
| `app/build/outputs/apk/release/app-release.apk` | [Installing by USB](#install-and-update-the-tablet) |
| `app/build/outputs/bundle/release/app-release.aab` | Uploading by hand to Google Play Internal Testing |

A failed build leaves any earlier file in place, so check that the build succeeded. That alone
doesn't show whose key signed it, so check that too:

```powershell
$keystore = Join-Path $env:USERPROFILE '.android\keystores\supernet-tech.p12'
$aab = '.\app\build\outputs\bundle\release\app-release.aab'
$apk = '.\app\build\outputs\apk\release\app-release.apk'

& "$env:JAVA_HOME\bin\keytool.exe" -list -v -keystore $keystore -alias madres-order-pad-upload
& "$env:JAVA_HOME\bin\jarsigner.exe" -verify $aab
& "$env:JAVA_HOME\bin\keytool.exe" -printcert -jarfile $aab
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0\apksigner.bat" verify --print-certs $apk
```

- `jarsigner` must say `jar verified`, not `jar is unsigned`. Warnings that the certificate is
  self-signed or has no timestamp are normal for an upload key. `apksigner` must report no error.
- The certificate's **SHA-256** must be the same in the keystore, the `release` part of
  `signingReport`, the AAB and the APK. `apksigner` writes it in lower case without colons.
- An app installed from Google Play shows Google's certificate instead.

### Export one app's key

Two different things can be taken out of the master keystore:

| Export | Holds | Who may have it |
| --- | --- | --- |
| **Public certificate**, a `.pem` file | The public key and its owner's name. It can't sign anything | Anyone. Google Play asks for it when an upload key is registered or replaced |
| **Private key entry**, a `.p12` file | The private key and its certificate. **It signs as this app** | Only what builds this app. Protect it like the master keystore |

The public certificate, with `-exportcert`:

```powershell
$keystoreDirectory = Join-Path $env:USERPROFILE '.android\keystores'
$keystore = Join-Path $keystoreDirectory 'supernet-tech.p12'
$certificate = Join-Path $keystoreDirectory 'madres-order-pad-upload.pem'
& "$env:JAVA_HOME\bin\keytool.exe" -exportcert -rfc -keystore $keystore -alias madres-order-pad-upload -file $certificate
```

The private key entry, into a keystore of its own, with `-importkeystore`. `-srcalias` is what
limits it to one key: **without it, every app's key is copied.** For the destination password,
give a **new one, used nowhere else**, and not the master password:

```powershell
$keystoreDirectory = Join-Path $env:USERPROFILE '.android\keystores'
$keystore = Join-Path $keystoreDirectory 'supernet-tech.p12'
$exported = Join-Path $keystoreDirectory 'madres-order-pad-upload.p12'
if (Test-Path -LiteralPath $exported) { throw 'That file already exists. Inspect it before proceeding.' }

& "$env:JAVA_HOME\bin\keytool.exe" -importkeystore `
    -srckeystore $keystore -srcstoretype PKCS12 -srcalias madres-order-pad-upload `
    -destkeystore $exported -deststoretype PKCS12
& "$env:JAVA_HOME\bin\keytool.exe" -list -keystore $exported
```

The list, opened with the new password, must show this one alias, with the same SHA-256 as in
the master keystore.

**Building on a server (CI/CD) is planned, not set up.** When it is:

- The master keystore stays on this computer and in its backups. Neither it nor its password
  ever goes to a build server or a GitHub Actions workflow.
- Each app's workflow gets only its own exported keystore, as secrets of that app's repository,
  and names it with the four [environment variables](#name-the-key).
- Each exported keystore has its own password, so a leak from one app exposes no other app's key.

### On macOS and Linux

The steps and settings are the same, but haven't been tried there. `ANDROID_HOME` is the
Android SDK's folder. The master keystore is `~/.android/keystores/supernet-tech.p12`. To create
it with its first key, once:

```sh
keystore="$HOME/.android/keystores/supernet-tech.p12"
mkdir -p "$(dirname "$keystore")"
if [ -e "$keystore" ]; then
    echo 'The master keystore already exists. Add a key to it instead.'
else
    keytool -genkeypair -v -keystore "$keystore" -storetype PKCS12 \
        -alias madres-order-pad-upload -keyalg RSA -keysize 4096 \
        -sigalg SHA256withRSA -validity 10000 \
        -dname "CN=Madres Order Pad Upload, OU=Software Development, O=Supernet Tech, ST=California, C=US"
    chmod 600 "$keystore"
fi
```

To list its keys, then inspect one:

```sh
keystore="$HOME/.android/keystores/supernet-tech.p12"
keytool -list -keystore "$keystore"
keytool -list -v -keystore "$keystore" -alias madres-order-pad-upload
```

To add another app's key, after a backup and a look at the aliases already there:

```sh
alias_name=another-app-upload
keystore="$HOME/.android/keystores/supernet-tech.p12"
if [ ! -e "$keystore" ]; then
    echo 'There is no master keystore here. Check the path.'
else
    keytool -genkeypair -v -keystore "$keystore" -storetype PKCS12 \
        -alias "$alias_name" -keyalg RSA -keysize 4096 \
        -sigalg SHA256withRSA -validity 10000 \
        -dname "CN=Another App Upload, OU=Software Development, O=Supernet Tech, ST=California, C=US"
fi
```

To back it up after every change, with the backup drive's folder in the first line:

```sh
backup_directory=/path/to/keystore-backups
keystore="$HOME/.android/keystores/supernet-tech.p12"
backup="$backup_directory/supernet-tech-$(date +%Y%m%d-%H%M%S).p12"
cp "$keystore" "$backup" && keytool -list -keystore "$backup"
```

To export this app's **public certificate**:

```sh
keystores="$HOME/.android/keystores"
keytool -exportcert -rfc -keystore "$keystores/supernet-tech.p12" \
    -alias madres-order-pad-upload -file "$keystores/madres-order-pad-upload.pem"
```

To export this app's **private key entry** into a keystore of its own, with a new password:

```sh
keystores="$HOME/.android/keystores"
exported="$keystores/madres-order-pad-upload.p12"
if [ -e "$exported" ]; then
    echo 'That file already exists. Inspect it before proceeding.'
else
    keytool -importkeystore \
        -srckeystore "$keystores/supernet-tech.p12" -srcstoretype PKCS12 -srcalias madres-order-pad-upload \
        -destkeystore "$exported" -deststoretype PKCS12
    chmod 600 "$exported"
    keytool -list -keystore "$exported"
fi
```

To name the keystore and alias, giving the full path in the file (`~` and `$HOME` don't work there):

```sh
[ -e keystore.properties ] || cp keystore.properties.example keystore.properties
chmod 600 keystore.properties
git check-ignore -v -- keystore.properties
```

To go back from the environment to the file:

```sh
unset ORDERPAD_KEYSTORE ORDERPAD_KEYSTORE_PASSWORD ORDERPAD_KEY_ALIAS ORDERPAD_KEY_PASSWORD
```

To build, then check whose key signed it:

```sh
./gradlew :app:signingReport :app:assembleRelease :app:bundleRelease
```

```sh
keystore="$HOME/.android/keystores/supernet-tech.p12"
aab=app/build/outputs/bundle/release/app-release.aab
keytool -list -v -keystore "$keystore" -alias madres-order-pad-upload
jarsigner -verify "$aab"
keytool -printcert -jarfile "$aab"
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs app/build/outputs/apk/release/app-release.apk
```

## Install and update the tablet

The app is installed and updated by USB cable. [Name the signing key](#sign-a-release). On the
tablet, enable Developer options and **USB debugging**, connect it, and from the `android`
folder:

```powershell
.\gradlew.bat :app:assembleRelease
```

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -d install -r app\build\outputs\apk\release\app-release.apk
```

An update keeps the sign-in and any order in progress. The build number is the number of Git
commits, and Android refuses a lower one than it has.

**Changing keys means reinstalling once.** Android only accepts an update signed with the same
key as the app already installed. Release builds used to get the computer's debug key unless
another was named, so a tablet set up that way refuses the first one signed with the upload key.
The app then has to be uninstalled first, which erases the tablet's sign-in and any order in
progress; orders already sent stay on the station, unless the tablet is its own station: then
they are erased too. Moving between a USB install and one from
Google Play is the same, since Google signs with its own key.

## When something goes wrong

| On the tablet | What happened | What to do |
| --- | --- | --- |
| **Can't reach station** | Nothing was sent; the order stays | Check the Wi-Fi and the station, then **Try again**. If the station moved, [change its address](#when-the-station-moves) |
| Refused before printing | Nothing saved or sent | Fix the printer and print again |
| **Waiting to hear from the station** | Sent, but no answer came back | It asks again by itself; or tap **Ask again** |
| **Saved but not printed** | Order numbered; certainly nothing sent | **Reprint saved order** or **New order** |
| **Outcome unknown** | May have printed, fully or partly | Look at the paper, tick **I checked the output**, then reprint or continue |

Neither the tablet nor the station ever sends a print again on its own.

## What has been verified

On a Windows 11 computer, the API 37 tablet emulator and a real TM-T88V on
Ethernet (2026-12-24):

| Check | Result |
| --- | --- |
| Station tests (`go test`), including a fake port-9100 printer | All passed |
| App unit tests (`testDebugUnitTest`) | 130 passed (2026-12-29) |
| App screen and rotation tests on the emulator | 36 passed (2026-12-29) |
| `LiveStationTest` against the station built into the app, on an x86_64 emulator with the simulated printer (2026-12-28) | Passed: refused without a printer and no number used, then the same as below |
| One emulator as the station of another, reached by a typed address through `adb forward` (2026-12-28) | `LiveStationTest` passed from this version and from the one before. A tablet stays signed in while the host restarts, and is refused once signed out from it |
| The station built into the app on the real SM-P610 (Android 13), as a separate debug build (2026-12-28) | `LiveStationTest` passed with the simulated printer. The first start took about 8 seconds, once |
| That tablet and the real TM-T88V over USB, fixed to USB in the printer (2026-12-28) | Printer offered; test slip and two orders printed, both confirmed by the printer in about a second. Refused with the cover open, with no order number used, and nothing printed by itself after closing it |
| A real Star TSP143IIIU on the SM-P610's USB port, the tablet its own station (2026-12-29) | Tickets printed and looked right, the app said they were sent, which on a Star needs the printer's confirmation, and it said when the cover was open. A short first try, with no photos or timings |
| A station run directly on Windows, simulated printer, found by the SM-P610 on the same Wi-Fi (2026-12-28) | In the list a few seconds after a code was made, also when the list was opened later; gone after `access cancel`. Not joined from there. In Docker Desktop with host networking on, the tablet reached the port but never listed the station, while it listed the one on Windows at the same moment. Announcements were also heard between containers on a Linux Docker network, and on the virtual router only that it starts to announce |
| The SM-P610 as the station for a Galaxy S10e (Android 12) on the same Wi-Fi, simulated printer (2026-12-28) | Found by name; a wrong and a cancelled code refused; joined; one sequence of numbers. The phone could still order with the tablet's screen off, for about 5 minutes in forced deep sleep and told that it was on battery. When the Wi-Fi gave the tablet a new address, the phone found it without a new code, with its app open, and ordered |
| A tablet emulator signed in to a station, updated to this version (2026-12-28) | Still signed in to that station |
| `LiveStationTest`: emulator app against the station in its container (2026-12-26) | Passed: sign-in, order, queue, preview, menu edits, reprint, resets, sign-out |
| Order queue by hand on the emulator, with a second signed-in client | Orders and **Done** show on both at once; 22 open orders; a failed print; the station stopped and restarted with the queue open |
| Printer status by hand on the emulator, changed from a second client | Cover open, out of paper, unplugged, paper low and ready each showed within a second, with no request from the tablet |
| Printer status on the real SM-P610 and TM-T88V (2026-12-25) | About 45 checks in a row with no false alarm; then cover open, out of paper, cover open and ready, each reported by the station as it happened |
| Database upgrade from version 1, on a copy of a station's real data | Every order, print attempt, tablet and menu item unchanged; the backup opens |
| By hand on the emulator | A wrong station check sends nothing; the draft survives a force-stop and an offline restart; a station killed mid-print and a tablet cut off mid-print both end with a question, never a resend |
| Real printer | Test slip, sign-in slip, two-plate order with customer copy, and its reprint, checked on paper, with the earlier kitchen ticket layout |
| Real printer, present kitchen ticket layout (2026-12-26) | One three-plate sample marked TEST, sent straight to the printer rather than through a station: confirmed by the printer and looked right on paper |
| Real printer with its cover open, then with the roll out (DIP switch 2-1 ON) | The station says which, and refuses an order and a test slip; no order number used. A test slip after reloading was confirmed by the printer and looked right on paper |
| The release APK on the real SM-P610 (Android 13), against the ARM64 station build in a container on the computer | Installed, signed in over Wi-Fi, and looks much as it does on the emulator |
| Lint | 0 errors |
| The privacy policy (2026-12-31): unit tests, built in WSL, and all screen and rotation tests on a phone emulator set to the tablet's screen size | 132 and 43 passed, `LiveStationTest` without a station. The policy opened on a fresh install in airplane mode. Changing the page changed the APK; a missing page or markup the app can't show failed the build |
| Release signing with throwaway keys, by [CheckReleaseSigning.java](android/tools/CheckReleaseSigning.java) on Windows (2026-12-28) | The APK and AAB carry the key given, from the file or the environment. With two apps' keys in one keystore, changing only the alias changes the signer of both. Packaging fails with settings missing or wrong, and with a debug key, an AES key or a certificate alone |
| The station's container on Docker Desktop, simulated printer (2026-12-26) | Won't start without a printer named; reports healthy; stops cleanly; restarts as the same station. Finds the printer by hostname |
| Moving the station by hand, as [described](#back-up-and-move), with the emulator app (2026-12-26) | Backup restored into a second container. A wrong address was refused and the old one kept. **Change address** to the new one, by hostname, kept the sign-in and the order in progress, which then printed (simulated) |
| Router package in an ARM64 Alpine container, with stand-ins for `uci` and `procd` | Install, reinstall, pairing, an order to the simulated printer, backup, and the printer-network script's apply and undo |
| Router package on plain OpenWrt 21.02.7 in the [virtual router](docs/ROUTER.md#practice-on-a-virtual-router) (2026-12-25) | Install, start at power-on, restart after a crash, update, a firmware-upgrade backup restored onto a fresh router, and the printer-network script's apply and undo. Installed again on 2026-12-26 without the app package it used to carry. Its `printer` (by hostname) and `listen` settings took effect and survived an update |
| The station under its new name, `orderpad-station`, simulated printer (2027-01-01): Go tests on Windows and, for the program itself, in a Linux container; then an update over the version before, in a container and on the virtual router | All passed. Both stayed the same station, with the same key. Status, settings, backup and sign-in codes work in both, and it restarts after a crash on the virtual router. No tablet was signed in, so sign-ins and orders across the update were not tried |
| The Windows installer on Windows 11, simulated printer (2027-01-01) | Installs without questions, and refuses without a usable printer address. The service runs under its own account and restarts after a crash. An ordinary user can't read its folder or use its commands. Settings, backup, an update, and removal with and without the orders work, and the same station comes back after installing again. Its questions page was only looked at |
| The Linux installer in a Debian container with systemd, simulated printer (2027-01-01) | The same checks, and also: installs through a pipe from a web address, with questions or options, and changes nothing after a wrong checksum, on OpenWrt, or without root |
| Both installers on GitHub's own machines: Windows Server 2025, and Ubuntu 24.04 on x86-64 and on ARM64 (2027-01-01) | Installing, updating, removing and the checks above, by the scripts that now run on every push |
| The parts of a release, on the development computer, simulated printer (2027-01-01) | The router package, as one archive, installs on the virtual router. The image, for both processors, went to a local registry, where `latest` was moved to it; started by `compose.yaml` alone, it answers, makes codes, and stays the same station in a new container |

Not verified:

- **The Star TSP143IIIU:** on a real one, only what the table above says. The rest of its
  [test sheet](docs/HARDWARE_TEST_SHEET.md#a-star-tsp143iiiu-over-usb) is open. The Go tests check
  its commands and answers against a pretend printer, written from Star's specification.
- **A tablet as the station, on real hardware:** the USB cable pulled during a print, the printer
  over the network, joining over a hotspot, a joined tablet's order on paper, and serving with the
  screen off for longer or really on battery. In the one try with a hotspot,
  the S10e, which has no active SIM card, didn't turn it on.
- **Phones:** the screens are made for tablets. The order screen was fitted to phones and checked
  on the S10e, upright and sideways (2026-12-28). The other screens weren't checked for this.
- **The Windows and Linux installers:** a restart of the computer, a tablet reaching the station
  through the firewall, a real printer, a print in progress while Windows shuts down, Windows 10,
  other Linux distributions, and a small ARM computer such as a Raspberry Pi.
- **Releases:** no version has been released, so the draft, the image on GitHub and downloading
  from there are untried.
- **The router:** GL.iNet's firmware and the real hardware, including whether Wi-Fi
  devices really can't reach the printer, and whether the printer gets its address
  if it powers up before the router is ready.
- **The tablet:** the order queue, tickets printed from it, Wi-Fi drops, restarts and battery.
- **The container on other systems:** only Docker Desktop on Windows was tried, with the
  simulated printer. The image builds for 64-bit ARM but wasn't run there. Nor has the address been changed on the real tablet.
- **On the real printer:** paper running out or a cable pulled during a print, long
  tickets.
- **Older Android.** The app targets Android 10 and up; only Android 13 (the
  tablet) and API 37 (the emulator) were tried.

## Known limits

- **A ticket interrupted by an open cover may finish printing later.** Epson's guide
  says printing recovers by itself when the cover is closed. The station reports such
  a print as unknown, so look at the paper before reprinting. A Star is told to discard the rest.
- Every print needs the station. There is no offline queue.
- A tablet that is its own station has no backup of its orders, and no other tablet takes over.
- A numbered order that was never printed still counts in **Today**.
- There is no export of past orders. **Recent** lists the last 50 sent from the
  tablet; signing in again starts that list over, though the station keeps them all.
- The queue doesn't track single tacos, print or make a sound.

## License

The code is under the [MIT License](LICENSE). The Madres Taco Shop name, logo and
wordmark are not covered by it. The Jost font keeps its own
[SIL Open Font License](android/licenses/Jost-OFL.txt), and the Go Mono font, for tickets on a
Star, its own [BSD license](android/licenses/Go-Mono-LICENSE.txt).
