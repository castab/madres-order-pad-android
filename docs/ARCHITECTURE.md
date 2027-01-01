# Architecture

Two programs. The **station** owns everything that must be true once: the
database, order numbers, the menu, Today's tally, the ticket layout and the
printer. The **device** owns the order being built, and nothing else that lasts.

A **station** is the one place that keeps the orders and runs the receipt printer. Devices only
talk to the station. They never need to know which database it uses or which printer it has.
[STATION.md](STATION.md) is the guide to running one.

| Term | Means |
| --- | --- |
| **Station on an Android device** | The station [inside the app](#an-android-device-as-the-station), for that device and any that join it. In the code, the *host* |
| **Order Pad Station**, or a **standalone** station | The same station as a program of its own, `orderpad-station`: a Windows or Linux service, in a container or on a router |

Both are the same Go code, and devices talk to either over the same HTTPS. They differ in this:

| | On an Android device | Standalone |
| --- | --- | --- |
| Printers | Epson by USB or network, Star by USB | Epson by network |
| Who chooses the printer | Staff, in **Order tools** | Whoever runs the station, in its settings |
| SQLite, which devices never see | The C original | A translation without C code |
| First sign-in code | Shown on the device's screen | `orderpad-station access mint` |

## Station (`server/`)

| Package | Holds |
| --- | --- |
| `cmd/orderpad-station` | Order Pad Station: the service, its settings, and the `access`, `settings`, `backup` and `menu` commands |
| `mobile` | The service as a library for the app, with the calls only its host may make |
| `internal/service` | Puts the parts together, for both |
| `internal/order` | Menu rules, limits, names, validation, tally, the 04:00 business day |
| `internal/ticket` | Ticket and slip layout, paper lines, ESC/POS bytes, and pictures for a Star |
| `internal/printer` | The printer over the network or USB, the simulated one, and none |
| `internal/store` | SQLite, where every durable rule is a transaction |
| `internal/station` | The print protocol: one printer job at a time. Watching the printer between them |
| `internal/notify` | Telling open streams to look again |
| `internal/announce` | Lets devices find a station that isn't on an Android device (mDNS) |
| `internal/auth` | Codes, the station's certificate and check, rate limits |
| `internal/api` | The HTTPS endpoints |

As a program it is one static binary with no C code (`modernc.org/sqlite`), so it builds for any
system from any other. Inside the app SQLite is the C original (`mattn/go-sqlite3`), as Android
ends apps that make some of the system calls the translated one makes. The database uses write-ahead logging with
`synchronous=FULL`, so a committed order is on storage before the first byte goes
to the printer.

### Database versions

The schema is a series of numbered SQL files in `internal/store/migrations`, built
into the program and applied when it starts, much as Flyway does:

- `schema_history` records each one's version, name, checksum, time and how it was
  applied. A database from before that table existed is compared with version 1 and
  recorded as `baseline`.
- On every start, the files already applied must still match their checksums (line
  endings don't count). If one was edited or is missing, or the database is newer
  than the program, the station stops and changes nothing.
- Before upgrading a database, it writes `station-before-vN.db` beside it. No copy, no
  upgrade.
- All that are pending run in one transaction that ends with a foreign key check, so
  a failure or a power cut leaves the old database.
- They only go forward. The way back is the copy.

To change the schema, add the next file, such as `V4__what_it_does.sql`, and never
edit one that has been released. SQLite can't switch foreign keys off inside a
transaction, so rebuild a table that others refer to with care.

### Settings and commands

A setting comes from a flag, or else from the environment, or else from the `station.conf` of an
installed station (`/etc/orderpad-station`, or `ProgramData\Order Pad Station` on Windows). That file counts only
when neither a flag nor the environment names a data directory, so a container, or a station run
by hand, never picks up an installed one's settings.

The commands reach the running service through a Unix socket
in its data directory, so only someone with a shell on the station can use them.
The socket also stops a second station from using the same data.

As a service, the station runs under an account of its own with few rights, `NT SERVICE\OrderPadStation`
on Windows and `orderpad-station` on Linux. On Windows, where file modes mean nothing,
`service install` closes the folder to everyone but administrators and that account, and refuses a
folder that someone else made there first. Both systems give a print that has started 150 seconds to finish;
Windows is asked for them before it shuts down, as it otherwise waits only seconds.

A backup is first written inside the data directory, and the command copies it on to where it
was asked for, as a service may not be allowed to write there.

## Android app (`android/`)

| Package | Holds |
| --- | --- |
| `domain` | Menu, draft edits, limits, names, tally (no Android) |
| `host` | This device as a station: the built-in one, its printer, and other devices finding and joining it |
| `station` | `Station`, the one owner of the draft and of the talk with the station; the HTTPS client, pinning, sign-in and the files on the device |
| `printing` | Only the paper lines the station sends back for previews |
| `ui` | Compose screens that show `StationState` and call `Station` |

`Station` lives as long as the process, so rotating or recreating the screen never
interrupts or repeats a print. Only a button press sends a print.

On the device, in the app's private files:

| File | Holds |
| --- | --- |
| `draft.json` | The order being built, the print request waiting for an answer, and an order started while that one was being sent |
| `station-cache.json` | The last menu and state, so the order can be edited while disconnected |
| `station-link.json` | The joined station's address and pinned key, and the token, encrypted with an Android Keystore key. After signing out, only the address |
| `mode.json` | Whether this device uses its own station or one it joined. Without it, an Android device that has a `station-link.json` joined one |
| `own-link.json` | The same as `station-link.json`, for its own station |
| `host.json` | Its own station's printer, its name for others, and whether it serves them |
| `station/` | Its own station's database, key and certificate |

Each is written beside and then renamed. A damaged draft is set aside, and the app
says so.

## An Android device as the station

```
Host device:   screen -> Station -> HTTPS on loopback -> built-in station -> SQLite
                                                              |-> network printer (port 9100)
                                                              '-> USB printer, through Android
Other devices: screen -> Station -> HTTPS on the Wi-Fi -------^   (only while it serves others)
```

- **The host's screen is an ordinary signed-in device.** Recovery from lost answers, the live
  stream and never printing twice are the same code everywhere. It signs in with a code made
  inside the app, which never shows.
- **One host, no takeover.** Devices don't copy each other's records. While the host is away the
  others keep their draft and wait.
- **Nothing switches by itself.** An Android device that was signed out gets the join screen and doesn't
  become a host, or orders would split in two without anyone noticing. Changing station is
  refused while a print is unanswered, unknown or saved but not printed. Only a station that
  can't be reached may be left then; the order stays on screen as a new one, with a warning to
  look at the paper.
- **Printer.** The conversation with the printer (`internal/printer/exchange.go`) is the same over
  USB and the network. For USB, Kotlin only moves bytes, and says whether the printer is a Star,
  which has [its own conversation](#a-star-over-usb). A new printer takes over between two
  prints, never during one. To devices, USB and no printer have the kind `null`, as an older app
  can't read a new name.
- **Serving others** is off until it is asked for: the station then listens on loopback only.
  Port 8443 opens with a foreground service, whose notification says so, which keeps the app
  and the Wi-Fi awake. It starts only while the app is on screen.

### Finding and joining

Android's network service discovery (mDNS) stands in for Bluetooth:

| Announced as | When | For |
| --- | --- | --- |
| `_orderpad-join._tcp` | The 5 minutes after **Let a device join** | The list on the join screen |
| `_orderpad._tcp` | While it serves others | Devices that already joined, to follow it to a new address |

Both carry the host's name and the first 16 characters of its key's fingerprint, and never the
code. **Anyone on the network can claim any name**, so neither is trusted. The code on the host's
screen is the station check and the sign-in code in one: the app checks the station's key
against the first 8 characters before it sends the other 10. A joined device that lost its host
tries the announced address the same way as **Change address**, where only the pinned key counts.

A station that isn't on an Android device announces the same, if it was given a name
(`internal/announce`). It can be joined while the last code it gave out is unused: for 5 minutes,
or until an Android device joins, the code is cancelled or another takes its place. It only announces
private IPv4 addresses that it listens on, each on its own network.

On a host device each code works once and is replaced when used. It is cancelled when the time is up or on
**Stop**. The code reaches the screen by a direct call in the app: no request can ask for one, so
`POST /codes` still only prints.

## Where things run

Each part knows the next only by an address, so any of them can move:

| Part | Runs | Is told |
| --- | --- | --- |
| Android app | On the device, installed by cable | The station's IP address or hostname, in the app |
| Station | As a service on Windows or Linux (`server/deploy`), in a container (`server/Dockerfile`, `compose.yaml`), as a plain program, or in the app of one of the devices | The printer's IP address or hostname, and where to listen, in its settings. In the app: **Order tools** |
| Database | Inside the station: an SQLite file in its data folder | Nothing |
| Printer | On the network, or on the USB port of an Android device that is the station | Nothing |

The database isn't a container of its own, because it isn't a service: a committed order must
be on storage before the first byte goes to the printer, and SQLite does that without another
program or connection that can fail in between.

The station's identity is its key, not its address. That is why the app can follow it to a new
address without signing in again: **Change address** opens a pinned connection there, reads
`/v1/health` without the token, and keeps the address only if the pinned key answered. It takes
its turn with prints, and settles one still waiting for its answer at the new address. It
also means that TLS has to reach the station itself, not end at a proxy in front of it.

## API

HTTPS under `/v1`. Every request except `health` and `pair` carries
`Authorization: Bearer <token>`. Errors are
`{"error":{"code","message"}}`: `invalid` (400), `unauthorized` (401), `bad_code`
(403), `refused` (409), `limited` (429), `problem` (500).

| Endpoint | Purpose |
| --- | --- |
| `GET /health` | Alive and version |
| `POST /pair`, `POST /unpair` | Spend a code for a token; sign this device out |
| `POST /codes` | Print a sign-in slip, which ends the code before |
| `GET /state` | Menu, next number, Today, this device's last order and attempts, and the printer as last seen. `check=true` asks the printer now |
| `GET /orders` | This device's latest 50 orders with their attempts, newest first |
| `POST /orders` | Save, number and print once |
| `POST /orders/resolve` | What became of a request that got no answer |
| `POST /orders/{id}/reprint`, `POST /attempts/{id}/acknowledge` | Reprint; "I checked the output" |
| `GET /events` | The queue and the printer's state as a live stream, below |
| `PUT /queue` | Switch the queue on or off for every device |
| `POST /queue/done`, `POST /queue/reopen` | Take orders off the queue; put them back. Both take a list and are safe to repeat |
| `POST /preview`, `GET /orders/{id}/paper` | Paper lines for the screen |
| `POST /printer/test` | Test slip |
| `/menu/choices…`, `POST /tally/reset`, `POST /numbers/reset` | Menu edits and resets |
| `POST /sim` | Printer faults. 404 unless the printer is the simulated one |

## The queue

Tickets never change. An order is done when it has a row in `order_done`; putting it
back deletes the row. `ticket.queued` records whether the queue was on when the order
was saved. The queue is every device's queued tickets since 4:00 AM that aren't done,
in the order they were saved, plus the last 8 done. Switching it off only hides them.
Reprints and resets don't touch it, and nothing about it reaches the printer.

## The printer's state

The station watches the printer, so devices don't have to. While a device is listening
it asks for the printer's status 3 seconds after the last answer, and at once when a
device connects or a print ends. It opens one short connection each time, however many
devices there are, and never prints. With no device listening it leaves the printer
alone. Changes go to every device over the live stream and into the station's log.

A print waits for a check in progress, and no check starts during a print. The printer
is still asked right before every print, whatever was last seen.

The device also reads `GET /state` every 30 seconds, or every 10 without a stream or
with a print to settle, and at once when the stream is lost. That brings the rest: the menu, Today and the next number. The
station answers it from what it last saw, unless that is over 15 seconds old. **Check
printer** asks the printer itself.

## The live stream

`GET /events` sends server-sent events:

- A `queue` event holds the **whole** queue: one on connecting, then one after each
  committed change. A device that dropped off the Wi-Fi misses nothing, and a slow one
  skips to the newest. Telling the streams never makes an order or a print wait.
- A `printer` event holds the printer's state, in the same way.
- A `ping` goes out after 15 quiet seconds. The app takes 45 seconds of silence as a
  lost connection, keeps the last list with **Done** disabled, and tries again after
  1 second, then up to every 5.
- The ordinary request timeouts are lifted for this one address. Each write gets 10
  seconds instead.
- Each device has one stream; a new one replaces it. It ends when the device is signed
  out, and when the station stops.
- The stream knows the device's clock from its request, so the queue starts the new
  day at 4:00 AM by itself.

The app listens while it is on screen, whichever view is showing. A 404 means the
station is older and has no queue, so the app doesn't offer it.

## Never print twice

One press of **Print order**:

1. **Device:** writes the draft ID and attempt ID to `draft.json`. If that fails,
   nothing is sent.
2. **Station:** checks the ticket fits, then that the printer is ready. A problem
   here uses no order number.
3. **Transaction `submit`:** takes the next number, writes the immutable ticket and
   a *pending* attempt.
4. **Transaction `claim`:** marks that attempt claimed, once. Only the winner sends.
5. **Send**, outside any transaction. A print that has started is finished even if
   the device disconnects.
6. **Transaction `finish`:** records `accepted`, `failed` or `unknown`, once.

The next order can be started while one is being sent. It has its own draft ID, and
until the answer arrives `draft.json` still names the sent order as the current one,
with the next one behind it. If the sent order was refused, failed, or its outcome is
unknown, it returns to the screen and the next one waits until it is done with. A
second **Print order** does nothing until the first is settled.

A repeated draft ID or attempt ID returns the stored result and sends nothing. When
the station starts, any attempt still pending becomes `unknown`.

When an answer is lost, the device locks the order and calls `resolve` with the
attempt ID. If the station never received it, `resolve` **voids** that ID in the
same transaction, so a copy of the request still travelling can never print later,
and the draft is unlocked. Otherwise the device shows the stored result.

## What "Sent to printer" means

| Situation | Result |
| --- | --- |
| All bytes sent, then the printer answers `GS r 1` with paper present | `accepted` |
| All bytes sent, printer has no readable status | `accepted`, shown as "check the paper" |
| Not ready before sending, or the connection fails before any byte | refused or `failed`, nothing sent |
| A send fails or times out, or no confirmation arrives | `unknown` |

The printer answers `GS r 1` only after processing what came before it. That is
good evidence, but it is not proof of what is on the paper.

### A Star over USB

A real one has printed, confirmed its prints and reported an open cover (2026-12-29). The other
faults have only been tried against a pretend printer. The commands are from
[Star's specification](https://www.starmicronics.com/support/Mannualfolder/star_graphic_cm_en.pdf);
its closed library isn't used. `internal/ticket/raster.go` draws the same paper lines as
black-and-white pictures, `star.go` there encodes them, and `internal/printer/star.go` talks.

| `GS r 1` on the Epson | On the Star |
| --- | --- |
| Answered once the job is processed | `ETB` raises a counter once the job is printed. The station asks for the status until the counter shows it |

- **The counter can't be mistaken for an earlier print's.** Before each job the station starts it
  over and raises it to a number that an earlier print, still ending, couldn't show. A printer
  that doesn't get there is busy, and is sent nothing.
- **A stopped print doesn't finish later.** The job is sent as a document: after an error, such as
  an open cover, the printer discards the rest of it. The `ETB` is inside, so a discarded job never
  counts as printed.
- **An answer that isn't understood** is no answer: nothing is printed, and staff see the bytes.

## Trust on a shared Wi-Fi

- **The printer is fenced off.** Its port 9100 and settings page accept anyone, so
  only the station should be able to reach it. The [router](ROUTER.md) scripts set that up;
  elsewhere it is up to the network.
- **HTTPS, pinned.** The station makes its own key and certificate on first start.
  The code that the person types starts with the station check (8 characters derived from
  the key with 600,000 rounds of PBKDF2). The app reads the station's key, compares,
  and only then sends the rest. From then on it accepts that key and no other. The
  certificate's dates are fixed far apart, because the station may have no clock
  of its own.
- **Codes** are 10 characters, single use, good for 5 minutes by the station's
  uptime, and are forgotten on restart. A station's new slip ends the one before.
- **Joining is seen.** The live stream names the devices that are signed in, and each app shows a
  message about one that wasn't there before.
- **Tokens** do not expire. The station stores only their hashes.
- **Guessing** is limited to 5 failed sign-ins per address, and 100 in all, per 15
  minutes. Requests are limited to 64 KiB and have timeouts.
- The station isn't meant to face the internet. Run by hand it listens on this computer only;
  the container serves whatever `ORDERPAD_PUBLISH` says.
- Behind Docker's network the station may see every device as one address, and then they
  share the limit of 5 failed sign-ins.

Orders and attempts are recorded under the device that made them. Order numbers,
the menu and Today are shared. While the queue is on, every signed-in device sees all
of the day's open orders and the last 8 done, with their names.

## Time

The station's clock cannot be trusted: at an event with no internet nothing sets it. Order
times and Today (which starts at 4:00 AM) come from the **device's** clock and time zone,
sent with each request.

## The kitchen ticket

It is laid out to be hard to misread at a glance:

- White on black in the order means a topping is left off, one tag each. A ticket with
  none is all con todo. The only other use is the **REPRINT** warning above the order.
- **PLAIN** is spelled out below its tag, since it could be taken for "regular".
- Sides are as large as tacos and start with a plus. A plate without any says nothing,
  so **NO** always means a topping.
- **COOK** totals each protein, and how many plates get each side. Its narrow type
  keeps it from looking like tacos to build. It is left out when it would only repeat
  the order: one plate, with each protein on one row.
- A customer name prints in full: as large as the number when it fits on one row, a size
  smaller on up to two rows, and otherwise narrow, so it can't outweigh the order.
- The last lines repeat the number and count, so a ticket cut short is noticed.

The app only draws the lines it is sent, so a layout change needs no app update as long
as it keeps to the existing fonts, sizes and alignments.

## Text on paper

Code page WPC1252, so José, Muñoz and Peña print directly. A character the code
page lacks loses its accent if that leaves a printable letter, and otherwise prints
as `?`. Control and invisible characters are removed, so a name cannot send printer
commands.

## Records and retention

Orders, attempts and the menu stay in the station's database. Nothing is deleted
automatically, sent to a cloud or written to logs. Customer names are in that
database, on paper, and on the device in its draft and cached state.

## Brand assets

The header logo is copied from the web reference (`static/logo-white.png`). The launcher
icon is the white wordmark (`madres_white_text_only.png`) on the header brown. The font is the Latin subset of Jost from the
`@fontsource/jost` package, converted from WOFF to TTF, under the SIL Open Font
License ([android/licenses/Jost-OFL.txt](../android/licenses/Jost-OFL.txt)).
