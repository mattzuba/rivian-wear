# Rivian for Wear OS Watch

A Wear OS tile that shows your Rivian's charge, range, lock and charging status at a glance,
with climate and lock controls one tap away. It reads everything from your own
[Home Assistant](https://www.home-assistant.io/); nothing goes to anyone else's server.

<p align="center">
  <img src="docs/images/tile-charging.png" width="300" alt="The tile on a round watch: 62%, 178 miles, locked, charging at 12 kW and done at 4:54 PM, with climate and lock buttons and the vehicle's name, Juniper, curved along the bottom">
</p>

> **Unofficial.** This project is not affiliated with or endorsed by Rivian, Google or Home
> Assistant. It can unlock and open a vehicle. Controls are off until you turn them on, and
> you use it at your own risk.

## What it does

<p align="center">
  <img src="docs/images/tile-climate-on.png" width="190" alt="Tile with climate running: locked, cabin 88 degrees with a target of 72">
  <img src="docs/images/tile-unlocked.png" width="190" alt="Tile showing an unlocked vehicle">
  <img src="docs/images/details.png" width="190" alt="Details screen with climate, lock and wheel heat controls">
  <img src="docs/images/confirm-unlock.png" width="190" alt="Unlock confirmation">
</p>

**The tile** is one full screen: a ring for the battery's state of charge, the percentage and
range, whether the vehicle is locked, and below that what is open, the cabin temperature while
climate runs, or the charging speed while charging. Two buttons
start or stop climate and lock or unlock. The time of the last update from Home Assistant is below them; tap
it to update again. Your vehicle's name, as Home Assistant has it, curves along the bottom.

**Details**, opened by tapping the charge/range estimates, adds cabin temperature, charge limit, what is
open, the vehicle's software version, and the rest of the controls. From there, **Doors** shows
the vehicle from above with each door, the frunk and the liftgate or tailgate drawn open or closed. **Tires** shows
the same view with each tire's pressure beside it, and any tire the vehicle warns about in amber. **Connectivity**
shows the vehicle's Wi-Fi and cellular links and how strong they are, if you enable those sensors in Home Assistant.

| Control | Where | Asks first |
| --- | --- | --- |
| Climate start and stop | Tile and Details | No |
| Lock | Tile and Details | No |
| Unlock | Tile and Details | Yes |
| Liftgate open and close (R1S, R2) | Details | Yes |
| Tailgate drop (R1T) | Details | Yes |
| Frunk open | Details | Yes |
| Steering wheel heat on and off | Details | No |
| Driver seat heat on and off | Details | No |
| Alarm: sound and stop | Details | To sound it, yes |

A control appears only if your vehicle has it and you have allowed it in Home Assistant.
Without any controls enabled, the app is a read-only display, and it stays useful that way.

## What you need

- A Rivian. It has been used with an R2. R1T and R1S are written for but untested; see
  [compatibility](docs/compatibility.md).
- Home Assistant with the
  [Rivian (Unofficial)](https://github.com/bretterer/home-assistant-rivian) integration
  already working.
- Home Assistant publicly accessible at an `https://` address with a valid certificate. The
  app refuses plain `http`.
- A Wear OS 4 or later watch. It has been used on a Pixel Watch.
- The phone paired with the watch, for the first sign-in only.
- A computer with [`adb`](https://developer.android.com/tools/releases/platform-tools) to
  install the app. It is not in the Play Store.

## How it works

You add one file to Home Assistant. It creates a read-only sensor that summarizes one
vehicle, and one script that accepts a short list of named actions. The watch signs in
to your Home Assistant through the browser on your phone, then reads that sensor over its own
Wi-Fi or LTE, about every 15 minutes in the background and whenever you ask.

The app never contacts Rivian. It has no account of its own, no analytics and no server.
Which of your Rivian entities it reads is decided in your Home Assistant package, not in the
app.

## Safety in brief

- **Read-only until you say otherwise.** Controls need two switches, both off to begin with:
  **Vehicle controls** in the watch's Settings, and a list of allowed actions in Home
  Assistant that starts empty. You choose which actions go on it.
- **One request, never a retry.** A press sends one request. If the result is unclear, the
  watch reads the vehicle's state and tells you what it saw. It never sends again by itself.
- **The risky ones ask first.** Unlocking, opening anything and sounding the alarm need a
  confirmation on the watch.
- **Nothing is offered on old data** or on a watch that is locked or has no screen lock.
- **Home Assistant has the last word.** The script refuses anything not allowed, anything
  while the vehicle is not parked, and a liftgate move the vehicle itself says is not clear.

[docs/safety.md](docs/safety.md) has the full list, what the app stores, and how each rule
is checked.

## Get started

1. **Set up Home Assistant.** Follow
   [docs/home-assistant-setup.md](docs/home-assistant-setup.md). You add one file, with one
   find-and-replace in it, and check the result.
2. **Download the app.** Get `rivian-wear-<version>.apk` from the
   [latest release](../../releases/latest). The `rivian-wear-demo` file beside it is a
   demo with made-up data that needs no vehicle.
3. **Install it and sign in.** [docs/watch-setup.md](docs/watch-setup.md) covers connecting
   the watch to `adb`, installing, adding the tile and signing in. Sign in as a separate,
   non-admin Home Assistant user.
4. **Optionally, turn on controls.** List the actions you want in that file and switch on
   Vehicle controls on the watch:
   [step 5 of the Home Assistant guide](docs/home-assistant-setup.md#step-5-optional-turn-on-controls).

## Using it

- The ring is the battery's real state of charge, clockwise from the top. 80% is four fifths
  of the circle whatever the charge limit is.
- The small white mark on the ring is the vehicle's charge limit. At a limit of 100% there is
  no mark, because that is the top of the ring.
- While the vehicle is charging, a short piece just past the end of the ring fades in and out.
- "Frunk open" or "2 open" below the lock state means the vehicle reports a door, the frunk, or the
  liftgate or tailgate open. With nothing there, none is known to be open: **Doors** in Details shows
  what was reported. While something is open, the charging speed and time are only in Details.
- While climate runs, "Cabin 94° → 72°" below the lock state is the cabin's measured temperature and the
  target. It is from the last update, so it does not count down by itself: tap the time to read again.
- The time beside the charging speed ("187 kW · 5:40 PM") is when the vehicle expects to finish charging.
- The vehicle's name is optional, and a long one is shortened on the tile.
  [The setup guide](docs/home-assistant-setup.md#the-vehicles-name) says how to change it or
  leave it out. Remember that it shows in screenshots.
- A button shows the state Home Assistant last reported. It changes when a later update
  shows the new state, not when you tap.
- After a tap the tile shows the action in progress ("Locking…"), then the result. A
  sleeping vehicle takes longer, because it has to wake first.
- "Not confirmed • Check status" means the request went out and the result was not seen in
  time. Nothing is sent again; tap the time at the bottom to read once more.
- A warning in amber means the update/status cannot be trusted right now: Home Assistant could not
  be reached, the vehicle has not reported lately, or the sign-in has ended. The last values
  stay on screen and the controls are unavailable until a good update arrives.
- The ring and a running control are drawn in one accent color. **Settings → Accent color**
  offers twelve, named after Rivian paints. Warnings stay amber whichever you pick.

<p align="center">
  <img src="docs/images/tile-offline.png" width="190" alt="Tile with an amber warning: HA offline">
</p>

The setup guide explains every message the watch can show, both
[after sign-in](docs/home-assistant-setup.md#what-the-watch-says-after-sign-in)
and [after a tap](docs/home-assistant-setup.md#what-the-watch-says-after-a-tap).

## Removing access and rolling back

**Settings → Disconnect** on the watch revokes its sign-in in Home Assistant and erases what
the watch stored about your server and vehicle. If the watch is lost, delete its sign-in from your Home Assistant profile
and empty the list of allowed actions.
[docs/watch-setup.md](docs/watch-setup.md#5-removing-the-watchs-access) has both, and a table
for stepping back from any stage, from turning off one action to removing everything.

## Status and limits

- Updates, and every built control an R2 has, have been used on one R2 with one Pixel Watch and
  one Home Assistant. Nothing has run on an R1T or R1S, or on another watch.
  [docs/compatibility.md](docs/compatibility.md) keeps the record.
- It depends on a community integration that can change or stop working.
- It is English only, and the icons are simple.
- There is no phone app, the first sign-in needs the paired phone to sign in to Home Assistant though.

Found a problem? [Open an issue](../../issues). Please never include a token, your Home
Assistant address, a full VIN, or your entity IDs. None of them is needed to describe a problem.

## Building from source

[docs/development.md](docs/development.md) covers building, the tests, and a demo build that
runs in an emulator with made-up data and needs no vehicle or Home Assistant.

## License

[MIT](LICENSE). "Rivian" and "Pixel Watch" are trademarks of their owners and are used here
only to say what the app works with.

## AI assistance

This project was co-developed with the assistance of [Claude Code](https://claude.com/claude-code).
Code is reviewed before it is accepted. Any contribution authored with the assistance of AI is
the full responsibility of its author.
