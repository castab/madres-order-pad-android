# Operator checklist

For an event. The station keeps the orders and prints them; the device takes them. Here the
station runs on the [travel router](ROUTER.md). If yours is
[Order Pad Station on a computer](STATION.md#order-pad-station), bring that too, on the same network as
the device and the printer. Keep it on and awake, and where this page says to check the router, check
that computer.

**With an Android device as the station,** you need no router: plug the printer into that device, or put
both on one Wi-Fi. Keep it switched on and charged, as the other devices depend on it. See
[Station on an Android device](STATION.md#station-on-an-android-device). Where this page says to check the
router, check that device.

## Before leaving

- [ ] Router and its power supply or power bank, printer and its power supply, and
      an Ethernet cable packed.
- [ ] Spare 80 mm paper rolls packed.
- [ ] Device charged, and set to the correct date, time and time zone (tickets and
      **Today** follow the device's clock).
- [ ] If the device has never signed in, or was signed out: a sign-in code.

## At the table

1. Cable the printer to the router's **LAN** port. Load paper.
2. Power the router, wait about a minute, then power the printer.
3. Join the device to the router's Wi-Fi and stay on it, even though it says there
   is no internet.
4. Open **Madres Order Pad**. The chip in the top bar should say **Printer ready**.
5. Tap the gear at the top right to open **Order tools**, then **Print test slip**.
   It says **TEST — DO NOT PREPARE**. Check that it printed and cut.
6. If this is a new event, also in **Order tools**: **Reset Today's tally** and, if
   you want to start at #0001 again, **Reset order numbers**. The two are separate.

A yellow **SIMULATED PRINTER** bar means the station is running without a real
printer: nothing will print.

## Each order

1. Tap a protein once per taco.
2. To change toppings, tap the line. Choose **All** or **Just 1** when asked.
3. Add sides. Use **+ New plate** for another plate.
4. Add a name to call out, or leave it blank and call the number.
5. **Print order**. The ticket goes to the cook. You can start tapping the next
   order right away.

New tacos go on the highlighted plate. Changing anything on another plate makes that
one the highlighted plate.

**Customer copy** is a switch that stays as you leave it. Turn it on when it gets
busy and you stop asking for names: every order then also prints a numbered slip
for the customer. Turn it off when things slow down.

Removed the wrong line, or changed the toppings of too many tacos? Tap **Undo** in the
message at the top. To start the whole
order over, tap **Clear** beside **This order**; it asks first, and nothing prints.

The screen stays on while the app is showing, so keep the device charged. Press the
power button when you're done.

## The order queue

For whoever is cooking or handing out. Switch it on in **Order tools > Order queue**;
it comes on for every device. Then use **Order | Queue** at the top of the screen.

- New orders appear on their own, oldest first. The time waiting turns yellow at 5
  minutes and red at 10.
- Tap **Done** when an order goes out. Tapped the wrong one? Tap **Undo** in the message
  at the top, or beside the order in **Recently done** along the bottom. Swipe that row
  sideways for older ones; it keeps the last 8.
- "Not printed" on a card means the cook has no ticket for it.
- Only orders sent while it is on join it, so you can start partway through the day.
- Switched it off by mistake? Switch it on again: unfinished orders come back. Any sent
  in between don't; find those in **Recent**.
- **!** beside **Order** means that device's last order needs attention: flip back to it.

## When something goes wrong

| On screen | Do this |
| --- | --- |
| **Can't reach station** | Check the device is on the router's Wi-Fi and the router has power. **Try again**. The order stays on the device. If the station has a new address: **Order tools > Station > Change address**. |
| "Reconnecting to the station…" on the queue | The list may be out of date, and **Done** waits until it is back. Check the Wi-Fi and the router. |
| **Cover open** or **Out of paper** | Fix it. The warning clears by itself in a few seconds, then **Print order** again. |
| "The printer didn't answer…", or the printer isn't ready | Check the printer's power, cable, cover and paper. Then **Check printer**, then **Print order** again. |
| **"This order was not sent"** | It came back in place of the order you had started, which is kept. Tap **Print order** to try again, or **Change this order**. Your next order returns after it. |
| **Waiting to hear from the station** | The order may have printed. Look at the paper. Leave the order; the device asks again, or tap **Ask again**. |
| **"#NNNN is saved but was not printed"** | Fix the printer, then **Reprint saved order**. **New order** drops it from the screen; the tacos stay in Today. |
| **"Outcome unknown"** | **Look at the printer first.** Tick **I checked the output**. If the ticket is missing or cut off, **Reprint**; if it is complete, choose **New order** or **Continue without reprinting**. |
| Customer or cook lost a ticket | **Reprint #NNNN** at the top right prints the last order again, marked **REPRINT**, with a customer slip if it had one the first time. For an older one, tap **Recent**, find it by number or name, and tap **Reprint** beside it. |
| Someone asks what was on an order | **Recent**, then tap the order to see its plates and sides. It lists the last 50 sent from this device since it was signed in. |
| "Plate N has sides but no tacos" | Nothing was printed. Add tacos to that plate or remove it, then **Print order** again. |
| "Saving needs attention" / **Retry saving** | The device couldn't save the order being built. Tap **Retry saving**. |
| **No printer yet** | This device is its own station. **Choose printer**, then pick how it is connected. |
| **Allow the USB printer** | Tap **Allow USB access**, then **OK** in Android's question. |
| An Android device that joined another can't reach it | Check that the other device is on, has the app open and is on the same Wi-Fi. |
| The **Join a station** screen | The station signed this device out. Sign in with a new code; the order is still there. Don't choose **Use this device by itself** unless you mean to: its orders are then apart from the others'. |

The device and station never send a print again by themselves. The printer can
still finish one it was already given: if the cover is opened or the paper runs out
**during** a print, the rest may come out once you fix it. Look before reprinting.

## After the event

- Note the **Today** totals if you want them; they restart at 4:00 AM.
- Orders are on the router, or on the device that is the station: uninstalling the app there
  erases them. For the router: A factory reset erases them; back it up first if you
  want to keep them (see [the router guide](ROUTER.md)).
- Unplug the printer before the router, or leave both off.
