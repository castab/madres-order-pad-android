# Hardware test sheet: SM-P610 + TM-T88V

**Nothing here has been run.** No check on this sheet may be marked from the
emulator, the simulated printer or the bridge's dry run.

| | |
| --- | --- |
| Tester / date | |
| Tablet Android version | |
| APK installed (`usbRelease` or `usbDebug`) and version | |
| Paper width (assumed 80 mm) | |

## Connection

- [ ] Plugging in the printer offers USB access (or to open the app), and allowing it shows **Printer ready**.
- [ ] Denying access leaves the draft editable and uses no order number.
- [ ] **Check printer** reports status (cover, paper), not "doesn't report status".
- [ ] The tablet shows charging while the printer is connected, as in the owner's earlier test.
- [ ] Airplane mode, cold boot: the app opens and prints.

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
- [ ] Turn **Customer copy** off and reprint the last order: **one cut**, **REPRINT** warning, label still **Chicken**, same number, time and ticket ID.
- [ ] Today still counts 5 (from an empty tally), and the Chorizo draft is untouched.
- [ ] The next new order takes the next number.
- [ ] Rename **Pollo** back to **Chicken**.

## Interruptions

After each, confirm **nothing printed by itself**.

- [ ] Cover open before printing: refused with the cover message, draft kept.
- [ ] Out of paper before printing: refused with the paper message, draft kept.
- [ ] Paper runs out between the pickup slip and the ticket: **Outcome unknown**.
- [ ] Cable pulled during a long print: **Outcome unknown**, and it survives an app restart.
- [ ] Unplug and replug: the printer is ready again without reinstalling or rebooting.
- [ ] App force-closed during a print: **Outcome unknown** on reopening.
- [ ] Tablet rebooted: draft, menu, numbers and tally are as they were; USB access still works or is re-offered.

## Endurance

- [ ] 20 consecutive orders: 20 tickets, numbers in sequence, none missing or doubled.
- [ ] One hour or more at event brightness with periodic prints.

| Battery at start | Battery at end | Duration | Orders printed |
| --- | --- | --- | --- |
| | | | |

## Notes

