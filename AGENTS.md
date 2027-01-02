# AGENTS.md

An order pad for Madres Taco Shop that works with no internet. An Android app
(`android/`, Kotlin and Compose) takes orders. A **station** (`server/`, Go) is the one place
that keeps the orders and runs the receipt printer; devices only talk to it, over HTTPS, and never
need to know its database or printer. There are two kinds, from the same code:

- **Station on an Android device**, inside the app (the default). That device may serve others. It prints
  on an Epson TM-T88V, or over USB on a Star TSP143IIIU that has printed but isn't fully checked yet.
- **Order Pad Station**, the **standalone** one: the program `orderpad-station`, as a Windows or Linux
  service, in a container, or as an experiment on a GL.iNet GL-MT3000 router. It prints on the Epson over the network.

Use these names in text that people read, and "Android device", or "device" for short, rather than
"tablet": it may be a phone. Keep "tablet" only for a fact about a real one.

Read [README.md](README.md) for app setup, [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) for local builds and tests,
[docs/VERIFICATION.md](docs/VERIFICATION.md) for recorded results,
[docs/STATION.md](docs/STATION.md) for choosing and running a station,
[docs/ROUTER.md](docs/ROUTER.md) for the router, and
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the design, API and
print protocol. Behavior was modeled on the web app
[castab/madres-order-pad](https://github.com/castab/madres-order-pad/tree/517679c3996a044cceef1b340bfa479507aac972).

## Layout

| Path | Holds |
| --- | --- |
| `android/app/src/main/java/com/madrestacoshop/orderpad/domain` | Menu, draft edits, limits, tally. No Android code |
| `.../station` | `Station`, the one owner of the draft and of all talk with the station |
| `.../host` | This device as a station: `Host`, the built-in Go station, USB, and finding other devices |
| `.../ui` | Compose screens that show `StationState` and call `Station` |
| `android/app/src/sharedTest` | `FakeStation`, used by unit and screen tests |
| `server/cmd/orderpad-station` | Order Pad Station: the service, its settings and its commands |
| `server/mobile` | The station as a library for the app, built by Gradle's `buildStationLibrary` |
| `server/internal` | Station packages, listed in the architecture note |
| `docs/privacy.html` | The privacy policy, the only public web page. The app's copy is built from it |
| `server/Dockerfile`, `compose*.yaml` | Order Pad Station for Docker; settings in `.env` (see `.env.example`). `compose.build.yaml` builds it from source |
| `server/deploy/windows`, `server/deploy/linux` | The installers and their builds. On Windows the program sets itself up: `service_windows.go` |
| `.github/workflows` | The station's tests, and its releases from `station-v*` tags. `server/deploy/release-notes.md` is what a release says. `android-internal.yml` releases the app to Google Play from `android-v*` tags |
| `android/tools/release` | What that workflow runs: checks, signing and Google Play. See [docs/ANDROID_RELEASES.md](docs/ANDROID_RELEASES.md) for the release procedure. |
| `server/deploy/build.ps1`, `openwrt`, `vm` | Only for the GL-MT3000: its build, OpenWrt scripts, and a virtual router to try them on |

## Check your work

The development machine is Windows; commands are PowerShell.

In `server/` (Go 1.27+):

```powershell
go test ./...
```

```powershell
go vet ./...
```

```powershell
gofmt -l .
```

In `android/` (JDK 17+, Go, the NDK named in `app/build.gradle.kts`, and `local.properties` with
`sdk.dir`). Add `-PorderpadAbis=x86_64` for a faster build that only runs on emulators:

```powershell
.\gradlew.bat testDebugUnitTest lintDebug
```

```powershell
.\gradlew.bat connectedDebugAndroidTest
```

The last runs the screen tests on an emulator or device. To try the app against a
station without a printer, start the simulator in `server/`. Continue with the
[emulator connection steps](docs/DEVELOPMENT.md#connect-the-emulator-to-a-standalone-station).

```powershell
go run ./cmd/orderpad-station serve -printer sim -listen 127.0.0.1:8443 -data data
```

## Take care

- `connectedDebugAndroidTest` **removes the app afterwards**, with its sign-in and
  any order in progress. It and `installDebug` act on every connected device, so
  keep the shop's real device out of reach unless asked. `adb` isn't on `PATH`; list devices
  with `& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" devices`.
- Use `-printer sim` unless the task needs the real printer. Name a data folder with `-data` too: without
  one, the program uses the settings of a station installed on this computer.
- The installers add a service to the computer they run on, and the `test` script beside each also
  **deletes the station's data**. Don't run them on the development machine unless asked: GitHub runs
  both on every push (`.github/workflows/test.yml`), and a container with systemd does for the Linux one.
- Never change `AppId` in `setup.iss`, the service's name or its folders: updates find the station by them.
- A `station-v*` tag starts a public release. Push one, or publish a draft, only when asked.
- An `android-v*` tag sends the app to real testers' devices through Google Play. Never push one unless asked, and
  never let that workflow write to a track other than internal testing. After changing `android/tools/release` or the
  workflow, run `python tools\release\test_release.py` in `android/` (Python 3.11+, JDK). It contacts nobody.
- `releases/latest` on GitHub has to stay a station release: `install.sh` and the image's `latest` follow
  it. Don't publish the app there as the latest.
- Keep the names of the release's files: the installer and the docs download them by name.
- Change the router or the real station, or delete station data, only when asked.
- Release APKs and bundles need the owner's upload key, named in `android/keystore.properties`
  or the environment, and fail without it. Never read or write that file, or
  use the real key: `android/tools/CheckReleaseSigning.java` tests signing with throwaway keys.
  A build signed with another key can't update the installed app without uninstalling it.
- The app's version code is the Git commit count, and devices don't take a lower one.
  `-PorderpadVersionCode=N` overrides it for testing. If a device holds a newer build,
  `connectedDebugAndroidTest` runs no tests and can still exit 0: check the test count.
- **The repository is public.** Never commit credentials, signing keys,
  databases, real customer names or home-network details. Commit with a GitHub
  no-reply email address. Commit or push only when asked.

## Behavior to preserve

- **Never print twice.** Only a button press sends a print. Neither side resends;
  a lost answer is settled by asking the station what happened.
- No internet at run time, so no cloud services. The station's clock is not trusted:
  order times come from the device, and the business day starts at 4:00 AM.
- Google Play internal testing delivers Android releases. Use a separate device or emulator for local builds.
  The app knows a station that it joined only by its
  address and key, never what it runs on. The printer is that station's setting; only an Android device
  that is its own station chooses one.
- An Android device never changes station by itself: signed out, it asks. It doesn't leave a station that
  answers while a print is unsettled.
- A sign-in code shows only on the host device's own screen, by a direct call. No request returns one.
- No prices, accounts or web pages in the app. There is no website: the documentation is this repository, and
  `.github/workflows/privacy-policy.yml` publishes the privacy policy alone.
- Customer names and request bodies are never logged.
- The **Customer copy** switch stays as the user left it.
- In the order on a kitchen ticket, white on black means only that a topping is left off.
- Only orders sent while the queue is on join the queue.

## Changes that touch both sides

- **Privacy policy:** `docs/privacy.html` is the only copy. It stays well-formed XML, and its
  `<article id="policy">` holds only what `GeneratePrivacyPolicy` in `android/app/build.gradle.kts`
  reads. Check a change with `testDebugUnitTest`.
- **Order rules** (limits, names, toppings, menu, business day) exist in both
  `android/.../domain` and `server/internal/order`. Change them together.
- **API:** `station/Wire.kt` and `server/internal/api`. Stations are updated before
  apps, so an older app must still work with a newer station: added JSON fields are
  ignored, but a new enum value fails to decode.
- **Station check:** the constants in `station/Pinning.kt` and
  `server/internal/auth/cert.go` must match. Both have a test with the same vector.
- **Finding a station:** `host/Nearby.kt` and `server/internal/announce` use the same service
  types, attributes and ID.
- **SQLite** is `modernc.org/sqlite`, but `mattn/go-sqlite3` in the app, where Android ends the
  process for system calls the first one makes. Test the store with both: `go test -tags cgosqlite
  ./internal/store` needs a C compiler, such as in the `golang` container.
- **Database:** add the next numbered file in `server/internal/store/migrations`.
  Never edit one that has run anywhere, or the station refuses to start. Each
  upgrade runs in one transaction, so no `VACUUM` or `PRAGMA foreign_keys`.
- **The Star:** `internal/ticket/startest` is a pretend one, written from Star's specification alone.
  Correct it when a real printer shows otherwise, never to make a test pass.
- **Paper output:** `server/testdata/golden` is frozen output, and nothing regenerates
  it. Edit it only for an intended change. The kitchen ticket's layout is the station's
  own; the rest is from the old Kotlin formatter.

## Conventions

- Dependency versions are pinned in `android/gradle/libs.versions.toml`; upgrade only
  on purpose.
- UI text is written inline in Kotlin, in English; `strings.xml` holds only the name.
- Router scripts and the Linux installer are POSIX `sh` with LF line endings (see `.gitattributes`).
- Commit subjects are imperative sentences; the body explains the change in behavior.
- When behavior changes, update the README, `docs/` and affected screenshots.
- Report only what was actually run. Mark `docs/HARDWARE_TEST_SHEET.md` only from
  tests on the real device, router and printer.
