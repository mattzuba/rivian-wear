# Compatibility

What has actually been tried, and how. "Mock" means automated tests against a fake Home
Assistant and made-up readings. It is not evidence that a real vehicle behaves the same way.
Nothing is claimed as supported until its row says it ran on a vehicle.

Last updated: 2026-12-17

## Software

| Component | Tried with | Result |
| --- | --- | --- |
| Home Assistant Core | 2026.12.2 on Home Assistant OS | The snapshot package and the command script run on it. The Rivian integration itself requires 2026.11.0 or later. |
| Rivian (Unofficial) integration | 2.1.0 | Every entity the R2 package and script use exists under its default name and was exercised, except the tire pressure and door ones, which were added later. |
| Watch | A Pixel Watch | Tile, Details, Connectivity, background refresh and all thirteen R2 actions used. |
| Wear OS emulator | 7.1 (API 37.2) | Demo app, and the on-device test of token storage. |
| Sign-in through the paired phone | One phone and one Home Assistant | Works. The sign-in survives an update installed over the old app. |

The app accepts Wear OS 4 and later. Nothing older than the versions above has been tried.

## Reading, by vehicle

| Vehicle | Generation | App, with made-up readings | Package templates | On a vehicle |
| --- | --- | --- | --- | --- |
| R2 | — | Mock | Rendered correctly by Home Assistant 2026.12.2 with integration 2.1.0, with the car parked and locked, both unplugged and charging | Read on a watch, parked and while charging. Each state the actions below change was seen to follow the car within about 5 seconds. |
| R1S | before 2025 | Mock | Not rendered | Not tried |
| R1S | 2025 and later | Mock | Not rendered | Not tried |
| R1T | before 2025 | Mock | Simulated offline (tailgate) | Not tried |
| R1T | 2025 and later | Mock | Not rendered | Not tried |

The app has no model-year logic. The same app serves all of them; the differences are
expressed only by `rear_kind` and `supported_actions`, which the package works out.
`rear_kind` comes from the model the Rivian integration records for the vehicle's device
(`R1T` gives a tailgate; `R1S` and `R2` a liftgate; anything else none). That rule was read
from the integration's source (2.1.0) and checked offline. On a real Home Assistant it has
only been seen to yield a liftgate for an R2.

The action results on this page were obtained with the sensor and the script in two files
and with `supported_actions` typed in by hand. They are now one file, and `supported_actions`
is worked out from which control entities exist. The templates and the script's decisions are
otherwise unchanged. The one-file form has since been installed on the same Home Assistant
with the same R2, where the watch kept reading and its controls kept working. The actions
were not each sent again one by one.

## Actions

All on one R2.

- **Mock:** automated tests against a fake Home Assistant.
- **In HA:** the Rivian integration's own entity was used directly on the parked vehicle,
  and it worked.
- **Script:** `script.rivian_watch_command` sent it.
- **Watch:** it was sent from the watch and the result was seen there.

| Action | Mock | In HA | Script | Watch |
| --- | --- | --- | --- | --- |
| `lock`, `unlock` | Yes | Yes | Yes, from Developer Tools and from the watch | Yes |
| `climate_start`, `climate_stop` | Yes | Yes | Yes, from Developer Tools and from the watch | Yes |
| `liftgate_open`, `liftgate_close` | Yes | Yes | Yes, from the watch | Yes |
| `frunk_open` | Yes | Yes | Yes, from the watch | Yes |
| `steering_heat_on`, `steering_heat_off` | Yes | Yes. Works with climate off. | Yes, from the watch | Yes |
| `driver_seat_heat_on`, `driver_seat_heat_off` | Yes | Yes. Works with climate off. | Yes, from the watch | Yes |
| `alarm_on`, `alarm_off` | Yes | Yes. The alarm does not stop by itself. | Yes, from the watch | Yes |
| `tailgate_drop` (R1T) | Yes | Not tried | Not tried | Not tried |

A command to a sleeping vehicle takes longer: the Rivian integration wakes the vehicle before
sending, and the watch waits for it. Climate was started from the watch with the vehicle
asleep and the car responded, but an earlier version of the app reported "Not confirmed". The
app was changed to wait longer. Commands have worked since, though not yet on a car known to
be asleep at the time.

## Not yet tried on real hardware

These rest on automated tests only, or on nothing:

- On the watch: the refusal messages, a tap on a locked watch or on old data, the warning
  after 30 minutes without a reading, a double tap, and a restart in the middle of a command.
- On the watch: the always-on display, the bezel, battery use, and TalkBack. Spoken labels
  are set, but nobody has listened to them.
- For the vehicle's name: a name too long for the tile, a rename in Home Assistant, and a watch
  too old to draw it on the tile. The name itself has been used on a watch.
- For the Connectivity screen: whether the cellular figure is the kind the
  Excellent-to-Poor zones assume, and what the screen shows while the vehicle is away from
  Wi-Fi or asleep. The screen itself has been used on a Pixel Watch with an R2 on Home
  Assistant 2026.12.2, where the eight Wi-Fi and cellular sensors exist under the default
  names the package expects.
- For the Tires screen: how it looks on a watch, and what a real tire warning looks like. The
  names of the eight tire entities were read from the integration's source (2.1.0). On one R2
  all four of the integration's tire validity sensors read "on", which hid every status, so
  the package does not use them.
- For the Doors screen: everything. It has not been used on a watch or with a vehicle. The names
  of the four door entities were read from the integration's source, and nobody has checked that
  each door shows on the correct side, or what the sensors read while the vehicle is asleep.
- Disconnect and a revoked sign-in against a real Home Assistant.
- Removing the package from Home Assistant by the setup guide's undo steps.
- A second Home Assistant.
- Any R1T or R1S, a second vehicle in one Home Assistant, and a vehicle that has stopped
  reporting.
- Other watches, phones and companion apps.

## Tried it on something else?

Please [open an issue](../../../issues) and say which vehicle and model year, which Home
Assistant and integration versions, which watch, and what worked. Leave out anything that
identifies you or the vehicle: no address, token, VIN or entity IDs.
