# Watch setup, removing access, and rolling back

How to put the app on a watch, how to take its access away again, and how to step back from
any stage. Home Assistant (HA) itself is covered in
[home-assistant-setup.md](home-assistant-setup.md).

Examples use `<watch-serial>` for the watch as `adb devices` lists it. **Every `adb` command
names its device with `-s`.** A phone or an emulator is often attached at the same time, and a
command without `-s` either fails or lands on the wrong one.

## 1. Get the app

Download `rivian-wear-<version>.apk` from the [latest release](../../../releases/latest) to
your computer.

There is one build of the app, and it includes the controls. They stay off until you turn on
**Vehicle controls** in the watch's Settings and allow actions in HA, so a fresh install only
reads.

The release also holds `rivian-wear-demo-<version>.apk`. That is a separate demo app with
made-up data. It cannot reach Home Assistant or a vehicle, and installs beside the real one.

To update later, download the newer file and install it the same way (section 3). The
sign-in is kept.

You can also build the app yourself: see [development.md](development.md). An app you built
and an app from the Releases page are signed with different keys, so one will not install
over the other. The installed one has to be removed first, which also removes its sign-in.

## 2. Connect the watch to `adb`

The watch and the computer must be on the same Wi-Fi network.

1. On the watch: **Settings → System → About → Versions**, tap **Build number** seven times.
   **Developer options** then appears under Settings.
2. **Settings → Developer options**: turn on **ADB debugging** and **Wireless debugging**.
3. Open **Wireless debugging → Pair new device**. The watch shows an address with a port and
   a six-digit code. On the computer, with the address and port the watch shows:

   ```bash
   adb pair <address>:<pairing-port>
   ```

   Type the code when asked.
4. Go back one screen. Wireless debugging shows a second address and port, different from
   the pairing one:

   ```bash
   adb connect <address>:<port>
   ```

5. Find the watch's serial:

   ```bash
   adb devices
   ```

The menu names are those of a Pixel Watch on a recent Wear OS and may differ slightly on
another watch. Pairing is remembered; after a restart of the watch only steps 4 and 5 are
needed, and the port in step 4 changes each time Wireless debugging is switched on.

## 3. Install or update

```bash
adb -s <watch-serial> install -r <path-to-the-downloaded.apk>
```

`-r` replaces the installed app and keeps its data, so the sign-in, the confirmed address and
the last readings survive an update.

When you are done, turn **Wireless debugging** off again. It is not needed to use the app, and
it costs battery.

## 4. Add the tile and sign in

Sign in as a **separate, non-admin HA user** made for the watch: in HA, **Settings → People →
Add person**, allow login, not an administrator, and not "local access only". HA does not
limit a signed-in app to particular entities, so a non-admin account keeps the wider risk
small.

1. On the watch face, long-press, choose **Tiles**, then **Add tile**, then **Rivian**.
2. Swipe to the tile and tap **Set up**. Type your HA address: only `https://` and the host,
   and a port if you use one. Not a dashboard link, and not `/api`. Tap **Continue**.
3. The watch shows the exact address it will use. Check it, then tap **Sign in on phone**.
   Nothing opens on the phone before this tap.
4. On the paired phone, a browser opens your HA sign-in page. HA names the app there as
   `https://wear.googleapis.com/3p_auth/dev.zuba.rivian`. Sign in, including any second
   factor. You never type a password or token on the watch.
5. The browser then shows a Google page asking whether to keep you signed in on your watch.
   Tap **Allow**: that is what sends the result to the watch.
6. The watch finishes the sign-in and reads your vehicle's data by itself.

The first sign-in needs the paired phone. After it, the watch reads HA over its own Wi-Fi or
LTE and the phone can be anywhere.

If the tile shows a message instead of your vehicle, see
[What the watch says after sign-in](home-assistant-setup.md#what-the-watch-says-after-sign-in).

Controls additionally need a screen lock on the watch (a PIN or pattern). Without one the
tile and Details still show everything, and every control is status only.

### Accent color

The battery ring, a control that is running and the app's main buttons share one accent
color. To change it, open the app, scroll to **Settings**, then **Accent color**, and pick
one. The tile redraws in it right away.

| | |
| --- | --- |
| Warm | Compass Yellow (the default), California Dune, Red Canyon |
| Green | Launch Green, Forest Green |
| Blue and purple | Catalina Cove, Rivian Blue, Storm Blue, Borealis |
| Neutral | Limestone, Esker Silver, Glacier White |

The names are Rivian's paints. The colors are screen approximations of them, not official
values, and the darker paints are lightened so they stay readable on a black watch face.
Paints that are close to black, such as Midnight and El Cap Granite, are left out for the
same reason.

Warnings are always amber, whichever accent is chosen. The choice is kept through updates,
Disconnect and a change of server; uninstalling the app resets it.

## 5. Removing the watch's access

**The normal way: Settings → Disconnect** on the watch. It asks HA to revoke the sign-in,
then erases the watch's copy of the sign-in, the address and the last readings, cancels
background refresh and switches Vehicle controls off. The watch then says one of two things:

| Watch says | Meaning | What is left to do |
| --- | --- | --- |
| "Disconnected. This watch's access was removed." | HA confirmed the revocation. | Nothing. |
| "Disconnected here, but Home Assistant couldn't be reached…" | The watch is clean, but HA still holds the sign-in. | Delete it in HA, as below. |

**From Home Assistant**, when the watch is lost, broken, or could not reach HA:

1. Sign in to HA in a browser **as the user the watch signed in with**.
2. Open your **profile** (your name at the bottom of the sidebar) → **Security** →
   **Refresh tokens**.
3. Find the entry whose client is `https://wear.googleapis.com/3p_auth/dev.zuba.rivian` and
   delete it. If there are several, the created and last-used dates tell them apart; deleting
   all of them only means signing in again.

From then on HA refuses the watch. At its next read the watch keeps showing the last values
with a "Sign in again" warning, stops contacting the server, and offers no controls.

For a lost watch, also empty `allowed_actions` in your package and reload **Template
entities** (below). That stops every command at once and does not depend on finding the right
token entry.

If the watch signed in as its own non-admin HA user, as the HA guide recommends, disabling or
deleting that user is a third way and affects nothing else.

Uninstalling the app erases everything on the watch but tells HA nothing. Use Disconnect
first, or delete the refresh token afterwards.

## 6. Rolling back

Each step undoes less than the one after it. Stop at the first that does what you want.
Reading keeps working through the first three.

| To | Do this | Undo |
| --- | --- | --- |
| Turn off one action | Remove its name from `allowed_actions` in `packages/rivian_watch.yaml`; **Developer Tools → YAML → Template entities** | Put the name back and reload |
| Turn off every action, for every device | Set `allowed_actions: "{{ [] }}"` and reload Template entities. The script then answers `rejected` / `not_enabled` to everything. | Restore the list and reload |
| Turn off controls on this watch only | **Settings → Vehicle controls** on the watch, so that it reads **Off · read-only** | Tap it again |
| Go back to an earlier version of the app | Disconnect, uninstall (next row), then install the older release. Android does not install an older version over a newer one. | Install the newer one over it |
| Remove the app | **Settings → Disconnect**, then remove the tile and uninstall: `adb -s <watch-serial> uninstall dev.zuba.rivian`, or from the watch's app list | Sections 3 and 4 |
| Remove everything from HA | [Undoing everything](home-assistant-setup.md#undoing-everything) in the HA guide | Steps 2 and 3 of the HA guide, and 5 for controls |

Notes on these:

- Emptying `allowed_actions` is the one that holds no matter what any watch does. The other
  switch, on the watch, protects only that watch.
- A newer app works against an older HA package and an older app against a newer one: fields
  either side does not know are ignored, and the controls that depend on them are hidden.
  So the app and the package can be rolled back separately.
- The files to roll HA back to are yours: the copy of `rivian_watch.yaml` you kept before an
  update, and the backup from step 1 of the HA guide.
- Restoring the HA backup is never needed just to undo this project.

## What has and has not been tried

- Done on a Pixel Watch: installing over `adb`, updating in place with the sign-in kept,
  adding the tile, and the phone sign-in.
- Not yet tried on a real watch and HA: Disconnect, deleting the refresh token in HA, turning
  Vehicle controls off again, uninstalling, and removing the package from HA. Disconnect,
  revocation, a refused sign-in and the switches are covered by automated tests against a
  fake HA. The `adb` and HA steps are written from Android's and Home Assistant's own
  behavior.
