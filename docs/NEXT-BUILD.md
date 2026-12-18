# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

## App, no new hardware needed

1. **Link test on an RX.** Show it in the menu there too, saying to connect to the TX to run it.
2. **Get range without ESP-NOW.** On a LoRa-only group, give a rough guess from signal strength as a wide spread, with a warning, instead of an error.
   May need a small firmware change as well.
3. **Boards with no usable status light** (KinCony and others). Show in the app what the light would be doing.
4. **Dry switch labels.** Every Ratwire switch input says "Dry switch: connects to ground, no voltage", with a warning not to connect 12 V or 24 V.
   Replaces the old "Use a 12 V input module" wording.
5. **"TX is done" page: tell them to power the TX.** The RX setup ends by listening for the TX, so it has to be on. Show three numbered steps instead of
   "Unplug it and plug in an RX board":
   1. Unplug the TX from your phone.
   2. Plug the TX into its own power, like a USB charger.
   3. Plug the RX into your phone to set it up.

   Same for the "save these again" version of the page. If the TX was set up over Bluetooth, skip step 1 and say to leave it powered. The RX can still be set up
   with the TX off, as now; it just can't be tested.

## Waiting for a TX board

- More than 16 inputs, gauge and pulse inputs with their wiring rules, "Use as" drop-down, Find a wire, input list export, speedo calibration.
