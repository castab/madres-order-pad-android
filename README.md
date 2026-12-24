# Madres Order Pad for Android

A native, offline order pad for Madres Taco Shop: one Samsung Galaxy Tab S6 Lite
(SM-P610) and one Epson TM-T88V on a USB cable. No network, server, login or
prices. The behavioral reference is
[castab/madres-order-pad at 517679c](https://github.com/castab/madres-order-pad/tree/517679c3996a044cceef1b340bfa479507aac972).

> **This app has not run on the real tablet yet.** From the emulator, through the
> print bridge, it has printed on a real TM-T88V. See
> [what has been verified](#what-has-been-verified) and the unchecked
> [hardware test sheet](docs/HARDWARE_TEST_SHEET.md).

- [Operator checklist](docs/OPERATOR_CHECKLIST.md)
- [Architecture and transaction boundaries](docs/ARCHITECTURE.md)
- [Screenshots from the tablet emulator](docs/screenshots)

## Which APK

All paths are under `android\app\build\outputs\apk\`.

| APK | Use it for | Printer | Banner in the app |
| --- | --- | --- | --- |
| `usb\release\app-usb-release.apk` | **The tablet** | USB | none |
| `usb\debug\app-usb-debug.apk` | The tablet, while debugging | USB | none |
| `sim\debug\app-sim-debug.apk` | Emulator, demos, tests | nothing is printed | SIMULATED PRINTER |
| `bridge\debug\app-bridge-debug.apk` | Emulator printing on your computer's printer | relayed by your computer | EMULATOR BRIDGE |

The `sim` and `bridge` apps have their own IDs and data, so they install beside
the tablet app.

## Prerequisites

- Windows with Android Studio (built with 2026.2.3), Android SDK Platform 37.0 and
  Build Tools 36.0.0.
- JDK 17 or newer in `JAVA_HOME` (built with JDK 25.0.2 and with Android Studio's
  bundled runtime).
- `local.properties` with `sdk.dir`. Android Studio writes it when you open the project.
- Internet for the first build, to download dependencies. The app never needs it.

Pinned versions: Gradle 9.7.1 (wrapper), Android Gradle Plugin 9.5.3, Kotlin
2.4.20, Compose BOM 2026.09.00, Room 2.8.5. `minSdk` 29 (Android 10), `targetSdk`
36, `compileSdk` 37. All versions are in [gradle/libs.versions.toml](android/gradle/libs.versions.toml).

## Build, test and lint

Run these, and the commands further down, from the `android` folder in PowerShell.

Clean build of every APK:

```powershell
.\gradlew.bat clean assembleDebug assembleUsbRelease
```

Unit tests:

```powershell
.\gradlew.bat test
```

Lint:

```powershell
.\gradlew.bat lintUsbDebug lintSimDebug lintBridgeDebug
```

Database, screen and rotation tests, with an emulator or device running:

```powershell
.\gradlew.bat connectedSimDebugAndroidTest
```

## Install and launch on the tablet

Install while the tablet is connected to the computer. Its USB port is needed for
the printer afterwards.

1. On the tablet, enable Developer options and **USB debugging**, then connect it.
2. Install:

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -d install -r app\build\outputs\apk\usb\release\app-usb-release.apk
```

3. Launch:

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -d shell am start -n com.madrestacoshop.orderpad/.MainActivity
```

Without a computer connection, copy the APK to the tablet and open it, allowing
installs from that app when asked.

**Keep your signing key.** There is no production key: even the release APK is
signed with this computer's debug key. An update signed with a different key can
only be installed after uninstalling, which **erases all orders**. Back up
`%USERPROFILE%\.android\debug.keystore`, and build updates on the same computer or
with that file.

## Run on the emulator

A virtual device named `Madres_Tab_S6_Lite` (2000×1200, 240 dpi, API 37) was
created on the development computer. Elsewhere, create a similar tablet in Android
Studio's Device Manager.

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe" -avd Madres_Tab_S6_Lite
```

```powershell
.\gradlew.bat installSimDebug
```

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -e shell am start -n com.madrestacoshop.orderpad.sim/com.madrestacoshop.orderpad.MainActivity
```

In the simulated app, **Order tools** can make the printer run out of paper, unplug,
fail or break mid-send, to practice recovery.

## Print from the emulator on the real printer

The emulator does not get the computer's USB devices. Instead the `bridge` app
sends the same printer bytes to [tools/print-bridge.ps1](android/tools/print-bridge.ps1),
which passes them to the printer on your computer.

**Once: give Windows a driver the script can use.** This changes a driver on your
computer only, not the printer or the tablet. While it is in place, other Windows
printing software cannot use this printer.

1. Download [Zadig](https://zadig.akeo.ie/), connect the printer and turn it on.
2. **Options > List All Devices**, pick **TM-T88V** and check the USB ID is `04B8 0202`.
3. Choose **WinUSB** and install.

To undo it, uninstall the device in Device Manager, tick the option to delete the
driver, and replug.

**Then, each time:**

Check that the computer can reach the printer (prints nothing):

```powershell
.\tools\print-bridge.ps1 -Check
```

Start the bridge and leave it running:

```powershell
.\tools\print-bridge.ps1
```

In a second terminal, with the emulator running:

```powershell
.\gradlew.bat installBridgeDebug
```

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -e shell am start -n com.madrestacoshop.orderpad.bridge/com.madrestacoshop.orderpad.MainActivity
```

Without the driver, or with no printer, `.\tools\print-bridge.ps1 -DryRun` saves
each job under `tools\bridge-out` instead. Those files contain what was on the
ticket, including names.

On 2026-12-24 this worked with a real TM-T88V on WinUSB: the app read the
printer's status and printed a test slip and an order ticket, both checked on
paper.

The emulator also has an experimental `-usb-passthrough` option that might let the
`usb` app reach the printer directly. It was not tried.

## Printer setup on the tablet

Keep the setup that already printed a test slip: the printer on its own power
supply, and the tablet connected to its USB-B port through a USB OTG adapter. No
printer setting, different hardware or companion app is required.

1. Connect and power the printer, then open the app.
2. Allow USB access when Android asks. Choose to always allow it if offered.
3. The header should read **Printer ready**. Use **Order tools > Print test slip**.

The app accepts an Epson device (vendor `04B8`) with either a printer-class or a
vendor-class interface. With several Epson devices attached it sends to none.

## Recovery

| Outcome | What happened | What to do |
| --- | --- | --- |
| Refused before printing | Nothing saved or sent | Fix the printer and print again |
| **Saved but not printed** | Order numbered; certainly nothing sent | **Reprint saved order** or **New order** |
| **Outcome unknown** | May have printed, fully or partly | Look at the paper, tick **I checked the output**, then reprint or continue |
| **Retry saving** | Printed or not, the result isn't stored yet | Retry; it never prints again |

The app never resends on its own. An unknown outcome stays after restarts.

## What has been verified

On a Windows 11 computer and the API 37 tablet emulator:

| Check | Result |
| --- | --- |
| Unit tests (`test`) | All passed: 53 for `usb`, 55 for `sim`, 53 for `bridge` (mostly the same tests run per app) |
| Emulator tests (`connectedSimDebugAndroidTest`) | 22 passed: database and print protocol (including 500 orders), screen flows, rotation during a print |
| Lint, all three apps | 0 errors |
| By hand on the emulator | Landscape, portrait, keyboard, larger text, rotation during a print, cold restart, launch in airplane mode, the recovery screens |
| Print bridge, `-DryRun` | The job arrived with both cuts; with the bridge off the app refused without using a number |
| Print bridge, real TM-T88V | Status read (cover closed, paper OK); a test slip and a one-taco order printed and looked right on paper; the printer confirmed the order |
| `usb` release APK | Installs and starts on the emulator; with no printer it refuses to print and uses no number |

Not verified:

- **Other tickets on paper:** several plates, long orders, customer copies and
  reprints.
- **Printer faults on the real printer:** cover open, out of paper, unplugging.
- **Anything on the tablet:** USB access, printing, reboot, battery.
- **Older Android.** The app targets Android 10 and up, but only an API 37 emulator
  image was available.

## Known limits

- Printer status and confirmation rely on the TM-T88V answering status queries over
  USB. If it does not, orders are still sent but shown as "check the paper".
- A numbered order that was never printed still counts in **Today**.
- There is no export of past orders, and no screen listing older ones; only the
  last order can be viewed or reprinted.
- The database is at version 1, so upgrades have no migration to test yet.
