# Safety

This app can lock and unlock a vehicle, open its liftgate and frunk, and sound its alarm. This
page says what stands between a tap and the vehicle, what the app will never do, and how far
each of those rules has been checked.

## Controls are off until you turn them on

A new install only reads. Before the watch can ask for anything, two switches must both be on,
and both start off:

| Switch | Where | Starts as |
| --- | --- | --- |
| Watch | **Settings → Vehicle controls** in the app | Off on every new install, and again after Disconnect or a change of server |
| Home Assistant | `allowed_actions` in the file you add to Home Assistant | An empty list: every action is refused |

Home Assistant's list is per action, so you can allow locking without allowing unlocking. It
is also the switch that holds whatever any watch does: emptying it stops every command from
every device at once.

Someone building the app from source has a third switch: a build made without
`-PrivianCommands=true` has no controls at all ([development.md](development.md)). The APK on
the Releases page is built with it.

Even with both switches on, a control is offered only when all of these are true:

- Home Assistant lists the action as supported by the vehicle and as allowed.
- The reading is fresh: not stale, not offline, not from an expired sign-in.
- The watch has a screen lock and is unlocked.
- No other command is in progress.

Otherwise the control shows its state and cannot be pressed.

## What a command is

- **One request.** A press sends one request to one fixed Home Assistant script, carrying one
  of fourteen fixed action names and nothing else. The watch cannot name an entity, a
  service, a level or a target.
- **Never a retry.** If the answer is slow, unclear or an error, the watch does not send
  again. It reads the vehicle's state for the next 30 seconds and reports either the observed
  result or "Not confirmed • Check status". Nothing is queued, and nothing is replayed after
  the app restarts.
- **Checked twice.** Just before sending, the watch reads again and sends only if the vehicle
  is still in the state the button was drawn for. The Home Assistant script then makes its
  own decision from the vehicle's current state.
- **Success is what was observed.** A button's icon changes only when a later reading shows
  the new state, never because a request was accepted.

Unlock, sounding the alarm, and every liftgate, tailgate and frunk action ask for confirmation
on the watch first. Lock, climate, wheel heat, seat heat and stopping the alarm act in one
tap.

## What the Home Assistant script refuses

The script, not the watch, has the last word. It answers with a refusal and does nothing when:

- the action is not in `allowed_actions`, or the vehicle does not have it;
- the vehicle is not in park, its data is stale, or a needed entity is unavailable;
- climate is in a protected mode (pet comfort, a hold or defrost) and the request would
  change it;
- the vehicle is already in the requested state;
- for a liftgate or tailgate, the vehicle's own sensor does not say that opening or closing
  is allowed right now (an obstacle, a trailer, a fault, or it is already moving).

The script contains fourteen literal actions and no general-purpose one. It has no "toggle",
so a request can never do the opposite of what was asked.

## What the app never does

- It never contacts Rivian. It talks only to the Home Assistant address you confirm, over
  HTTPS. Plain `http` and untrusted certificates are refused before any request.
- It has no command to close the frunk or to close a tailgate.
- It never acts from a swipe to the tile, a redraw, a reopened app or a restart. A tile
  button works only through a single-use ID issued when that tile was drawn. A replayed,
  expired or invented ID does nothing.
- Another app cannot ask it to perform an action. The one screen other apps can open accepts
  a screen name and at most a control name, and anything it does not recognize opens
  read-only Details.
- It never follows a redirect, and never sends its sign-in to a server other than the one
  that issued it.
- It collects nothing. There are no analytics, no crash reporting and no server of the
  developer's.

The complete list of requests the app can make:

| Request | When |
| --- | --- |
| `GET /api/states/sensor.rivian_watch_snapshot` | Every read |
| `POST /auth/token` | Sign-in, and renewing the sign-in |
| `POST /auth/revoke` | Disconnect, and changing server |
| `POST /api/services/script/rivian_watch_command` | A command, only with Vehicle controls on |

## What is stored on the watch

The Home Assistant address, the last reading, and the sign-in. The last reading includes the
vehicle's name, unless you [leave it out](home-assistant-setup.md#the-vehicles-name), and, if
you enable the optional Wi-Fi sensors, the name of the Wi-Fi network the vehicle is on. Neither
is ever written to a log. The sign-in is encrypted with
a key held by the watch's secure hardware keystore. None of it is included in backups or
device transfers. **Settings → Disconnect** erases all of it, even offline, and tells you
whether Home Assistant confirmed that the sign-in was revoked.

The accent color you chose is stored too, as the color's name. It says nothing about your
server or vehicle, and Disconnect leaves it in place.

If the app is stopped in the middle of a command, the only thing kept is the action's name
and the time, so the next start can finish reading the result. It is not something that can
be sent.

## What you should do

- **Sign in as a separate, non-admin Home Assistant user.** Home Assistant does not limit a
  signed-in app to particular entities. The app only ever makes the four requests above, but
  the sign-in it holds is as powerful as the user it belongs to.
- **Keep a screen lock on the watch.** Without one, controls are never offered.
- **Allow only the actions you want, and try each one once while parked**, with a clear view
  of the vehicle and clear space around anything that opens.
  [Step 5 of the setup guide](home-assistant-setup.md#step-5-optional-turn-on-controls)
  shows how.
- **If the watch is lost**, empty `allowed_actions` and delete the watch's sign-in in Home
  Assistant. [watch-setup.md](watch-setup.md#5-removing-the-watchs-access) has the steps.

## How this has been checked

Every rule on this page about the app is held by automated tests, which run against made-up
data and a fake Home Assistant on the developer's computer. Among other things they check
that:

- one press sends at most one request, and a timeout, an error, a refused or renewed sign-in,
  a redirect or a restart never causes a second;
- with either switch off, no command request is made for any action, whatever Home Assistant
  reports;
- across sign-in, reads, failures and sign-out, a read-only app calls only the first three
  requests in the table above;
- replayed, stale, expired and invented tile IDs do nothing, including after the app is
  recreated;
- nothing is sent when the vehicle's state changed between drawing a button and tapping it;
- no control is offered on stale, offline or expired data, or on a locked watch;
- a sign-in reply is accepted only once, only for the request that asked for it, and only
  within ten minutes;
- the demo build requests no network permission.

The Home Assistant script's decisions are checked by an offline table of situations
(`home-assistant/tools/check_package.py`), which imitates Home Assistant and is not Home
Assistant.

On a real vehicle, the app has been used with one R2, one Pixel Watch and one Home Assistant.
[compatibility.md](compatibility.md) lists what was tried there and what was not. Tests
cannot promise how a vehicle, an integration update or a network will behave, so treat the
controls with the same care as the vehicle's own app.
