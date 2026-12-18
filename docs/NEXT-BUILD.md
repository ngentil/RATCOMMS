# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

## App, no new hardware needed

1. **Link test on an RX.** Show it in the menu there too, saying to connect to the TX to run it.
2. **Get range without ESP-NOW.** On a LoRa-only group, give a rough guess from signal strength as a wide spread, with a warning, instead of an error.
   May need a small firmware change as well.
3. **Boards with no usable status light** (KinCony and others). Show in the app what the light would be doing.
4. **Dry switch labels.** Every Ratwire switch input says "Dry switch: connects to ground, no voltage", with a warning not to connect 12 V or 24 V.
   Replaces the old "Use a 12 V input module" wording.
5. **From TX to RX, as a guided wizard.** Replaces "Unplug it and plug in an RX board" on the "TX is done" page. One step on screen at a time, big and plain,
   moving on by itself where the app can tell it's been done:
   1. "Unplug the TX." Moves on when the board is unplugged.
   2. "Plug the TX into its own power." With a Next button. If the phone can see the TX over Bluetooth, show "TX is on" and move on.
   3. "Plug in the RX." Moves on when a board is plugged in. If it's new, install the firmware first, then carry on.
   4. Straight into this job's RX setup at "Where is this RX going?", without asking what's being set up again.

   If the TX gets plugged back in by mistake at step 3, say so. Never say "into your phone", just "plug in".
   After each RX: "Add another RX" (back to step 3, starting with "Unplug the RX") or "Finish". Saving existing RX boards again after a TX change works the same way, naming
   each one in turn. If the TX was set up over Bluetooth, skip step 1 and say to leave it powered. There's always a way to skip or leave: the RX can
   still be set up with the TX off, it just can't be tested.
6. **Every RX gets every press** (Ratcomms spec L17). Today the resends stop when the first RX answers. Keep going until each RX that uses the input has. Needs firmware too.

## Waiting for a TX board

- More than 16 inputs, gauge and pulse inputs with their wiring rules, "Use as" drop-down, Find a wire, input list export, speedo calibration.

## A build of its own, once the design is settled

- **Replace a dead board from any working one, with the client's PIN** (Ratcomms spec F8 to F8e), with the job sheet PDF and the job file. App and firmware, no new hardware. Security needs care, so not mixed in with the list above.
