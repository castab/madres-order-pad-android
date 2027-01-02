# Test results and open checks

Use these results to decide what still needs a trial with the equipment you plan
to use. They record specific runs between December 24, 2026 and January 2, 2027.
**A full day of service remains unverified.** Record physical checks on the
[hardware test sheet](HARDWARE_TEST_SHEET.md).

## Android delivery

The [first automated internal release](https://github.com/castab/madres-order-pad-android/actions/runs/53259980909)
published version **2.0.1 (67)** from [commit 0a74608](https://github.com/castab/madres-order-pad-android/commit/0a746085d23963270cebed74554f0261632a83d5).
Google Play reported the release on `internal`. A tester confirmed that the update
from 2.0.0 (50) appeared and installed on the tablet. This establishes the upgrade
path through Play. A fully unattended update and an entire event on that build
remain unverified.

## Real Android devices and printers

| Setup | Observed | Still to check |
| --- | --- | --- |
| Galaxy Tab S6 Lite SM-P610, Android 13, built-in station, Epson TM-T88V over USB (Dec 28) | Test slip and two orders printed. The printer confirmed each in about a second. An open cover blocked the order without consuming a number. Closing the cover did not trigger a print. | Disconnect during a long print, paper exhaustion and sustained use. |
| Same device with Star TSP143IIIU over USB (Dec 29) | Tickets printed and the printer confirmed them. The app reported an open cover. No timings or photos were recorded. | [Star hardware checks](HARDWARE_TEST_SHEET.md#a-star-tsp143iiiu-over-usb), including power loss, consecutive orders and long names. |
| SM-P610 hosting a Galaxy S10e on Android 12, simulated printer (Dec 28) | Discovery, rejected codes, pairing and shared numbering worked. The phone ordered with the host screen off during a short forced sleep test. It found the host after a Wi-Fi address change. | Real battery endurance, hotspots and printing from a joined device. The S10e without an active SIM would not start its hotspot. |
| SM-P610 with a station on Windows | The device found the station while a code was active. Docker Desktop allowed a direct connection but discovery failed. A release APK also connected over Wi-Fi to the ARM64 station in a container. | Full queue operation, reconnection under load and station address changes with real equipment. |
| Windows station and network Epson, DIP 2-1 on (Dec 24–26) | Test and pairing slips, a two-plate order, customer copy and reprint worked with the earlier layout. Cover and paper faults blocked printing without using a number. About 45 status checks gave no false alarm. | The newer three-plate sample was sent directly to the printer. Repeat it through the app and station. Test long tickets and mid-print faults. |

The SM-P610 also passed `LiveStationTest` with its own simulated printer. First startup
took about eight seconds. On the physical S10e, only the order screen was checked in
both orientations. Chromebook support, Android 10 and 11, and an Android host driving
a network printer still need hands-on checks.

## Automated and simulated checks

These results describe the builds tested on the dates shown. Test counts change
with the suite. See [Development](DEVELOPMENT.md#build-test-and-lint) to repeat them.

| Area | Recorded result |
| --- | --- |
| Android UI | On Dec 29, 130 unit tests and 36 emulator screen tests passed. On Jan 1, 132 unit tests, lint and 47 screen tests passed. Screens were reviewed at 360 × 760 dp, upright and sideways, with normal and 1.3× text. |
| Offline privacy policy | On Dec 31, 132 unit and 43 screen tests passed. A fresh install opened the policy in airplane mode. Editing the source changed the bundled copy. Missing or unsupported content failed the build. |
| Pairing and updates | Emulator clients connected to the built-in and container stations. The client stayed paired through a host restart, revoked clients were refused and the app stayed paired across an update. A wrong station check sent nothing. |
| Recovery and queue | A draft survived force-stop and offline restart. Interrupting the station or device during printing led to a status check without resending. Two clients showed queue changes, 22 open orders and recovery after a restart. |
| Printer and database | Go tests exercised a simulated port-9100 printer. An upgrade of a copy of a version 1 database preserved orders, attempts, devices and menu items. The backup opened. |
| Release tools | Windows tests with a simulated Play service and a manual rehearsal passed. The verifier rejected the wrong version, unexpected certificate and extra bundle content. |

## Standalone Order Pad Station

- **Containers.** Docker Desktop with a simulated printer passed startup, health,
  shutdown, hostname resolution and persistence checks. A missing printer setting
  blocked startup. Linux containers exchanged discovery announcements.
- **Windows.** Windows 11 checks covered unattended installation, a rejected printer
  address, restricted access, service restart, settings, backup, upgrade and removal
  with and without data. The interactive installer page received a visual review.
- **Linux.** A Debian systemd container covered installation, upgrades and removal.
  The installer refused invalid checksums, OpenWrt and non-root installation.
  GitHub runners exercised Windows Server 2025 and Ubuntu 24.04 on x86-64 and ARM64.
- **Moving a station.** A restored container accepted an emulator's existing sign-in
  and draft at a new address. Linux-to-Linux and Linux-to-Docker moves preserved
  station identity with a simulated printer. No Android client was paired in those moves.
- **Router experiment.** A virtual ARM64 router on plain OpenWrt 21.02.7 covered
  installation, boot, crash recovery, upgrades, backup restoration, settings and
  applying and undoing the printer network changes. The package and both image
  architectures were also built locally. A local registry exercised image promotion.

Remaining checks include real GL-MT3000 hardware and firmware, network isolation and
power-on order, desktop reboots and firewalls, physical printers with the installed
services, moving a station to Windows, and the public station download path.
The standalone release workflow runs separately from Android publishing.
