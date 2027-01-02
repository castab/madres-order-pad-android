# Madres Order Pad

An order pad for Madres Taco Shop that works with no internet connection:

- an **Android app** (used on a Samsung Galaxy Tab S6 Lite) that takes the order, and
- a **station** that saves, numbers and prints it.

## What a station is

A **station** is the one place that keeps the orders and runs the receipt printer. Devices only
talk to the station. They never need to know which database it uses or which printer it has.

Every setup has one. There are four ways to run it:

| | Good for | Receipt printer |
| --- | --- | --- |
| [**Station on an Android device**](docs/STATION.md#station-on-an-android-device), built into the app | One device, or a few sharing one. Nothing else to install | Epson TM-T88V by USB cable or network, or a Star TSP143IIIU by USB cable, which [isn't fully checked yet](#a-star-tsp143iiiu) |
| [**Order Pad Station for Windows**](docs/STATION.md#windows) | A shop with a PC that stays on | Epson TM-T88V by network |
| [**Order Pad Station for Linux**](docs/STATION.md#linux) | A small computer set aside for it | The same |
| [**Order Pad Station for Docker**](docs/STATION.md#docker) | Someone who already runs Docker | The same |

Order Pad Station is a **standalone** station: one program, for many devices or to keep the records off
them. It also runs on [a GL-MT3000 router](docs/ROUTER.md), as an experiment.
[The station guide](docs/STATION.md) has how to choose one and use it. Order Pad Station isn't
published for download yet.

An Android device that is the station is wired to the printer itself, so only there does the app ask for a
printer's model and connection.

```mermaid
flowchart LR
    device["<b>Device</b><br/>builds the order"]
    station["<b>Station</b><br/>database,<br/>order numbers, menu,<br/>tally, ticket layout"]
    printer["<b>TM-T88V printer</b>"]
    device -- "HTTPS, to an IP address<br/>or hostname" --> station
    station -- "Ethernet, port 9100" --> printer
```

The app talks to its built-in station in the same way. No prices, no accounts, no browser pages. The behavioral reference is
[castab/madres-order-pad at 517679c](https://github.com/castab/madres-order-pad/tree/517679c3996a044cceef1b340bfa479507aac972).

**Taking an order.** Each tap adds a taco, and toppings can differ from taco to taco.

![The order screen with three asada tacos, one of them without onion](docs/screenshots/02-split-one-taco.png)

**The kitchen ticket,** as previewed on the device: what to cook, then a block for
each plate. In the order, white on black only ever means a topping is left off.

![Preview of a ticket for two plates, with NO ONION and PLAIN in white on black](docs/screenshots/08-ticket-preview.png)

**The order queue,** for whoever is cooking or handing out.

![The order queue with four open orders, their waiting times and the last orders done](docs/screenshots/13-order-queue.png)

These are from an Android emulator with a simulated printer.

> **This has not been through a day of service.** The station has printed on a real
> TM-T88V from a Windows computer, and the app runs on the real tablet against a station
> there. See
> [what has been verified](#what-has-been-verified) and the unchecked
> [hardware test sheet](docs/HARDWARE_TEST_SHEET.md).

- [The station: choose one, install it, look after it](docs/STATION.md)
- [Operator checklist](docs/OPERATOR_CHECKLIST.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Running the station on a GL-MT3000 router](docs/ROUTER.md)
- [More screenshots](docs/screenshots)
- [Privacy policy](docs/privacy.html), also [in the app](#privacy-policy)

| Folder | Holds |
| --- | --- |
| `android/` | The Android app (Gradle project) |
| `server/` | Order Pad Station (Go module), which is also built into the app, its container, router scripts and test fixtures |
| `docs/` | These notes, and the [privacy policy](#privacy-policy) |

## Prerequisites

- Windows with Android Studio (built with 2026.2.3), Android SDK Platform 37.0 and
  Build Tools 36.0.0, and `android\local.properties` with `sdk.dir` (Android Studio
  writes it when you open the `android` folder).
- JDK 17 or newer in `JAVA_HOME` (built with JDK 25.0.2).
- Docker with Compose, such as Docker Desktop, only to run the station in a container or try the router scripts.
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

It works only on the USB port of an Android device that is its own station, and needs no settings. This
printer has no letters of its own, so the station draws each ticket. The layout and sizes are the
same as on the Epson, but the lettering looks different, and it doesn't say when paper is low.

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

**3. Start the emulator** and install the app from the `android` folder. A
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

A list of the orders still to make, from **every device**, for whoever is cooking or
handing out. It is off until you switch it on in **Order tools > Order queue**, which
switches it for every device. **Order | Queue** then appears at the top of the screen,
and flipping between them leaves the order being built as it was.

- An order appears on every device as soon as it is saved, even if its ticket failed
  to print; its card says so. Oldest first, back to 4:00 AM.
- Its wait turns yellow at 5 minutes and red at 10.
- **Done** takes it off every device. **Undo** returns it to its place, from the message
  at the top or from **Recently done**, a row along the bottom with the last 8.
- Only orders sent while the queue is on join it. Those sent while it is off still
  print, count in **Today** and show in **Recent**.
- Switching it off keeps what was unfinished: switch it on again the same day and those
  orders are back. **Mark all done** clears them.

## Run the station

[docs/STATION.md](docs/STATION.md) has how to choose a station, install it, sign devices in, and
change, update, back up, move or remove it. A new device needs none of that: it is its own station, and
only has to be told [which printer to use](docs/STATION.md#station-on-an-android-device).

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

The app holds the station for both `arm64-v8a` (devices) and `x86_64` (emulators). While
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
updates and removes the station there for real, with the simulated printer. The app's unit tests and lint run there
only for [a release of the app](#release-the-app-to-google-play), or its rehearsal. Its screen tests only run by hand.

`server/testdata/golden` holds the exact lines and printer bytes the Go tests require
of the station. The text rules and slips are as the earlier Kotlin formatter produced
them; the kitchen tickets are the station's own layout.

## Publish a station release

GitHub builds the downloads: the Windows installer, the Linux archives and `install.sh`, the router
package, `compose.yaml`, and the container image `ghcr.io/castab/orderpad-station`. The app isn't
among them: it goes [to Google Play](#release-the-app-to-google-play), or is [built by hand](#sign-a-release).

**Before the first release,** take out what says that nothing is published: in this README,
`docs/STATION.md` and `docs/ROUTER.md`. Search them for "published".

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

## Release the app to Google Play

A tag such as `android-v2.0.1` on `main` releases the app to Google Play's **internal testing track**, and
nowhere else. [GitHub](.github/workflows/android-internal.yml) tests, builds and signs that commit, checks the
bundle, and publishes it. Testers who have opted in get the update from Google Play. Each release needs a newer commit than
the last, since the version code is the number of commits.

**Run workflow**, on the same workflow's page, rehearses all of it with a throwaway key and publishes nothing.

[The release guide](docs/ANDROID_RELEASES.md) has the one-time setup of GitHub, Google Cloud and Play
Console, the steps of a release, and what to do when one fails.

## Privacy policy

`docs/privacy.html` is the app's privacy policy, and the project's only public web page. All other
documentation is in this repository. The page is one plain HTML file, with no scripts or outside requests.

In the app, the same policy is under **Order tools > Privacy policy**. It needs no network,
printer or station.

![The privacy policy open in the app, on an Android device in airplane mode](docs/screenshots/18-privacy-policy.png)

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

**How a change reaches people:** the public page changes once the commit is on `main` and published. An
installed app keeps the copy it was built with until it is updated.

**The public page** is <https://castab.github.io/madres-order-pad-android/privacy.html>.
[A workflow](.github/workflows/privacy-policy.yml) publishes that one file with GitHub Pages, for which
**Settings > Pages > Source** has to be **GitHub Actions**. **Deploy from a branch** would put
everything in `docs/` on the web.

## Sign a release

A release is built as an APK, to install by USB, or as an Android App Bundle (AAB), to upload
to Google Play. Both are signed with your **upload key**. Without it their tasks fail, rather
than make an unsigned or debug-signed release. Commands here run from the `android` folder, in
PowerShell; for macOS and Linux, see [the end of this section](#on-macos-and-linux).

| Key | Signs |
| --- | --- |
| **Debug key**, made by the Android tools on each computer | Debug builds only |
| **Upload key**, which you make once and keep | The release APK and AAB built here. It shows Google Play that an upload is yours |
| **App signing key**, which Google makes and keeps | The APKs that Google Play delivers |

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
| `app/build/outputs/apk/release/app-release.apk` | [Installing by USB](#install-and-update-the-app) |
| `app/build/outputs/bundle/release/app-release.aab` | Uploading to Google Play by hand, if [the release from a tag](#release-the-app-to-google-play) can't be used |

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

**GitHub builds the app's releases** with a key exported like this. [The release guide](docs/ANDROID_RELEASES.md#3-give-github-the-upload-key) has how to store it:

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

## Install and update the app

The app is installed and updated by USB cable, as here, or [from Google Play](#release-the-app-to-google-play) for
testers who have opted in. The two can't update each other. For USB, [name the signing key](#sign-a-release). On the
device, enable Developer options and **USB debugging**, connect it, and from the `android`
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
another was named, so an Android device set up that way refuses the first one signed with the upload key.
The app then has to be uninstalled first, which erases the device's sign-in and any order in
progress; orders already sent stay on the station, unless the device is its own station: then
they are erased too. Moving between a USB install and one from
Google Play is the same, since Google signs with its own key.

## When something goes wrong

| On the device | What happened | What to do |
| --- | --- | --- |
| **Can't reach station** | Nothing was sent; the order stays | Check the Wi-Fi and the station, then **Try again**. If the station moved, [change its address](docs/STATION.md#the-network) |
| Refused before printing | Nothing saved or sent | Fix the printer and print again |
| **Waiting to hear from the station** | Sent, but no answer came back | It asks again by itself; or tap **Ask again** |
| **Saved but not printed** | Order numbered; certainly nothing sent | **Reprint saved order** or **New order** |
| **Outcome unknown** | May have printed, fully or partly | Look at the paper, tick **I checked the output**, then reprint or continue |

Neither the device nor the station ever sends a print again on its own.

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
| Moving the station by hand, as [described](docs/STATION.md#back-up), with the emulator app (2026-12-26) | Backup restored into a second container. A wrong address was refused and the old one kept. **Change address** to the new one, by hostname, kept the sign-in and the order in progress, which then printed (simulated) |
| Router package in an ARM64 Alpine container, with stand-ins for `uci` and `procd` | Install, reinstall, pairing, an order to the simulated printer, backup, and the printer-network script's apply and undo |
| Router package on plain OpenWrt 21.02.7 in the [virtual router](docs/ROUTER.md#practice-on-a-virtual-router) (2026-12-25) | Install, start at power-on, restart after a crash, update, a firmware-upgrade backup restored onto a fresh router, and the printer-network script's apply and undo. Installed again on 2026-12-26 without the app package it used to carry. Its `printer` (by hostname) and `listen` settings took effect and survived an update |
| The station under its new name, `orderpad-station`, simulated printer (2027-01-01): Go tests on Windows and, for the program itself, in a Linux container; then an update over the version before, in a container and on the virtual router | All passed. Both stayed the same station, with the same key. Status, settings, backup and sign-in codes work in both, and it restarts after a crash on the virtual router. No tablet was signed in, so sign-ins and orders across the update were not tried |
| The Windows installer on Windows 11, simulated printer (2027-01-01) | Installs without questions, and refuses without a usable printer address. The service runs under its own account and restarts after a crash. An ordinary user can't read its folder or use its commands. Settings, backup, an update, and removal with and without the orders work, and the same station comes back after installing again. Its questions page was only looked at |
| The Linux installer in a Debian container with systemd, simulated printer (2027-01-01) | The same checks, and also: installs through a pipe from a web address, with questions or options, and changes nothing after a wrong checksum, on OpenWrt, or without root |
| Both installers on GitHub's own machines: Windows Server 2025, and Ubuntu 24.04 on x86-64 and on ARM64 (2027-01-01) | Installing, updating, removing and the checks above, by the scripts that now run on every push |
| The parts of a release, on the development computer, simulated printer (2027-01-01) | The router package, as one archive, installs on the virtual router. The image, for both processors, went to a local registry, where `latest` was moved to it; started by `compose.yaml` alone, it answers, makes codes, and stays the same station in a new container |
| Moving a station with its backup, as [the guide](docs/STATION.md#move-it-to-another-computer) says, simulated printer (2027-01-01) | From Linux to a new Linux installation, and from Linux to Docker: the same station each time. No tablet was signed in |
| The app's new wording, "device" rather than "tablet" and how to join a station (2027-01-01) | 132 unit tests and lint, 41 screen tests on the emulator, and the station's Go tests. By hand on the emulator: joined a station on the computer, and was joined |
| Every screen at a phone's size, 360 by 760 dp, on the emulator, upright and sideways, with ordinary and 1.3 times larger text (2027-01-01) | Looked through in pictures, and what didn't fit was fixed. 47 screen tests with the app as it then was, and 132 unit tests and lint |
| The tools that release the app to Google Play, on Windows (2027-01-01) | Their tests passed with throwaway keys and a pretend Google Play. A whole rehearsal by hand built, signed and verified a bundle, with the version it was given in the app and in the station for both processors. A wrong version, signer or added file was refused. 132 unit tests, debug and release lint, and `CheckReleaseSigning.java` passed |

Not verified:

- **Releasing the app to Google Play:** the workflow hasn't run on GitHub, and nothing has been sent to Google: the
  sign-in, the permissions, the track's name and a real release are untried.
- **The Star TSP143IIIU:** on a real one, only what the table above says. The rest of its
  [test sheet](docs/HARDWARE_TEST_SHEET.md#a-star-tsp143iiiu-over-usb) is open. The Go tests check
  its commands and answers against a pretend printer, written from Star's specification.
- **A tablet as the station, on real hardware:** the USB cable pulled during a print, the printer
  over the network, joining over a hotspot, a joined tablet's order on paper, and serving with the
  screen off for longer or really on battery. In the one try with a hotspot,
  the S10e, which has no active SIM card, didn't turn it on.
- **Phones:** on a real one, the S10e, only the order screen was checked for fit, upright and sideways
  (2026-12-28). The other screens were checked at its size on an emulator.
- **Chromebooks:** the app has never run on one, and nothing is known about its USB printer or joining there.
- **The Windows and Linux installers:** a restart of the computer, a tablet reaching the station
  through the firewall, a real printer, a print in progress while Windows shuts down, Windows 10,
  other Linux distributions, and a small ARM computer such as a Raspberry Pi.
- **Moving a station to Windows** with a backup. The install test on GitHub does it from its next run on.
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
- An Android device that is its own station has no backup of its orders, and no other device takes over.
- A numbered order that was never printed still counts in **Today**.
- There is no export of past orders. **Recent** lists the last 50 sent from the
  device; signing in again starts that list over, though the station keeps them all.
- The queue doesn't track single tacos, print or make a sound.

## License

The code is under the [MIT License](LICENSE). The Madres Taco Shop name, logo and
wordmark are not covered by it. The Jost font keeps its own
[SIL Open Font License](android/licenses/Jost-OFL.txt), and the Go Mono font, for tickets on a
Star, its own [BSD license](android/licenses/Go-Mono-LICENSE.txt).
