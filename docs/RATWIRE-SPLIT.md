# Moving Ratwire to its own repository

Agreed 22 Dec 2026. **Round 1 is done** (22 Dec 2026, Ratwire Ride 4.1 from `ngentil/RATWIRE`); **round 2 is built** (22 Dec 2026, app 4.5, firmware 0.38.1) and waits for bench checks. No vehicle groups had to be brought across: there were only bench boards. Ratwire gets its own setup app, repository, hardware and spec. The board firmware stays shared, in this
repository. Ratwire Ride moves too.

## What ends up where

| Ratwire repository | Stays here |
|---|---|
| Ratwire setup app (new): vehicle jobs only | Ratcomms app: gates, alarms, pumps, custom jobs |
| The rider's side, once Ratwire Ride: now part of the one Ratwire app | `firmware`, one copy for both, vehicle features included |
| `hardware` (rx2, rx8, ratlock, reference/moto32) | `bench` |
| `docs/RATWIRE.md`, `Ratwire-Spec.pdf`, `build_vehicle.py`, `roadmap_vehicle.json`, the Ratwire rows of `features.json` | Ratcomms spec and feature map |

## Rules

1. **Nothing leaves this repository until its replacement is released and Nathan has checked it on real boards.**
2. **One copy of shared app code.** It stays here. The Ratwire build checks out this repository at a pinned commit and adds the vehicle parts,
   so a fix is made once. Don't copy the whole app across.
3. **Firmware behaviour, config keys, message formats and Bluetooth names don't change.** The Ratwire app bundles the newest `ratcomms-fw-b*`
   release from here.
4. **Application ids.** Ratcomms stays `app.retic` and Ratwire Ride was `app.ratwire.ride`, now retired. The new setup app gets its own, `app.ratwire`.
   Its share provider authority must differ from Ratcomms' too, or Android won't install both.
5. **Version codes must stay above today's.** A new repository's run numbers start at 1, so raise the base (for example 4.x and 4000 + run), or
   phones refuse the Ratwire Ride update.
6. **Same signing key**, from the new repository's own secrets. Never commit it.
7. **Existing vehicle jobs must survive.** Groups and keys are inside the Ratcomms app. The Ratwire app needs a way to bring vehicle groups across
   (the encrypted 12-word backup already does most of it), tested before any vehicle code is removed. Ratcomms never deletes a vehicle group by itself.
8. Shared things that exist twice (`Lights` in Ride and Ratcomms) become one copy where the build allows.

## Rounds

1. **Ratwire repository (done):** Ride, hardware, docs and spec copied over with their history, builds green, Ratwire Ride released from there. Then the front page.
2. **Ratwire setup app:** vehicle jobs only, same screens and pairing as Ratcomms, firmware install, bringing existing groups across. Released.
3. **After Nathan has checked round 2 on boards:** take Vehicle out of the Ratcomms app and spec, remove the moved folders, and delete this file. A vehicle
   board plugged into Ratcomms says to use the Ratwire app and can still be updated or wiped.
