# Hardware test sheet: SM-P610 + GL-MT3000 + TM-T88V

**Nothing here has been run on this set of equipment,** except what is ticked under
[An Android device as its own station](#an-android-device-as-its-own-station), which needs no router. No check may be marked from
the emulator, the simulated printer, the container test or a station running on a
computer.

| | |
| --- | --- |
| Tester / date | |
| Android device and version | |
| APK installed and version | |
| Router firmware (`cat /etc/glversion`) | |
| Station version (`orderpad version`) | |
| Printer DIP switch 2-1 (must be ON; OFF as delivered) | |
| Paper width (assumed 80 mm) | |

## Router install

- [ ] `install.sh` finishes and prints the station check.
- [ ] `printer-network.sh` shows its plan; `apply`, then reboot.
- [ ] The device and a laptop still join the Wi-Fi and reach `192.168.8.1`.
- [ ] The printer gets `192.168.192.168` (`ping` it from the router).
- [ ] From a laptop on the Wi-Fi, `192.168.192.168` port 9100 and its settings page **cannot** be reached.
- [ ] From the same laptop, `https://192.168.8.1:8443/v1/state` is refused without a sign-in.
- [ ] From the internet side of the router (WAN), port 8443 cannot be reached.
- [ ] Router powered off and on: the station is running again without anyone signing in to the router.
- [ ] Router and printer powered on at the same moment: the printer is reachable.

## Sign-in

- [ ] `orderpad access mint` prints a slip with one code of 18 characters.
- [ ] The device finds the station by name while that code is unused, and not after `orderpad access cancel`.
- [ ] A code with its first characters wrong is refused, and the right one still works afterwards.
- [ ] An Android device that is signed in already says who joined.
- [ ] The device signs in, and stays signed in after a reboot of both.
- [ ] `orderpad access revoke` sends the device back to sign-in with its order intact.
- [ ] **Change address** to the station's hostname, then back to its IP address: still signed in, order kept.
- [ ] A new build installed by cable (`adb install -r`) keeps the sign-in and the order in progress.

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
- [ ] Ticket: 5 tacos, 2 plates. COOK: 3 Asada, 2 Chicken, and 1 Grilled onions. Plate one: 2 Asada con todo, 1 Asada **NO ONION**, + Grilled onions. Plate two: 2 Chicken **PLAIN**, with the three toppings to leave off spelled out, and no sides.
- [ ] Only **NO ONION** and **PLAIN** are white on black, and the large letters have smooth edges.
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
- [ ] Device's Wi-Fi turned off during a print: **Waiting to hear**, then the saved result.
- [ ] Router unplugged during a print: the same, and **Outcome unknown** once it is back.
- [ ] App force-closed during a print: the order comes back with the result.
- [ ] Device rebooted with an order half built: the order is still there.

## An Android device as its own station

These need no router: the device, the printer and a USB-C (OTG) adapter, and a second device or
phone for the part on joining. A printer with an Ethernet board must first be
[fixed to USB](../README.md#set-up-the-printer). Ticked on 2026-12-28 with a debug build;
the second device was a Galaxy S10e with Android 12. The ticked checks on joining and on the new
address don't depend on the printer, which was simulated for them.

- [x] A new installation opens on the order screen and says **No printer yet**.
- [x] Plugging in the printer offers it by name. **Allow USB access** works, and the test slip prints and cuts.
- [ ] After unplugging and plugging in again, it prints, at most after allowing access again.
- [x] Cover open: refused, order kept, no number used.
- [ ] Out of paper: the same.
- [ ] USB cable pulled during a long print: **Outcome unknown**, and nothing prints by itself once it is back.
- [ ] The same printer over the network: the test slip prints.
- [x] **Let a device join**: the second one lists it by name within a few seconds.
- [x] A wrong code is refused. The right one signs in, and the first device says who joined.
- [x] After **Stop**, it is gone from the list and the code no longer works.
- [ ] After 5 minutes: the same.
- [ ] Orders from both print in turn, with one sequence of numbers, and both show the queue.
- [ ] With the first device's screen off for 15 minutes, on battery, the second still prints.
- [x] The first device gets another IP address: the second finds it by itself, still signed in.
- [ ] The second joins over the first one's hotspot.
- [ ] An Android device signed in to a station before the update is still signed in to it afterwards.

## A Star TSP143IIIU over USB

On an Android device that is its own station, with **USB cable** chosen. After each fault, confirm
**nothing printed by itself**. Ticked on 2026-12-29 after a short first try with the SM-P610;
what wasn't noted then is left open.

- [x] A ticket prints and looks right, and the app says it was sent.
- [x] Cover open: the app says so.
- [ ] Plugging in the printer offers it by name, and the state says **Ready**. If not, note the message, with its numbers.
- [ ] The test slip prints, whole and centered, and cuts. Accents are right.
- [ ] An order with **Customer copy** on: two pieces of paper, both cut. Time from tap to cut: ______
- [ ] A long name, and an order with several plates.
- [ ] Two orders in a row: each prints once.
- [ ] Printing with the cover open: refused, order kept, no number used.
- [ ] Out of paper: named, and the same.
- [ ] Cover opened during a long print: **Outcome unknown**. Closing it prints nothing more.
- [ ] Paper runs out during a long print: the same.
- [ ] USB cable pulled during a long print: **Outcome unknown**. Once back, the next order prints right, or say whether the printer must be turned off and on.
- [ ] Printer turned off and on between two orders: the second prints.
- [ ] The Epson over USB still prints a test slip.

## Order Pad Station on a computer

These need no router: a Windows or Linux computer with [Order Pad Station](STATION.md#order-pad-station)
installed, the device, and the Epson on the same network.

| | |
| --- | --- |
| Computer and its system | |
| Station version (`orderpad-station version`) | |

- [ ] The installer's own screens ask for the printer and the name, and the station starts.
- [ ] The device finds it by name and signs in, with the computer's firewall on.
- [ ] An order prints and is cut, and shows in **Recent**.
- [ ] The computer is restarted: the station answers before anyone signs in to it.
- [ ] The computer is shut down while a ticket prints: the ticket is whole, and after a start the order isn't printed again.
- [ ] A newer version is installed over it: the device is still signed in, and the orders are there.
- [ ] Moved to a second computer with a backup: the device uses it after **Change address**.

## Endurance

- [ ] 20 consecutive orders: 20 tickets, numbers in sequence, none missing or doubled.
- [ ] One hour or more at event brightness with periodic prints.

| Battery at start | Battery at end | Duration | Orders printed |
| --- | --- | --- | --- |
| | | | |

## Notes

