# Develop Madres Order Pad

For event setup, start with the [operator checklist](OPERATOR_CHECKLIST.md).
For an Android release, use the [Google Play workflow](ANDROID_RELEASES.md).
Run the examples in PowerShell from the repository root unless a step names
another directory.

| Directory | Contents |
| --- | --- |
| `android/` | Gradle project, Kotlin and Compose app, local and device tests |
| `server/` | Go station shared by Android and the standalone program, plus deployment tools |
| `docs/` | Guides, screenshots, hardware checks and the privacy policy |

The [architecture guide](ARCHITECTURE.md) describes the order protocol and storage.
The [original web app](https://github.com/castab/madres-order-pad/tree/517679c3996a044cceef1b340bfa479507aac972)
is the reference for the order rules.

## Prerequisites

- **Android app.** Open `android/` in Android Studio to set `sdk.dir` in
  `android/local.properties`. Install Android SDK Platform 37.0, Build Tools 36.0.0
  and NDK 28.2.13676358. To find the exact NDK, select **SDK Manager → SDK Tools
  → Show Package Details → NDK (Side by side)**.
- **Java.** Set `JAVA_HOME` to a JDK, version 17 or newer. The Android workflow uses JDK 25.
- **Go 1.27 or newer.** On Windows, run `winget install GoLang.Go`.
  Gradle builds the station into the app, so Android builds also need Go and the NDK.
- **Optional tools.** Use Python 3.11 or newer for the release tests. Docker with
  Compose is useful for a containerized station or a virtual router.

Use a full Git checkout for the version code and an internet connection to fetch
dependencies on the first build. Check [app settings](../android/app/build.gradle.kts),
[dependency versions](../android/gradle/libs.versions.toml) and
[the Go module](../server/go.mod) when updating the toolchain.

## Try it on this computer

### One Android emulator

Use an Android 10 or newer virtual device. For a quick test, the app can run
its own station with a simulated printer.

1. Start an emulator in Android Studio's Device Manager. An x86_64 image works
   for the commands below.
2. From `android/`, check which devices are attached.

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" devices
```

**Disconnect every device used in service before installing or testing.**
Gradle can target every connected device. Connected tests remove the app and its
local data afterward. On an Android host that includes the station's orders.

3. With only the test emulator connected, install and launch the app from `android/`.

```powershell
.\gradlew.bat :app:installDebug
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -e shell am start -n com.madrestacoshop.orderpad/.MainActivity
```

4. Choose **Order tools → Printer → Simulated**. Print a test slip and place a
   practice order. The simulated printer lets you try failures without using paper.

### Connect the emulator to a standalone station

To exercise the network path, open two PowerShell windows in `server/`.
Use a separate development data directory so the program leaves an installed
station's settings and orders alone.

1. Start the station in the first window and keep it running.

```powershell
go run ./cmd/orderpad-station serve -printer sim -listen 127.0.0.1:8443 -data data
```

2. In the second window, create a single-use code. It expires in five minutes.

```powershell
go run ./cmd/orderpad-station access mint -no-print -data data
```

3. On the emulator, open **Order tools → Join another station → Enter an address instead**.
   Enter `10.0.2.2:8443` and the code. Leave **Station check** empty.
   The emulator uses `10.0.2.2` to reach the host computer.
4. Turn on the order queue and **Customer copy**, then submit a practice order.
   Use **Order tools** to simulate a paper outage or interrupted print and
   [practice recovery](OPERATOR_CHECKLIST.md#when-something-goes-wrong).

## Build, test and lint

### Android

From `android/`, build the debug APK and run the local checks.

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:lintRelease
```

The app includes `arm64-v8a` and `x86_64`. For an x86_64 emulator, append
`-PorderpadAbis=x86_64` to shorten local builds. Releases require both architectures.

### Connected tests

Use only a disposable emulator. The suite removes the installed app afterward.
Check the test count in the report even when Gradle exits successfully.

```powershell
.\gradlew.bat connectedDebugAndroidTest
```

`LiveStationTest` needs a station. To test against the program above, generate
a fresh code and replace the placeholder. Run from `android/`.

```powershell
.\gradlew.bat connectedDebugAndroidTest `
    "-Pandroid.testInstrumentationRunnerArguments.class=com.madrestacoshop.orderpad.LiveStationTest" `
    "-Pandroid.testInstrumentationRunnerArguments.stationAddress=10.0.2.2:8443" `
    "-Pandroid.testInstrumentationRunnerArguments.stationCode=XXXX-XXXX-XXXXX-XXXXX"
```

To exercise the built-in station, replace the address and code arguments with
`"-Pandroid.testInstrumentationRunnerArguments.ownStation=true"`. This resets
the station's counters.

### Station and release tools

From `server/`, run the station checks. The final command checks the SQLite
implementation used on Android and requires a C compiler.

```powershell
go test ./...
go vet ./...
gofmt -l .
go test -tags cgosqlite ./internal/store
```

The files in `server/testdata/golden` record the expected printed output.
Change them only for an intentional change to the paper layout.

From `android/`, test the release tools with temporary Git repositories and
a simulated Play API. No Play account or physical device is needed.

```powershell
python tools/release/test_release.py
```

[Station tests](../.github/workflows/test.yml) run on branch pushes. The
[Android workflow](../.github/workflows/android-internal.yml) runs local tests
and lint for rehearsals and releases. Run connected screen tests separately.

## Privacy policy

Edit [`docs/privacy.html`](privacy.html), including the date. The Android build
reads the text inside `<article id="policy">`. Keep the file well-formed XML.
Close tags such as `<br />` and use `&#160;` for a nonbreaking space.

The reader supports `header`, `div` and `section` containing `h1`, `h2` and `p`,
with `strong`, `em` and `time` inline. To support more markup, update
`GeneratePrivacyPolicy` in the [app build](../android/app/build.gradle.kts)
and the app's reader together. Run `.\gradlew.bat testDebugUnitTest` from `android/`.

The [Pages workflow](../.github/workflows/privacy-policy.yml) publishes only the
policy from `main`. Keep **Settings → Pages → Source** set to **GitHub Actions**.
Installed apps show their bundled copy until they receive an update.

![Privacy policy open offline on Android](screenshots/18-privacy-policy.png)

## Publish a station release

This process distributes the **standalone station**. Use the
[Android release guide](ANDROID_RELEASES.md) for the app.

1. Fetch `main`, confirm the target commit and choose a new `station-v` version.
   In the example below, replace `1.0.0` with the intended version. The push
   starts the [station release workflow](../.github/workflows/release.yml).

```powershell
git fetch origin main --tags
git log -1 --oneline origin/main
git tag station-v1.0.0 origin/main
git push origin refs/tags/station-v1.0.0
```

2. Check the tests and draft files for Windows, Linux, Docker and the router.
   The workflow pushes the versioned `ghcr.io/castab/orderpad-station` image.
   On first publication, check its visibility under **Packages → orderpad-station
   → Package settings** and update the download notes in [the station guide](STATION.md)
   and [router guide](ROUTER.md).
3. Review the draft on [GitHub Releases](https://github.com/castab/madres-order-pad-android/releases).
   Publish when ready. A stable release supplies the Linux installer and triggers the
   [image update](../.github/workflows/release-latest.yml) for `latest`.
   A suffix such as `-beta.1` creates a preview. Existing stations still require
   [a manual update](STATION.md#update).

For transient failures, rerun the failed build. For source changes, merge the fix
and tag a new version. Branch builds triggered by packaging changes retain their
trial artifacts for seven days without publishing them.
