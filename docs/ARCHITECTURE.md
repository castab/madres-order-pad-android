# Architecture

Two programs. The **station** owns everything that must be true once: the
database, order numbers, the menu, Today's tally, the ticket layout and the
printer. The **tablet** owns the order being built, and nothing else that lasts.

## Station (`server/`)

| Package | Holds |
| --- | --- |
| `cmd/orderpadd` | The service, and the `access` and `backup` commands |
| `internal/order` | Menu rules, limits, names, validation, tally, the 04:00 business day |
| `internal/ticket` | Ticket and slip layout, paper lines, ESC/POS bytes |
| `internal/printer` | The network printer and the simulated one |
| `internal/store` | SQLite, where every durable rule is a transaction |
| `internal/station` | The print protocol: one printer job at a time |
| `internal/auth` | Codes, the station's certificate and check, rate limits |
| `internal/api` | The HTTPS endpoints |

It is one static binary with no C code (`modernc.org/sqlite`), so it is built for
the router from Windows. The database uses write-ahead logging with
`synchronous=FULL`, so a committed order is on storage before the first byte goes
to the printer.

The `access` and `backup` commands reach the running service through a Unix socket
in its data directory, so only someone with a shell on the station can use them.
The socket also stops a second station from using the same data.

## Tablet (`android/`)

| Package | Holds |
| --- | --- |
| `domain` | Menu, draft edits, limits, names, tally (no Android) |
| `station` | `Station`, the one owner of the draft and of the talk with the station; the HTTPS client, pinning, sign-in and the files on the tablet |
| `printing` | Only the paper lines the station sends back for previews |
| `ui` | Compose screens that show `StationState` and call `Station` |

`Station` lives as long as the process, so rotating or recreating the screen never
interrupts or repeats a print. Only a button press sends a print.

On the tablet, in the app's private files:

| File | Holds |
| --- | --- |
| `draft.json` | The order being built, the print request waiting for an answer, and an order started while that one was being sent |
| `station-cache.json` | The last menu and state, so the order can be edited while disconnected |
| `station-link.json` | The station's address and pinned key, and the token, encrypted with an Android Keystore key |

Each is written beside and then renamed. A damaged draft is set aside, and the app
says so.

## API

HTTPS under `/v1`. Every request except `health` and `pair` carries
`Authorization: Bearer <token>`. Errors are
`{"error":{"code","message"}}`: `invalid` (400), `unauthorized` (401), `bad_code`
(403), `refused` (409), `limited` (429), `problem` (500).

| Endpoint | Purpose |
| --- | --- |
| `GET /health` | Alive and version |
| `POST /pair`, `POST /unpair` | Spend a code for a token; sign this tablet out |
| `POST /codes` | Print new sign-in slips |
| `GET /state` | Menu, next number, Today, this tablet's last order and attempts, printer |
| `GET /orders` | This tablet's latest 50 orders with their attempts, newest first |
| `POST /orders` | Save, number and print once |
| `POST /orders/resolve` | What became of a request that got no answer |
| `POST /orders/{id}/reprint`, `POST /attempts/{id}/acknowledge` | Reprint; "I checked the output" |
| `POST /preview`, `GET /orders/{id}/paper` | Paper lines for the screen |
| `POST /printer/test` | Test slip |
| `/menu/choices…`, `POST /tally/reset`, `POST /numbers/reset` | Menu edits and resets |
| `POST /sim` | Printer faults, only with the simulated printer |

## Never print twice

One press of **Print order**:

1. **Tablet:** writes the draft ID and attempt ID to `draft.json`. If that fails,
   nothing is sent.
2. **Station:** checks the ticket fits, then that the printer is ready. A problem
   here uses no order number.
3. **Transaction `submit`:** takes the next number, writes the immutable ticket and
   a *pending* attempt.
4. **Transaction `claim`:** marks that attempt claimed, once. Only the winner sends.
5. **Send**, outside any transaction. A print that has started is finished even if
   the tablet disconnects.
6. **Transaction `finish`:** records `accepted`, `failed` or `unknown`, once.

The next order can be started while one is being sent. It has its own draft ID, and
until the answer arrives `draft.json` still names the sent order as the current one,
with the next one behind it. If the sent order was refused, failed, or its outcome is
unknown, it returns to the screen and the next one waits until it is done with. A
second **Print order** does nothing until the first is settled.

A repeated draft ID or attempt ID returns the stored result and sends nothing. When
the station starts, any attempt still pending becomes `unknown`.

When an answer is lost, the tablet locks the order and calls `resolve` with the
attempt ID. If the station never received it, `resolve` **voids** that ID in the
same transaction, so a copy of the request still travelling can never print later,
and the draft is unlocked. Otherwise the tablet shows the stored result.

## What "Sent to printer" means

| Situation | Result |
| --- | --- |
| All bytes sent, then the printer answers `GS r 1` with paper present | `accepted` |
| All bytes sent, printer has no readable status | `accepted`, shown as "check the paper" |
| Not ready before sending, or the connection fails before any byte | refused or `failed`, nothing sent |
| A send fails or times out, or no confirmation arrives | `unknown` |

The printer answers `GS r 1` only after processing what came before it. That is
good evidence, but it is not proof of what is on the paper.

## Trust on a shared Wi-Fi

- **The printer is fenced off.** Its port 9100 and settings page accept anyone, so
  on the router it sits alone on the LAN port, with nothing forwarded to it.
- **HTTPS, pinned.** The station makes its own key and certificate on first start.
  The person types the station check from the slip (8 characters derived from the
  key with 600,000 rounds of PBKDF2). The app reads the station's key, compares,
  and only then sends the code. From then on it accepts that key and no other. The
  certificate's dates are fixed far apart, because the router has no clock of its
  own.
- **Codes** are 10 characters, single use, good for an hour by the station's
  uptime, at most 5 per request and 10 unused, and are forgotten on restart.
- **Tokens** do not expire. The station stores only their hashes.
- **Guessing** is limited to 5 failed sign-ins per address, and 100 in all, per 15
  minutes. Requests are limited to 64 KiB and have timeouts.
- The station listens on one address, by default the router's LAN address.

Orders and attempts are recorded under the tablet that made them. Order numbers,
the menu and Today are shared.

## Time

The router's clock cannot be trusted at an event with no internet. Order times and
Today (which starts at 4:00 AM) come from the **tablet's** clock and time zone,
sent with each request.

## Text on paper

Code page WPC1252, so José, Muñoz and Peña print directly. A character the code
page lacks loses its accent if that leaves a printable letter, and otherwise prints
as `?`. Control and invisible characters are removed, so a name cannot send printer
commands.

## Records and retention

Orders, attempts and the menu stay in the station's database. Nothing is deleted
automatically, sent to a cloud or written to logs. Customer names are in that
database, on paper, and on the tablet in its draft and cached state.

## Brand assets

The header logo is copied from the web reference (`static/logo-white.png`). The launcher
icon is the white wordmark (`madres_white_text_only.png`) on the header brown. The font is the Latin subset of Jost from the
`@fontsource/jost` package, converted from WOFF to TTF, under the SIL Open Font
License ([android/licenses/Jost-OFL.txt](../android/licenses/Jost-OFL.txt)).
