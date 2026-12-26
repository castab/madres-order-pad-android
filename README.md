# Madres Order Pad

An order pad for Madres Taco Shop that works with no internet connection:

- an **Android tablet** app (Samsung Galaxy Tab S6 Lite) that takes the order, and
- an **order station**, a small Go service that keeps the database, numbers the
  orders and drives an Epson TM-T88V over Ethernet. It is meant to run on a
  GL.iNet GL-MT3000 (Beryl AX) travel router, and it
  [hands tablets the app's updates](#install-and-update-the-tablet).

```mermaid
flowchart LR
    tablet["<b>Tablet</b><br/>builds the order"]
    router["<b>Router</b><br/>orderpadd: database,<br/>order numbers, menu,<br/>tally, ticket layout"]
    printer["<b>TM-T88V printer</b><br/>on its own network, out of<br/>reach of Wi-Fi devices"]
    tablet -- "Wi-Fi, HTTPS" --> router
    router -- "LAN port" --> printer
```

No prices, no accounts, no browser pages. The behavioral reference is
[castab/madres-order-pad at 517679c](https://github.com/castab/madres-order-pad/tree/517679c3996a044cceef1b340bfa479507aac972).

**Taking an order.** Each tap adds a taco, and toppings can differ from taco to taco.

![The order screen with three asada tacos, one of them without onion](docs/screenshots/02-split-one-taco.png)

**The kitchen ticket,** as previewed on the tablet: a block for each plate, with
changes called out.

![Preview of a ticket for two plates, showing no onion and plain tacos](docs/screenshots/08-ticket-preview.png)

**The order queue,** for whoever is cooking or handing out.

![The order queue with four open orders, their waiting times and the last orders done](docs/screenshots/13-order-queue.png)

These are from a tablet emulator with a simulated printer.

> **The router has not run this yet.** The station has printed on a real TM-T88V
> from a Windows computer, and the app runs on the real tablet against a station
> there. See
> [what has been verified](#what-has-been-verified) and the unchecked
> [hardware test sheet](docs/HARDWARE_TEST_SHEET.md).

- [Operator checklist](docs/OPERATOR_CHECKLIST.md)
- [Architecture](docs/ARCHITECTURE.md)
- [More screenshots](docs/screenshots)

| Folder | Holds |
| --- | --- |
| `android/` | The tablet app (Gradle project) |
| `server/` | The station (Go module), its router scripts and test fixtures |

## Prerequisites

- Windows with Android Studio (built with 2026.2.3), Android SDK Platform 37.0 and
  Build Tools 36.0.0, and `android\local.properties` with `sdk.dir` (Android Studio
  writes it when you open the `android` folder).
- JDK 17 or newer in `JAVA_HOME` (built with JDK 25.0.2).
- Go 1.27 or newer: `winget install GoLang.Go`.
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

## Try it on this computer

The same station that goes on the router runs on Windows.

**1. Start the station** from the `server` folder. This one prints nothing:

```powershell
go run ./cmd/orderpadd serve -printer sim -listen 127.0.0.1:8443 -data data
```

For the real printer, connect it to your network and use its address instead of
`sim` (`-printer PRINTER_IP`; the printer's status sheet shows it).

**2. Make a sign-in code**, in a second terminal in the `server` folder:

```powershell
go run ./cmd/orderpadd access mint -no-print -data data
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

**4. Sign in** with address `10.0.2.2:8443` (how the emulator reaches this
computer), and the station check and code from step 2.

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

## Make a release key

The app the router hands out is signed with a key of your own, made once. Android only
accepts an update signed with the same key as the app already installed, so **back up
the key file and its password** somewhere off the computer. If either is lost, every
tablet has to be uninstalled and signed in again.

```powershell
& "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -v -keystore "$env:USERPROFILE\orderpad-release.keystore" -alias orderpad -keyalg RSA -keysize 4096 -validity 10000
```

Then name it in `%USERPROFILE%\.gradle\gradle.properties`, which is outside the
repository. Use forward slashes. With `keytool`'s default format the two passwords
are the same.

```properties
ORDERPAD_KEYSTORE=C:/Users/YOU/orderpad-release.keystore
ORDERPAD_KEYSTORE_PASSWORD=your password
ORDERPAD_KEY_ALIAS=orderpad
ORDERPAD_KEY_PASSWORD=your password
```

## Install on the router

**Not yet done on a real router.** The scripts have run on plain OpenWrt 21.02 in a
[virtual router](#practice-on-a-virtual-router), not on GL.iNet's firmware, so treat
the first install as a test.

The router needs its stock firmware (OpenWrt based), SSH as `root` with your admin
password, and its normal router mode. Set a strong admin password: the router's
settings page is open to anyone on its Wi-Fi.

**1. Build the package** (writes `server\dist\openwrt`), from the repository folder:

```powershell
.\server\deploy\build.ps1
```

It builds the station and the release app from the same checkout. The app's build
number is the number of Git commits, so **commit first**: tablets are only offered a
higher number than they have. `-StationOnly` leaves the app out, and the one already
on the router stays.

**2. Copy it over and install.** `-O` is needed because the router has no SFTP:

```powershell
ssh root@192.168.8.1 "rm -rf /tmp/orderpad"
```

```powershell
scp -O -r server\dist\openwrt root@192.168.8.1:/tmp/orderpad
```

```powershell
ssh root@192.168.8.1 "sh /tmp/orderpad/install.sh"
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
it there. A different address goes in `/etc/config/orderpad`, followed by
`/etc/init.d/orderpad restart`.

To put the LAN port back, run `printer-network.sh undo`, then reboot.

**4. Check the fence** from a computer on the router's Wi-Fi. This must fail:

```powershell
Test-NetConnection 192.168.192.168 -Port 9100
```

**5. Sign the tablet in** (next section). Its sign-in screen already has the
router's usual address, `192.168.8.1:8443`.

To update later, repeat steps 1 and 2, then
[install the update on each tablet](#install-and-update-the-tablet). Orders, tablets
and settings are kept. An app that hasn't been updated yet keeps working with the newer
station.

A firmware upgrade does not keep the tablet app on the router, to save space there.
Run steps 1 and 2 again after one.

If an update changes the database, the station first writes a copy beside it, such as
`station-before-v2.db`. An older station refuses the upgraded database. To go back,
stop the station, put that copy in place of `station.db`, delete `station.db-wal` and
`station.db-shm`, and install the older station; orders taken since are lost.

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

Build a package and install it. `-StationOnly` needs no release key; leave it off to
try [app updates](#install-and-update-the-tablet) too:

```powershell
.\server\deploy\build.ps1 -StationOnly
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
virtual router, so the commands in this README work there too:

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

## Sign tablets in

A code pairs one tablet, once, within an hour; the tablet then stays signed in
until you sign it out. The slip also carries a **station check**, which the app
compares with the station's key before it sends the code.

On the router (or add `ssh root@192.168.8.1` in front):

| Command | Does |
| --- | --- |
| `orderpad access mint` | Prints a sign-in slip (`-n 3` for several, `-no-print` to show it instead) |
| `orderpad access status` | Lists tablets and unused codes |
| `orderpad access revoke ID` (or `all`) | Signs tablets out and cancels unused codes |
| `orderpad backup /tmp/backup` | Copies the database and certificate into a new folder |
| `logread -e orderpad` | The station's log: no names, orders or codes |

A signed-in tablet can also print slips: **Order tools > Print a sign-in code**.
Codes made from a tablet are only printed, never shown on its screen.

**Back up** before a firmware upgrade or a factory reset, and copy the folder off
the router (`scp -O -r root@192.168.8.1:/tmp/backup .`). It contains the station's
private key. A firmware upgrade that keeps settings should keep the station; one
that does not, or a reset, erases it.

## Build, test and lint

From the `android` folder:

```powershell
.\gradlew.bat clean assembleDebug assembleRelease
```

```powershell
.\gradlew.bat testDebugUnitTest lintDebug
```

```powershell
.\gradlew.bat connectedDebugAndroidTest
```

The last needs an emulator or device, and **removes the app from it afterwards**,
along with its sign-in and any order in progress. Without a release key,
`assembleRelease` builds an unsigned APK.

One more test drives a real station with its simulated printer, and is skipped
unless a station is named. Start the station as above, make a code, put both
values in place of the X's, then:

```powershell
.\gradlew.bat connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.madrestacoshop.orderpad.LiveStationTest" "-Pandroid.testInstrumentationRunnerArguments.stationAddress=10.0.2.2:8443" "-Pandroid.testInstrumentationRunnerArguments.stationCheck=XXXX-XXXX" "-Pandroid.testInstrumentationRunnerArguments.stationCode=XXXXX-XXXXX"
```

From the `server` folder:

```powershell
go test ./...
```

```powershell
go vet ./...
```

`server/testdata/golden` holds the lines and printer bytes the earlier Kotlin
formatter produced; the Go tests require the station to match them exactly.

## Install and update the tablet

**A new tablet** gets the app by cable, once. Make the [release key](#make-a-release-key)
first, then enable Developer options and **USB debugging** on the tablet, connect it,
and from the `android` folder:

```powershell
.\gradlew.bat assembleRelease
```

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -d install -r app\build\outputs\apk\release\app-release.apk
```

Or copy the APK to the tablet and open it, allowing installs from that app.

**Updates come from the router.** When it carries a newer app, the gear shows a dot.
Open **Order tools** and tap **Install update**. The first time, Android asks you to
let the app install apps; allow it, go back and tap again. Then confirm. Android may
also offer to have Play Protect scan the app, which sends it to Google and needs
internet. The app closes while it installs; if it doesn't come back, tap its icon. The
sign-in and any order in progress are kept. Nothing installs by itself.

A tablet with a build signed by another key, such as the debug-signed builds used
before there was a release key, has to be uninstalled once first. That erases its
sign-in and any order in progress; orders already sent stay on the station.

## When something goes wrong

| On the tablet | What happened | What to do |
| --- | --- | --- |
| **Can't reach station** | Nothing was sent; the order stays | Check Wi-Fi and the router, then **Try again** |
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
| App unit tests (`testDebugUnitTest`) | 95 passed (2026-12-25) |
| App screen and rotation tests on the emulator | 28 passed (2026-12-25) |
| `LiveStationTest`: emulator app against the station on the computer | Passed: sign-in, order, queue, preview, menu edits, reprint, resets, sign-out |
| Order queue by hand on the emulator, with a second signed-in client | Orders and **Done** show on both at once; 22 open orders; a failed print; the station stopped and restarted with the queue open |
| Printer status by hand on the emulator, changed from a second client | Cover open, out of paper, unplugged, paper low and ready each showed within a second, with no request from the tablet |
| Printer status on the real SM-P610 and TM-T88V (2026-12-25) | About 45 checks in a row with no false alarm; then cover open, out of paper, cover open and ready, each reported by the station as it happened |
| Database upgrade from version 1, on a copy of a station's real data | Every order, print attempt, tablet and menu item unchanged; the backup opens |
| By hand on the emulator | A wrong station check sends nothing; the draft survives a force-stop and an offline restart; a station killed mid-print and a tablet cut off mid-print both end with a question, never a resend |
| Real printer | Test slip, sign-in slip, two-plate order with customer copy, and its reprint, checked on paper |
| Real printer with its cover open, then with the roll out (DIP switch 2-1 ON) | The station says which, and refuses an order and a test slip; no order number used. A test slip after reloading was confirmed by the printer and looked right on paper |
| The release APK on the real SM-P610 (Android 13), against the ARM64 station build in a container on the computer | Installed, signed in over Wi-Fi, and looks much as it does on the emulator |
| Lint | 0 errors |
| App update from a station on the computer, on the emulator with debug builds (2026-12-25) | Build 101 updated to 102 from Order tools, still signed in, with its order in progress. A damaged package was refused and orders still printed. Play Protect offered to scan the app; **Install without scanning** was chosen |
| `install.sh` with the tablet app, in an x86 Linux container with stand-ins (2026-12-25) | Copies the app, keeps it through an update without one, and still starts the station when the app doesn't fit |
| Router package in an ARM64 Alpine container, with stand-ins for `uci` and `procd` | Install, reinstall, pairing, an order to the simulated printer, backup, and the printer-network script's apply and undo |
| Router package on plain OpenWrt 21.02.7 in the [virtual router](#practice-on-a-virtual-router) (2026-12-25) | Install, start at power-on, restart after a crash, update, app download by a signed-in client, a firmware-upgrade backup restored onto a fresh router, and the printer-network script's apply and undo |

Not verified:

- **The router:** GL.iNet's firmware and the real hardware, including whether Wi-Fi
  devices really can't reach the printer, and whether the printer gets its address
  if it powers up before the router is ready.
- **The tablet:** the order queue, tickets printed from it, Wi-Fi drops, restarts and battery.
- **App updates on real hardware:** an app signed with a release key, the router's free
  space, and what the tablet asks while updating.
- **On the real printer:** paper running out or a cable pulled during a print, long
  tickets.
- **Older Android.** The app targets Android 10 and up; only Android 13 (the
  tablet) and API 37 (the emulator) were tried.

## Known limits

- **A ticket interrupted by an open cover may finish printing later.** Epson's guide
  says printing recovers by itself when the cover is closed. The station reports such
  a print as unknown, so look at the paper before reprinting.
- Every print needs the router. There is no offline queue.
- A numbered order that was never printed still counts in **Today**.
- Android never installs an older version, so putting an older package on the router
  doesn't take tablets back.
- There is no export of past orders. **Recent** lists the last 50 sent from the
  tablet; signing in again starts that list over, though the station keeps them all.
- The queue doesn't track single tacos, print or make a sound.

## License

The code is under the [MIT License](LICENSE). The Madres Taco Shop name, logo and
wordmark are not covered by it. The Jost font keeps its own
[SIL Open Font License](android/licenses/Jost-OFL.txt).
