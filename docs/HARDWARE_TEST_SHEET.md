# Hardware test sheet: SM-P610 + GL-MT3000 + TM-T88V

**Nothing here has been run on this set of equipment.** No check may be marked from
the emulator, the simulated printer, the container test or a station running on a
computer.

| | |
| --- | --- |
| Tester / date | |
| Tablet Android version | |
| APK installed and version | |
| Router firmware (`cat /etc/glversion`) | |
| Station version (`orderpad version`) | |
| Printer DIP switch 2-1 (must be ON; OFF as delivered) | |
| Paper width (assumed 80 mm) | |

## Router install

- [ ] `install.sh` finishes and prints the station check.
- [ ] `printer-network.sh` shows its plan; `apply`, then reboot.
- [ ] The tablet and a laptop still join the Wi-Fi and reach `192.168.8.1`.
- [ ] The printer gets `192.168.192.168` (`ping` it from the router).
- [ ] From a laptop on the Wi-Fi, `192.168.192.168` port 9100 and its settings page **cannot** be reached.
- [ ] From the same laptop, `https://192.168.8.1:8443/v1/state` is refused without a sign-in.
- [ ] From the internet side of the router (WAN), port 8443 cannot be reached.
- [ ] Router powered off and on: the station is running again without anyone signing in to the router.
- [ ] Router and printer powered on at the same moment: the printer is reachable.

## Sign-in

- [ ] `orderpad access mint` prints a slip with a code and station check.
- [ ] A wrong station check is refused and the code still works afterwards.
- [ ] The tablet signs in, and stays signed in after a reboot of both.
- [ ] `orderpad access revoke` sends the tablet back to sign-in with its order intact.

## App updates

- [ ] `install.sh` with a full package: `logread -e orderpad` says it is handing out the app.
- [ ] A tablet with an older build shows a dot on the gear within a minute, and **App update** in **Order tools**.
- [ ] The first **Install update** leads to Android's switch for installing apps; after allowing it, the next one asks to confirm.
- [ ] The app updates, comes back (by itself or from its icon), is still signed in and has the order that was in progress. An order then prints.
- [ ] Note how long the download took, and anything else Android asked (such as Play Protect): ______
- [ ] A package signed with another key is refused, and the app says so.

## Paper

- [ ] Test slip prints, says **TEST — DO NOT PREPARE** and cuts.
- [ ] `José`, `Muñoz` and `Peña` print with correct accents, on screen and on paper.
- [ ] Columns line up; nothing wraps oddly or is clipped at the edges.
- [ ] Ticket text is readable at arm's length, including exceptions such as **NO ONION**.
- [ ] A long ticket (several plates, 100 tacos) is complete and readable.

## Worked example

On a fresh install numbering starts at #0001. The brief writes this case as #0043;
use whatever number is next and write it here: ______

- [ ] Tap **Asada** three times. Open the line, choose **Just 1**, remove **Onion**.
- [ ] Add **Grilled onions** to plate one.
- [ ] **+ New plate**, add two **Chicken**, set the plate to **Plain**, no sides.
- [ ] Name `José`, **Customer copy** on. Press **Print order** once.
- [ ] One job, **two cuts**, pickup slip first with no food details.
- [ ] Ticket: 5 tacos, 2 plates, 3 Asada, 2 Chicken. Plate one: 2 Asada CON TODO and 1 Asada NO ONION, with grilled onions. Plate two: 2 Chicken PLAIN, NO SIDES.
- [ ] Start a new draft with one **Chorizo**. Rename **Chicken** to **Pollo** in **Edit menu**.
- [ ] **Customer copy** is still on. Turn it off and reprint the last order: still **two cuts**, as it printed the first time, with the **REPRINT** warning on the ticket, label still **Chicken**, same number, time and ticket ID.
- [ ] **Customer copy** is still off, and the Chorizo order prints with **one cut**.
- [ ] Before the Chorizo order is printed, Today still counts 5 (from an empty tally), and the reprint left that draft untouched.
- [ ] The next new order takes the next number.
- [ ] Tap **Recent** and reprint the order before last: its own number and **REPRINT** on paper, and the button at the top right still names the newest order.
- [ ] Rename **Pollo** back to **Chicken**.

## Interruptions

After each, confirm **nothing printed by itself**.

- [ ] Cover open before printing: refused, order kept, no number used. Closing the cover prints nothing.
- [ ] Out of paper before printing: refused, order kept, no number used.
- [ ] Paper runs out during a long print: **Outcome unknown** or a clear warning to check the paper.
- [ ] Printer cable pulled during a long print: **Outcome unknown**.
- [ ] Tablet's Wi-Fi turned off during a print: **Waiting to hear**, then the saved result.
- [ ] Router unplugged during a print: the same, and **Outcome unknown** once it is back.
- [ ] App force-closed during a print: the order comes back with the result.
- [ ] Tablet rebooted with an order half built: the order is still there.

## Endurance

- [ ] 20 consecutive orders: 20 tickets, numbers in sequence, none missing or doubled.
- [ ] One hour or more at event brightness with periodic prints.

| Battery at start | Battery at end | Duration | Orders printed |
| --- | --- | --- | --- |
| | | | |

## Notes

