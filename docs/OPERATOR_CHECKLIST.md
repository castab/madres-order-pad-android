# Event checklist

Use one station for the whole event. It keeps the orders, assigns numbers and sends
tickets to the kitchen. Other devices join that station over the local network.

[Before leaving](#before-leaving) · [Setup](#at-the-table) · [Orders](#each-order) · [Queue](#the-order-queue) · [Troubleshooting](#when-something-goes-wrong) · [Closeout](#after-the-event)

## Before leaving

- [ ] While online, check for [app updates](../README.md#install-and-update-the-app)
      on every device. If you use a standalone station, update it first.
- [ ] Charge each device. Check the date, time and time zone. The device clock
      determines ticket times and the business day.
- [ ] Pack the printer, power supply, spare 80 mm paper rolls, chargers and
      the cables for your setup.
- [ ] Decide which device or computer runs the station. Bring a backup way
      to record orders if the printer or station fails.

| Setup | Bring and check |
| --- | --- |
| Android station with USB | USB cable and OTG adapter. To charge while printing, use a compatible powered hub. |
| Android station with a network printer | Local network, Ethernet cable for the Epson and the printer's address. |
| Order Pad Station | Station computer, power, local network and Epson Ethernet connection. Keep the computer awake. |
| Several ordering devices | A shared Wi-Fi network or hotspot that allows the devices to reach the station. |

Using the experimental [GL-MT3000 station](ROUTER.md)? Bring its power supply and
connect the Epson to the configured LAN port. Start the router before the printer.

## At the table

1. Load paper and connect the printer to the station or network. Power everything on.
   Keep the station running and connected to power throughout service.
2. For a shared setup, join the local Wi-Fi. Stay connected even if Android reports
   no internet. [Pair new devices](STATION.md#sign-devices-in) at the table.
   Each sign-in code works once and expires after five minutes.
3. On a new Android station, choose **Order tools → Printer**. Allow USB access
   if prompted. Check that all ordering devices use the intended station.
4. Look for **Printer ready**. A yellow **SIMULATED PRINTER** bar means no paper
   ticket will print. Switch to the real printer before taking orders.
5. Open **Order tools → Print test slip**. Confirm the printer prints and cuts
   a slip marked **TEST — DO NOT PREPARE**.
6. For a new event, record any totals you still need before using **Reset Today's tally**.
   Use **Reset order numbers** separately if you want the next order to start at #0001.
7. Choose whether to use **Customer copy** and the [order queue](#the-order-queue)
   before the first order.

## Each order

1. Tap a protein once per taco. Tap a line to change toppings for **All** or **Just 1**.
2. Add sides. Tap **+ New plate** for another person. New tacos go on the highlighted
   plate. Editing a different plate selects it.
3. Add a pickup name or leave it blank and call the order number. **Customer copy**
   prints a numbered slip for the guest and stays set between orders.
4. Tap **Print order** once. You can begin the next order while the station responds.
   If the previous order returns, resolve it first. The new draft waits for you.

Use **Undo** at the top to reverse a mistaken edit. **Clear** beside **This order**
asks for confirmation and clears the draft without printing.

## The order queue

Turn on **Order tools → Order queue** for the entire station. Switch between **Order**
and **Queue** without losing your draft. An **!** beside **Order** means the last order
on this device needs attention.

- Work from the oldest order down. Wait times turn yellow at 5 minutes and red at 10.
- A saved order can appear before the kitchen gets its ticket. Check the print status
  on the card. A **Not printed** order still counts in **Today**.
- Tap **Done** when handing out an order. To restore it for everyone, tap **Undo**
  at the top or in **Recently done**. Swipe through the last eight completed orders.
- Turning the queue off preserves unfinished orders for the same business day.
  **Mark all done** clears them. Orders sent while the queue is off still print and
  count toward the tally. Look for them in **Recent** on the device that sent them.

## When something goes wrong

**Check the paper before reprinting a ticket that may have started.** The app never
automatically sends a second print. The printer itself can finish a partial ticket
after you close the cover or replace the roll.

### Did the order print?

| Message | Next step |
| --- | --- |
| **Waiting to hear from the station** | Leave the order open. The device checks its status automatically. **Ask again** checks the same request. |
| **Outcome unknown** | Check the output and tick **I checked the output**. For a missing or incomplete ticket, choose **Reprint**. For a complete ticket, select **New order** or **Continue without reprinting**. |
| **#NNNN is saved but was not printed** | Fix the printer and choose **Reprint saved order**. **New order** leaves the saved order in the tally. |
| **This order was not sent** | Choose **Change this order** or **Print order** after fixing the problem. The next draft returns afterward. |
| Lost ticket | **Reprint #NNNN** prints the last order again, marked **REPRINT**, including any original customer copy. For an older order, use **Recent → Reprint**. |

### Printer and connection problems

| Message or symptom | Next step |
| --- | --- |
| **No printer yet** | This device hosts its own station. Tap **Choose printer** or join the station already in use. |
| **Allow the USB printer** | Tap **Allow USB access**, then **OK** in the Android prompt. |
| **Cover open**, **Out of paper** or no printer response | Check power, cable, cover and roll. Wait for the warning to clear or use **Check printer**. If the order was refused before printing, retry once ready. Otherwise use the table above. |
| **Can't reach station** | Check the station's power and network. For an Android host, check that the app is open and the devices share Wi-Fi. Tap **Try again**. If the same station moved, use [Change address](STATION.md#the-network). |
| **Reconnecting to the station…** | The queue may be out of date. Check connectivity and wait for it to reconnect before marking orders done. |
| **Join a station** | Get a fresh code from the host. The draft is still on the device. **Use this device by itself** starts a separate order sequence. |
| **Plate N has sides but no tacos** | Add a taco to that plate or remove the plate. Nothing printed. |
| **Saving needs attention** | Tap **Retry saving** to save the current draft. |

To check an order, open **Recent** on the device that sent it and tap its number or
name. It shows up to 50 orders since this device signed in. Signing in again starts
a new list. The station retains the saved orders.

## After the event

- [ ] Resolve any pending prints and review unfinished orders with the kitchen.
- [ ] Record **Today** totals before the business day changes at 4:00 AM.
- [ ] Keep the Android host's app and data intact. Uninstalling it erases its
      orders. For a standalone station, follow the [backup guide](STATION.md#back-up).
      For a router, [save a copy off the router](ROUTER.md) before any reset.
- [ ] Once printing is complete, turn off the printer before disconnecting the
      network. Lock and recharge the devices.
