# Home Assistant setup

Five steps connect the watch to your own Home Assistant (HA). The first four only read. The
fifth is optional and turns on controls.

You add one file to HA. It creates two things, and nothing else:

| Entity | What it is |
| --- | --- |
| `sensor.rivian_watch_snapshot` | A small read-only summary of one vehicle, built from your Rivian entities. The watch reads only this. |
| `script.rivian_watch_command` | Runs one of fourteen fixed actions. It refuses every one of them until you allow it by name. |

You need:

- the [Rivian (Unofficial)](https://github.com/bretterer/home-assistant-rivian) integration
  already working in HA;
- HA publicly accessible at an `https://` address with a valid certificate. The watch
  connects to it directly, over its own Wi-Fi or LTE;
- a way to edit files in the HA configuration folder: the **File editor** or **Studio Code
  Server** add-on, the **Samba** add-on, SSH, or the folder itself;
- a phone paired with the watch, for the one-time sign-in.

You never need to share a token, a password, your HA address, a configuration file, a VIN or
the name of your vehicle with anyone, including when you ask for help.

## Step 1: Back up, and find your vehicle's prefix

1. Make a backup: **Settings → System → Backups → Backup now**. If you run HA in a container
   or as Core, copy the configuration folder instead.
2. Open **Settings → Devices & services → Rivian (Unofficial)** and open the device for the
   vehicle you want on the watch.
3. Click any of its sensors, then the gear icon, and read the **Entity ID**. The integration
   names entities `<type>.<prefix>_<what>`, for example
   `sensor.<prefix>_battery_state_of_charge`. Note the `<prefix>` part. It usually contains
   your vehicle's name, so keep it to yourself.

The package describes exactly one vehicle. If HA has several, this is where you choose.

## Step 2: Install the package

1. Download [rivian_watch.example.yaml](../home-assistant/rivian_watch.example.yaml) from this
   repository and save it as `rivian_watch.yaml`.
2. Open it in a text editor and replace every `CHANGE_ME` with your prefix. `CHANGE_ME`
   appears only inside entity IDs, so replace-all is safe. Change nothing else.
3. In the HA configuration folder, beside `configuration.yaml`, create a folder named
   `packages` and put `rivian_watch.yaml` in it.
4. Tell HA to read that folder. Open `configuration.yaml` and look for a line that starts
   with `homeassistant:`.

   - **There is none.** Add this at the left margin:

     ```yaml
     homeassistant:
       packages: !include_dir_named packages
     ```

   - **It is there, without a `packages:` line under it.** Add only the second line, indented
     two spaces, under the line you already have. Do not add a second `homeassistant:`; YAML
     keeps only one and silently drops the other.
   - **It already has `packages:`.** Change nothing, and put the file wherever your other
     packages live.

If you would rather not use packages, add the single `- sensor:` item from the file to your
existing `template:` list, and the `rivian_watch_command:` entry under your existing
`script:` section. Never add a second `template:` or `script:` line to a file that already
has one.

## Step 3: Check it

1. **Developer Tools → YAML → Check configuration.** If it reports an error, it names a file
   and a line. Fix it and check again. Do not restart on a failed check.
2. Restart HA: **Settings → System**, the power button, **Restart**.
3. Open **Developer Tools → States** and filter by `rivian_watch`. You should see
   `sensor.rivian_watch_snapshot` with the state `ok`, and `script.rivian_watch_command`.
4. Click the sensor and look at its attributes:

   - `battery_pct`, `range_value` and `lock_state` match the Rivian app;
   - `vehicle_name` is the name you know the vehicle by, or its model if it has none. To
     change it or leave it out, see [The vehicle's name](#the-vehicles-name);
   - `vehicle_model` is your vehicle's model;
   - `supported_actions` lists what your vehicle can do. The package works this out by
     itself, and it enables nothing;
   - `allowed_actions` is empty.

If the state is `unknown`, a value is empty, or the entity has a different name, see
[Troubleshooting](#troubleshooting). Do not connect the watch to a snapshot that is wrong.

To see for yourself that nothing can reach the vehicle yet, open **Developer Tools →
Actions**, choose **Rivian watch command**, pick `lock` and press **Perform action**. The
response is `result: rejected` with `reason: not_enabled`.

## Step 4: Connect the watch

Install the app, add the tile and sign in, following sections 1 to 4 of
[watch-setup.md](watch-setup.md).

The tile should then show your vehicle's charge, range and lock state, the same as the Rivian
app, with the time of the reading at the bottom. No control can be pressed yet. If the watch
shows a message instead, see
[What the watch says after sign-in](#what-the-watch-says-after-sign-in).

The watch is fully set up as a read-only display at this point, and it stays useful that way.

## Step 5, optional: Turn on controls

Read [safety.md](safety.md) first. Two switches must both be on before the watch can ask for
anything, and each starts off: the list of allowed actions in HA, and **Vehicle controls** on
the watch.

1. In `packages/rivian_watch.yaml`, find the line `allowed_actions: "{{ [] }}"` and list the
   actions you want, for example:

   ```yaml
   allowed_actions: "{{ ['lock', 'unlock', 'climate_start', 'climate_stop'] }}"
   ```

   | Name | What it does |
   | --- | --- |
   | `lock`, `unlock` | Locks and unlocks the vehicle |
   | `climate_start`, `climate_stop` | Starts and stops cabin climate |
   | `liftgate_open`, `liftgate_close` | Opens and closes the liftgate (R1S, R2) |
   | `tailgate_drop` | Drops the tailgate (R1T). There is no command to close it. |
   | `frunk_open` | Opens the frunk. There is no command to close it. |
   | `steering_heat_on`, `steering_heat_off` | Steering wheel heat |
   | `driver_seat_heat_on`, `driver_seat_heat_off` | Driver seat heat |
   | `alarm_on`, `alarm_off` | Sounds and stops the vehicle's alarm |

2. Reload it: **Developer Tools → YAML → Template entities**. The sensor's `allowed_actions`
   attribute now shows your list.
3. On the watch, open the app's **Settings → Vehicle controls**. It says **Off · read-only**.
   Tap it once to turn it on. The watch also needs a screen lock (a PIN or pattern).
4. Try each action once while parked, with the vehicle in view and nothing and nobody near
   anything that opens.

The tile and Details now offer what you allowed. Unlocking, sounding the alarm and anything
that opens ask for confirmation on the watch; the rest act in one tap. After a tap the watch
shows the action in progress, then the result it observed. A sleeping vehicle takes longer,
because the Rivian integration wakes it first.

Things to know:

- **The alarm does not stop by itself.** Never allow `alarm_on` without `alarm_off`.
- **Seat heat turns on at high.** To use low or medium, change `level_3` to `level_1` or
  `level_2` in the `driver_seat_heat_on` branch of the file, then reload **Scripts**.
- **To turn an action off**, remove its name and reload Template entities. An empty list,
  `"{{ [] }}"`, turns everything off for every watch at once.
- An action in the list that your vehicle does not have is simply refused.

If the watch shows a message after a tap, see
[What the watch says after a tap](#what-the-watch-says-after-a-tap).

## The vehicle's name

The tile shows the vehicle's name along the bottom, and Details has it in a **Name** row. It
is the name of the vehicle's device in Home Assistant: your own, if you renamed the device
there, otherwise the one the Rivian integration gave it, which is the model if the vehicle
has no name.

- **To change it,** open the vehicle's device under **Settings → Devices & services → Rivian
  (Unofficial)**, click the pencil and type another name. Home Assistant may also offer to
  rename the entities. Decline that: the package relies on their present names. The watch
  shows the new name after its next reading. If it does not, reload **Developer Tools → YAML →
  Template entities**.
- **To leave it out,** delete the `vehicle_name` lines from `rivian_watch.yaml` and reload
  **Developer Tools → YAML → Template entities**. The watch then shows no name.
- **It shows in screenshots** of the tile and of Details. Crop it out before you share one, if
  the name is private.
- The app keeps at most 32 characters, and the tile shortens a name that is too long for the
  screen. On a watch too old to draw curved text upright, only Details has the name.

## Doors

If your vehicle reports its doors, Details has a **Doors** button under the controls. It opens a
drawing of the vehicle from above, front at the top, with the four doors, the frunk and the
liftgate or tailgate each drawn open or closed and named so. The package reads them by itself, and
the Rivian integration creates the sensors enabled, so there is nothing to turn on. **If you
installed the package before it had doors,** replace it with the new one as described in
[Updating](#updating); until then the watch shows no Doors button and everything else works as
before.

- **This is the vehicle's last report, not a live check.** A sleeping vehicle keeps the states it
  last sent, under the same last-read time and stale warning as everything else. Do not rely on
  it to know that the vehicle is shut.
- **The button says "All closed"** only when the four doors, the frunk and the liftgate or
  tailgate were all reported closed. **Windows are not included, and neither are an R1T's gear
  tunnels and bed cover:** one of those can be open while the button says "All closed".
- **"Some not reported"** means nothing is known to be open, but the vehicle did not report
  everything. What it left out shows a dash.
- **The tile says what is open** below the lock state, such as "Front left open", or "2 open" for
  several. It never says "All closed", and it says nothing about what was not reported. An open
  frunk, liftgate or tailgate shows there with an older package too.
- **An open door is not a warning.** On this screen it has your accent color, also when the vehicle
  is locked, and on the tile it is in the normal text color. The screen says nothing about locks.

## Tire pressures

If your vehicle reports its tires, Details has a **Tires** button under the controls. It opens a
drawing of the vehicle from above, front at the top, with each tire's pressure beside its wheel.
The package reads them by itself, and the Rivian integration creates the sensors enabled, so
there is nothing to turn on. **If you installed the package before it had tire pressures,**
replace it with the new one as described in [Updating](#updating); until then the watch shows no
Tires button and everything else works as before.

- **These are the vehicle's last report, not a live measurement.** A sleeping vehicle keeps the
  pressures and warnings it last sent, under the same last-read time and stale warning as everything
  else. The integration's four tire **validity** sensors show a problem whenever a reading is
  not live, which is normal for a parked vehicle. The watch does not use them.
- **Warnings are the vehicle's own.** The watch never judges a pressure. When the vehicle warns
  about a tire, that tire and the button turn amber and say **Check**, **Check now** or
  **Puncture**. The integration does not say whether the pressure is too low or too high. The
  tile does not show tire warnings.
- **The button says "All OK"** only when all four tires have a pressure and the vehicle calls
  each of them fine. **"Some readings missing"** means it did not report everything, which is
  not a warning. A tire without a pressure shows a dash.
- **The unit is the one Home Assistant shows:** psi, bar or kPa. To change it, open each of the
  four pressure sensors, click the gear icon and choose another **Unit of measurement**. Use the
  same one for all four; a tire in another unit than the rest is left out.

## Optional: Wi-Fi and cellular details

The app can show the vehicle's own Wi-Fi and cellular links on a **Connectivity** screen,
opened from a button near the bottom of Details. The package already reads them, but **the
Rivian integration creates these sensors disabled, and you have to enable them yourself.**
Until you do, the watch shows no Connectivity button and everything else works as before.

| Sensor, as the integration names it | The watch shows |
| --- | --- |
| Wi-Fi connection status | Connected, not connected, scanning and so on |
| Wi-Fi network | The name of the network the vehicle is on |
| Wi-Fi signal strength | Excellent, Good, Fair or Poor, with the figure in dBm |
| Wi-Fi frequency | The band: 2.4, 5 or 6 GHz |
| Wi-Fi link speed | The link speed in Mbps |
| Cellular carrier | The carrier |
| Cellular mode | The network type |
| Cellular signal strength | Excellent, Good, Fair or Poor, with the figure in dBm |

The integration also has **Wi-Fi signal bars**, **Cellular signal bars** and **Wi-Fi
security**. The watch does not use them, so they can stay disabled.

To enable them:

1. Open **Settings → Devices & services → Rivian (Unofficial)** and open the vehicle's
   device.
2. Under **Diagnostic**, click the line that says how many entities are disabled or not
   shown. The eight sensors above are in that list.
3. Click one, then the gear icon, turn on **Enabled** and press **Update**. Repeat for each
   one you want. You can enable only some: the watch shows what it gets.
4. Wait about a minute. Home Assistant reloads the integration by itself, and the sensors
   get their first values the next time the vehicle reports.
5. In **Developer Tools → States**, open `sensor.rivian_watch_snapshot`. The attributes
   `wifi_status`, `wifi_dbm`, `cell_dbm` and the rest now have values. On the watch,
   refresh Details; the **Connectivity** button appears above **Settings** and names the
   links in use, for example "Wi-Fi · Cellular".

Nothing in the package needs to change, and nothing needs restarting. If an attribute stays
empty after its sensor has a value, the sensor has a different entity ID on your install; the
[check below](#a-reading-is-empty-or-wrong) lists these sensors too.

Things to know:

- **These are the vehicle's last report, not a live test.** A sleeping vehicle keeps the
  values it last sent, under the same last-read time and stale warning as everything else.
- **Excellent, Good, Fair and Poor are a convention, not a measurement.** For Wi-Fi the
  watch calls -50 dBm or better Excellent, down to -60 Good, down to -70 Fair, and anything
  weaker Poor. For cellular the steps are -80, -90 and -100, the usual ones for an LTE
  signal. The figure in dBm is always shown beside the word.
- **The Wi-Fi network name goes to your watch**, where it is kept with the rest of the last
  reading. To leave it out, do not enable the **Wi-Fi network** sensor, or delete the
  `wifi_ssid` lines from `rivian_watch.yaml`.
- While the vehicle is not on Wi-Fi, the watch shows only the Wi-Fi status, never the last
  network, signal, band or speed.

---

## Troubleshooting

### The sensor is missing, or the check fails

- A failed configuration check is usually indentation (two spaces per level, never tabs) or
  a top-level key that appears twice.
- If the sensor is named `sensor.rivian_watch_snapshot_2`, an older entity already holds the
  name. Find it under **Settings → Devices & services → Entities**, delete the leftover, and
  rename this one's Entity ID.
- If nothing appears, look in **Settings → System → Logs** for a template error.

### A reading is empty or wrong

The package expects the Rivian integration's default entity names. To see which of them exist
on your install, open **Developer Tools → Template**, clear the box and paste this, with
`CHANGE_ME` on the first line replaced by your prefix. It only reads.

```jinja
{% set p = 'CHANGE_ME' %}
{% set ids = {
  'Battery':               'sensor.' ~ p ~ '_battery_state_of_charge',
  'Range':                 'sensor.' ~ p ~ '_estimated_vehicle_range',
  'Lock':                  'lock.' ~ p ~ '_closures',
  'Locked state':          'binary_sensor.' ~ p ~ '_locked_state',
  'Liftgate cover':        'cover.' ~ p ~ '_liftgate',
  'Liftgate sensor':       'binary_sensor.' ~ p ~ '_liftgate',
  'Liftgate next action':  'sensor.' ~ p ~ '_liftgate_next_action',
  'Tailgate sensor':       'binary_sensor.' ~ p ~ '_tailgate',
  'Tailgate next action':  'sensor.' ~ p ~ '_tailgate_next_action',
  'Drop tailgate':         'button.' ~ p ~ '_drop_tailgate',
  'Frunk cover':           'cover.' ~ p ~ '_front_trunk',
  'Frunk sensor':          'binary_sensor.' ~ p ~ '_front_trunk',
  'Charger connection':    'binary_sensor.' ~ p ~ '_charger_connection',
  'Charging status':       'binary_sensor.' ~ p ~ '_charging_status',
  'Charger state':         'sensor.' ~ p ~ '_charger_state',
  'Charging speed':        'sensor.' ~ p ~ '_charging_speed',
  'Charge limit':          'sensor.' ~ p ~ '_battery_state_of_charge_limit',
  'Time remaining':        'sensor.' ~ p ~ '_charging_time_remaining',
  'Cabin temperature':     'sensor.' ~ p ~ '_cabin_temperature',
  'Preconditioning':       'binary_sensor.' ~ p ~ '_cabin_climate_preconditioning',
  'Cabin climate':         'climate.' ~ p ~ '_cabin_climate',
  'Steering wheel heat':   'switch.' ~ p ~ '_steering_wheel_heat',
  'Heated steering wheel': 'binary_sensor.' ~ p ~ '_heated_steering_wheel',
  'Driver seat heat':      'select.' ~ p ~ '_seat_front_left_heat',
  'Alarm':                 'switch.' ~ p ~ '_alarm',
  'Alarm sounding':        'binary_sensor.' ~ p ~ '_gear_guard_alarm',
  'Software':              'update.' ~ p ~ '_software',
  'Vehicle updates':       'binary_sensor.' ~ p ~ '_vehicle_updates',
  'No updates since':      'sensor.' ~ p ~ '_no_updates_since',
  'Gear selector':         'sensor.' ~ p ~ '_gear_selector',
  'Door front left':       'binary_sensor.' ~ p ~ '_door_front_left',
  'Door front right':      'binary_sensor.' ~ p ~ '_door_front_right',
  'Door rear left':        'binary_sensor.' ~ p ~ '_door_rear_left',
  'Door rear right':       'binary_sensor.' ~ p ~ '_door_rear_right',
  'Tire front left':       'sensor.' ~ p ~ '_tire_pressure_front_left',
  'Tire front right':      'sensor.' ~ p ~ '_tire_pressure_front_right',
  'Tire rear left':        'sensor.' ~ p ~ '_tire_pressure_rear_left',
  'Tire rear right':       'sensor.' ~ p ~ '_tire_pressure_rear_right',
  'Front left status':     'sensor.' ~ p ~ '_tire_pressure_front_left_status',
  'Front right status':    'sensor.' ~ p ~ '_tire_pressure_front_right_status',
  'Rear left status':      'sensor.' ~ p ~ '_tire_pressure_rear_left_status',
  'Rear right status':     'sensor.' ~ p ~ '_tire_pressure_rear_right_status',
  'Wi-Fi status':          'sensor.' ~ p ~ '_wi_fi_connection_status',
  'Wi-Fi network':         'sensor.' ~ p ~ '_wi_fi_network',
  'Wi-Fi strength':        'sensor.' ~ p ~ '_wi_fi_signal_strength',
  'Wi-Fi frequency':       'sensor.' ~ p ~ '_wi_fi_frequency',
  'Wi-Fi link speed':      'sensor.' ~ p ~ '_wi_fi_link_speed',
  'Cellular carrier':      'sensor.' ~ p ~ '_cellular_carrier',
  'Cellular mode':         'sensor.' ~ p ~ '_cellular_mode',
  'Cellular strength':     'sensor.' ~ p ~ '_cellular_signal_strength'
} %}
{% for label, id in ids.items() -%}
{{ label }}: {{ states(id) }} {{ state_attr(id, 'unit_of_measurement') or '' }}{{ '' if device_id(id) else '   <-- NOT FOUND' }}
{% endfor %}
Devices these belong to: {{ ids.values() | map('device_id') | reject('none') | unique | list | length }} (must be 1)
```

The result lists a label, the current state and the unit. It prints no entity IDs.

- **A row marked `NOT FOUND`** means that entity does not exist under that name. Either the
  vehicle does not have it, which is fine (an R2 has no tailgate), or your install gave it a
  different ID. Find the real ID on the vehicle's device page and type it in full in
  `rivian_watch.yaml`, everywhere the default appears. Then reload **Template entities** and
  **Scripts**.
- **The eight Wi-Fi and cellular rows are marked `NOT FOUND`.** That is normal until you
  enable those sensors; see
  [Wi-Fi and cellular details](#optional-wi-fi-and-cellular-details). They are optional.
- **`Devices these belong to` is not 1.** The prefix matches entities of more than one
  vehicle. Fix the IDs before going on.
- **The lock, covers, climate and switches are all missing.** This usually means the
  integration's phone key is not paired with the vehicle. Readings still work; controls stay
  unavailable until it is.
- **The snapshot's state is `stale`.** The integration has heard nothing from the vehicle for
  ten minutes. The watch shows "Vehicle data stale" and offers no controls until it reports
  again.
- **The snapshot's state is `unknown`.** The `Vehicle updates` sensor is missing or
  unavailable.

Do not use **Developer Tools → States → Set state** to test anything. It changes what HA
displays, not the vehicle.

### What the watch says after sign-in

| Watch shows | Meaning | What to do |
| --- | --- | --- |
| Vehicle data, last read time | Connected. | Nothing. |
| "Signed in" and a note about the package | Sign-in worked; `sensor.rivian_watch_snapshot` was not found. | Recheck step 3, then refresh. Do not sign in again. |
| Blocked by proxy sign-in | Something in front of HA answered with a login page, a redirect or a block instead of HA. | See below. |
| HA offline | The watch could not reach the address, or HA returned a server error. | Check the watch's own network, and that the address works from outside your home. |
| Sign in again | HA no longer accepts this watch's sign-in. | Settings → Reconnect. |
| Check HA package / Unexpected HA reply | The snapshot is missing its schema version or is not valid. | Compare your file with the example. |
| Phone isn't connected / cancelled / expired | Sign-in did not complete. | Retry. The address is kept. |
| "The sign-in reply didn't match this request", with a Details line | The phone came back with an answer the watch could not tie to the request it had just made. The watch discards it and signs nothing in. | Try once more with a single tap, finishing in the browser tab that opens. If it repeats, open an issue and include the Details line: it names which part differed and contains no code, state or server address. |

**If it says "Blocked by proxy sign-in".** The phone's browser reached HA but the watch's own
request did not. That is a proxy or access service in front of HA, not HA itself: HA answers
its API with JSON, never with an HTML login page. The usual causes are an access policy on
the hostname, or a bot or browser-integrity challenge. The watch sends an ordinary HTTPS
request with an HA access token and cannot pass an interactive challenge, and the app will
never hold a proxy secret. Whether to exempt the paths the watch uses (`/auth/token`,
`/auth/revoke`, `/api/states/sensor.rivian_watch_snapshot`, and
`/api/services/script/rivian_watch_command` if you turn on controls) is your decision. Do not
weaken a policy just to make this work.

### A control is missing or cannot be pressed

A control is offered only when all of these are true:

- its action is in both `supported_actions` and `allowed_actions` on the sensor;
- **Vehicle controls** is on in the watch's Settings;
- the watch has a screen lock and is unlocked;
- the reading is fresh: no warning on the tile.

### What the watch says after a tap

| Watch shows | Meaning |
| --- | --- |
| Not sent • Not enabled | The action is not in `allowed_actions`, or controls are off. |
| Not sent • Not parked / Vehicle stale / Unavailable | The script's own check refused it. |
| Not sent • Protected mode | Climate is in pet comfort, a hold or defrost. |
| Not sent • Car not ready | The car says the liftgate or tailgate may not move now: an obstacle, a trailer, a fault, or it is already moving. |
| Not sent • State changed | The car was no longer in the state the button was drawn for. |
| Not sent • HA declined | Home Assistant refused the call. |
| Not sent • HA offline | The request never left the watch. |
| Not confirmed • Check status | The request went out; the result was not seen within about 30 seconds of HA's answer. Nothing is resent. Tap the time at the bottom of the tile to read again. |

If an action is sent and the vehicle does nothing, try the Rivian integration's own entity for
it on the vehicle's device page. If that does nothing either, the cause is the integration or
its phone key, not this package.

## Updating

A new version of this project may change the example file, for instance to add a reading or a
control.

1. Keep a copy of the `rivian_watch.yaml` you have installed.
2. Make a new one from the new example, with your prefix and your own `allowed_actions` line.
3. Replace the file in `packages/`, run **Check configuration**, then reload **Template
   entities** and **Scripts**.

You do not have to update the app and the package together. An older app ignores what it does
not know, and a newer app simply hides rows and controls an older package does not provide.

## Undoing everything

1. Delete `packages/rivian_watch.yaml`.
2. If you added the `packages:` line for this, remove it.
3. Check the configuration and restart HA.
4. In **Settings → Devices & services → Entities**, search `rivian_watch`. Anything left is
   shown as "no longer provided"; select it and delete it.
5. Remove the watch's access: **Settings → Disconnect** on the watch, or in HA your
   **profile → Security → Refresh tokens**. [watch-setup.md](watch-setup.md#5-removing-the-watchs-access)
   has the details.

Restoring the backup is never needed just to undo this.

## Notes

**What the snapshot holds.** Its state is `ok`, `stale` or `unknown`, taken from the
integration's own update warning. Each attribute is one tidied-up value: Rivian's many
charger states become one of six, and the lock entity and the lock sensor are cross-checked
and become `unknown` if they disagree. A value HA cannot provide is left empty; it is never
turned into zero, "unlocked" or "stopped". The snapshot holds no VIN or location, and the app
asks HA for nothing else. It does hold the vehicle's name, unless you
[leave it out](#the-vehicles-name). If you enable the optional Wi-Fi sensors it does
hold the name of the Wi-Fi network the vehicle is on. Changing it changes nothing on the vehicle.

**Background refresh.** While the tile is installed, the watch reads the snapshot about every
15 minutes when it has a network, at the system's discretion. Turn it off under the app's
Settings → Background refresh. Opening Details or tapping the time on the tile always reads
immediately.

**What has been tried.** These steps follow a setup that was done on Home Assistant OS with
Core 2026.12.2, integration 2.1.0 and an R2. The steps for undoing have been checked offline
only. The Wi-Fi and cellular sensors were enabled on that setup and the Connectivity screen
was used on the watch. The Tires and Doors screens were used with an R2 as well; a real tire
warning has not been seen.
[compatibility.md](compatibility.md) has the details.
