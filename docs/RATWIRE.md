# Ratwire

The vehicle side of the family. Ratwire is becoming its own product with its own repository; until then its setup is
part of the Ratcomms app, and **Ratwire Ride** is the rider's app: pair a phone using the vehicle's switch sequence, see its
lights and switches, and hand it over to a new owner.

Full spec: [`Ratwire-Spec.pdf`](Ratwire-Spec.pdf)

## Vehicle features

Choose a vehicle type (motorcycle, car / ute, trailer / caravan, truck) and tick the features you want. The app
picks the pins and builds the wiring map.

| Area | Features |
|---|---|
| **Lights** | Indicators with self-cancel, hazards, headlight on with ignition, high beam, flash-to-pass, daytime running lights, tail light, brake light (with optional attention flashes), aux / spot lights, fog lights, light bar, follow-me-home, reverse lights, reverse camera, interior light |
| **Controls** | Horn, ignition / main power relay, push-button start, start only with clutch in or in neutral, kill switch, side-stand cut-out |
| **Body** | Central locking, welcome lights on unlock, boot release, power window |
| **Comfort** | Heated grips, heated seat, USB / accessory power with ignition |
| **4WD & camping** | Camp lights, camp mode, winch, air compressor, diff lock |
| **Trailer** | Trailer lights, trailer reverse lights, breakaway alarm, interior light on the door |
| **Security** | Hidden kill switch with a secret code |
| **Truck** | Beacons, work lights, reverse alarm, air horn, exhaust brake, PTO, headboard light bar |
| **Custom** | Your own features on any vehicle type: a switch, an output and what it does, as many as the board has pins for |

Behind the scenes the firmware supports flashing, flash-while-held, brake strobe, stepped levels (for
heaters), delayed off, one-button gestures (short, long, multi-press) and interlocks (for example "start
only when the clutch is in").
