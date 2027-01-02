# Madres Order Pad

Take orders at prepaid catering events and print a kitchen ticket for each order.
Guests can customize individual tacos, group them by plate and add a name for pickup.
Staff can print a numbered customer copy and follow open orders in a shared queue.
The app has no checkout or payment screen.

**Orders work without internet.** One Android device and a USB printer are enough.
Multiple devices can share a printer and order numbers over a local network.

[Event checklist](docs/OPERATOR_CHECKLIST.md) · [Station setup](docs/STATION.md) · [Printing problems](docs/OPERATOR_CHECKLIST.md#when-something-goes-wrong) · [Development](docs/DEVELOPMENT.md)

## Install and update the app

Madres Order Pad is available to invited testers through Google Play on Android 10 or newer.

1. Open the internal testing link from the organizer with the invited Google account.
2. Join the test, then choose **Download test app** and install from Google Play.
3. Before an event, connect to the internet and check for updates on each device.
   If you run a separate [Order Pad Station](docs/STATION.md#order-pad-station), [update that station first](docs/STATION.md#update).

> **Keep the app installed when updating.** If a previous installation conflicts with
> Google Play, stop before uninstalling or clearing storage. An Android device that hosts the
> station keeps its only copy of the order history locally. Other devices also lose
> their local draft and sign-in if you uninstall.

## Start taking orders

A **station** saves orders, assigns numbers and controls the printer. A new installation
runs its own station. If another device already runs the station for this event,
[join it](docs/STATION.md#sign-devices-in) so the kitchen gets one sequence of order numbers.

1. On the host device, open **Order tools** using the gear icon. Select **Printer**
   and choose the connection. For practice, choose **Simulated**.
2. For a real printer, select **Print test slip** and check that the printer prints
   and cuts a slip marked **TEST — DO NOT PREPARE**.
3. Tap a protein once per taco. Tap a line to change toppings for **All** or **Just 1**.
   Use **+ New plate** to group another person's food on the same ticket.
4. Enter a pickup name or use the order number. Select **Print order** once.

| Build an order | Preview the kitchen ticket | Track open orders |
| --- | --- | --- |
| ![Three asada tacos, one without onion](docs/screenshots/02-split-one-taco.png) | ![Two plates with omitted toppings highlighted](docs/screenshots/08-ticket-preview.png) | ![Queue with four open orders and recent completions](docs/screenshots/13-order-queue.png) |

These [screenshots](docs/screenshots) show the emulator with a simulated printer.
On the kitchen ticket, white text on black in an order marks an omitted topping.

## Set up the printer

| Printer | Station on an Android device | Standalone Order Pad Station |
| --- | --- | --- |
| Epson TM-T88V | USB with an OTG adapter, or Ethernet over the local network | Ethernet |
| Star TSP143IIIU | USB only, [limited testing](#a-star-tsp143iiiu) | Unsupported |

### Epson TM-T88V

- **Ethernet.** With the printer powered off, set DIP switch 2-1 to **ON** under the
  base cover. This lets the station distinguish an open cover or empty roll from
  a printer that stopped responding. Use the printer IP address from its status sheet.
- **USB with an Ethernet board installed.** Automatic interface selection favors the
  board. To enable built-in USB, hold **Feed** while switching on, hold it again at
  the pause, then press it three times and hold to enter settings. Follow the printed
  prompts to select USB. This disables Ethernet printing until you restore **Automatic**.

See the [Epson technical reference](https://files.support.epson.com/pdf/pos/bulk/tm-t88v_trg_en_revf.pdf)
for switch settings (pp. 55, 60, 62) and interface selection (pp. 66, 68, 71–73).

### A Star TSP143IIIU

Connect the printer to the Android device running the station. No interface change is needed.
The station draws the ticket, so the lettering differs from the Epson's. There is no
low-paper warning. If the app reports an unfamiliar printer response, it stops before printing.

A real printer confirmed tickets and reported an open cover. Long names, consecutive
orders, paper loss and interruptions still need [hardware tests](docs/HARDWARE_TEST_SHEET.md#a-star-tsp143iiiu-over-usb).
Have a backup way to take orders.

## The order queue

Enable **Order tools → Order queue** to share open orders across all devices on this
station. Switch between **Order** and **Queue** without losing your draft.
Only orders sent while the queue is on appear there. A saved order can still need
a paper ticket. See [Working the queue](docs/OPERATOR_CHECKLIST.md#the-order-queue).

## When something goes wrong

**If the print outcome is uncertain, check the paper before reprinting.** The printer
may finish a partial ticket after you close the cover or reload paper. The app checks
the status of the original request without automatically sending another print.

- **Waiting to hear from the station** — wait or tap **Ask again**.
- **Saved but not printed** — fix the printer, then use **Reprint saved order**.
- **Outcome unknown** — inspect the ticket and follow the [recovery checklist](docs/OPERATOR_CHECKLIST.md#when-something-goes-wrong).

## What has been verified

The Android app has printed on real Epson and Star printers. The first automated
Google Play update, from 2.0.0 (50) to 2.0.1 (67), installed on a tester's device.
A full day of service and several hardware failure scenarios remain unverified.

See [test results and limitations](docs/VERIFICATION.md) and the
[hardware test sheet](docs/HARDWARE_TEST_SHEET.md).

## Known limits

- Orders require a reachable station. A disconnected device keeps the draft and waits.
- The Android host has no automatic failover, backup or order export.
- The queue tracks whole orders. It does not print or sound an alert.
- **Recent** shows the last 50 orders sent by this device since sign-in.

## Project guides

| Task | Guide |
| --- | --- |
| Prepare for service, take orders and recover missing tickets | [Operator checklist](docs/OPERATOR_CHECKLIST.md) |
| Share a printer, pair devices or back up a standalone station | [Station guide](docs/STATION.md) |
| Try the experimental GL-MT3000 deployment | [Router guide](docs/ROUTER.md) |
| Build the app, run the simulator or test changes | [Development](docs/DEVELOPMENT.md) |
| Understand storage, the HTTPS API and print recovery | [Architecture](docs/ARCHITECTURE.md) |
| Publish an update to internal testers | [Android releases](docs/ANDROID_RELEASES.md) |
| Package the standalone station | [Station releases](docs/DEVELOPMENT.md#publish-a-station-release) |

## Privacy policy

Read the [privacy policy](https://castab.github.io/madres-order-pad-android/privacy.html)
or open **Order tools → Privacy policy** offline. The [same source](docs/privacy.html)
supplies both copies. [Editing the policy](docs/DEVELOPMENT.md#privacy-policy) explains
when each copy updates.

## License

The [MIT License](LICENSE) covers the code. The Madres Taco Shop name, logo
and wordmark are excluded. The bundled fonts have separate licenses for
[Jost](android/licenses/Jost-OFL.txt) and [Go Mono](android/licenses/Go-Mono-LICENSE.txt).
