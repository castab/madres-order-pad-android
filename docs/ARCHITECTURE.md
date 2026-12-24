# Architecture

One `:app` module under `android/app/src/main/java/com/madrestacoshop/orderpad/`.

| Package | Holds | Depends on Android? |
| --- | --- | --- |
| `domain` | Menu, draft edits, limits, names, tally, the 04:00 business day | No |
| `printing` | Ticket formatting, ESC/POS encoding, the send/confirm session | No (only `printing/usb/AndroidUsbPrinter`) |
| `data` | Room tables and `OrderStore`, where every durable rule is a transaction | Yes |
| `station` | `Station`, the one owner of the working draft and the print protocol | No UI |
| `ui` | Compose screens that show `StationState` and call `Station` | Yes |

`Station` lives as long as the process, so rotating or recreating the screen
never interrupts or repeats a print. Recomposition and Flow collection never send
anything; only a button press does.

## Printers

The printer is picked at build time, so the tablet build cannot fall back to a
fake one.

| Flavor | Printer | App ID |
| --- | --- | --- |
| `usb` | `AndroidUsbPrinter`, the tablet's USB port | `com.madrestacoshop.orderpad` |
| `sim` | `SimulatedPrinter`, prints nothing | `...orderpad.sim` |
| `bridge` | `BridgePrinter`, relays to `tools/print-bridge.ps1` | `...orderpad.bridge` |

`usb` and `bridge` both run `EscPosSession`, so the emulator bridge exercises the
same protocol code as the tablet, over a different pipe. Only `bridge` has the
internet permission.

Epson's ePOS SDK is not used. It requires accepting Epson's license and
downloading binaries that cannot be committed here, so the app speaks raw
ESC/POS through Android's USB host API.

## Transaction boundaries

Printing is never done inside a database transaction. One press of **Print order**
goes:

1. **Before anything is saved:** check the ticket fits the length limits, then
   check the printer (access, connection, cover, paper). A problem here leaves the
   draft editable and uses no order number.
2. **Transaction 1, `submit`:** verify the draft revision, take the next number,
   write the immutable ticket (with its tally sequence), lock the draft and add a
   *pending* attempt. All of it commits, or none of it.
3. **Transaction 2, `claim`:** mark that attempt as claimed, once. Only the caller
   that wins the claim may send.
4. **Send**, outside any transaction, holding the printer lock.
5. **Transaction 3, `finish`:** write the single terminal result. `accepted`
   clears the draft locked to that ticket; `failed` and `unknown` leave it locked.
   A second or late result changes nothing.

If step 5 cannot be saved, the app holds the result in memory, blocks further
printing and offers **Retry saving**. Retrying never resends.

On a new process, `recover` turns every attempt still pending into `unknown`
before anything can be sent. Nothing is ever resent automatically.

The database uses a rollback journal (`TRUNCATE`) rather than write-ahead logging,
so a committed order is on storage before the first byte goes to the printer. The
schema is exported to `app/schemas`; there is no destructive migration fallback.
It is still version 1, so there is no migration to test yet. A schema change needs
a migration and a test for it.

## What "Sent to printer" means

| Situation | Result |
| --- | --- |
| All bytes transferred, then the printer answers `GS r 1` with paper present | `accepted` |
| All bytes transferred, printer has no readable status | `accepted`, shown as "check the paper" |
| Cover open, paper out or printer error before sending | refused or `failed`, nothing sent |
| Any transfer fails, times out, or no confirmation arrives | `unknown` |

The printer answers `GS r 1` only after processing what came before it. That is
good evidence, but it is not proof of what is on the paper.

## Text on paper

Code page WPC1252, so José, Muñoz and Peña print directly. A character the code
page lacks loses its accent if that leaves a printable letter, and otherwise prints
as `?`. Control and invisible characters are removed, so a name cannot send printer
commands. The on-screen preview is built from the same data as the printed job.

## Records and retention

Orders, attempts, the menu and the draft stay in the app's private storage on the
tablet. Nothing is deleted automatically, backed up to a cloud or written to logs.
Uninstalling the app or clearing its data erases them.

## Brand assets

The logo and launcher art are copied from the web reference (`static/logo-white.png`,
`static/icon-maskable-512.png`). The font is the Latin subset of Jost from the
`@fontsource/jost` package, converted from WOFF to TTF, under the SIL Open Font
License ([licenses/Jost-OFL.txt](../licenses/Jost-OFL.txt)).
