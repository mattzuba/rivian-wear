# Building from source

You do not need any of this to use the app: a ready-made APK is on the
[Releases page](../../../releases/latest). This page is for building it yourself, trying the
demo in an emulator, or changing the code.

## What you need

- [Android Studio](https://developer.android.com/studio), which brings the Android SDK, an
  emulator and a JDK. The project compiles against Android API 37.2.
- For the Home Assistant package check only: Python 3 with PyYAML and Jinja2.

Everything on this page can be done inside Android Studio. The next section says where the
`./gradlew` commands go and which buttons do the same work.

## Working in Android Studio

Menu names move a little between versions of Android Studio.

**Open the project.** Choose **File › Open** and pick the project folder, the one that holds
`settings.gradle.kts`. Android Studio then runs a *Gradle sync*: it downloads Gradle and the
libraries and reads the build files. The first sync takes a few minutes. If it reports a
missing SDK platform, accept its offer to install it.

**Run a `./gradlew` command.** There are two places, and both run the same thing.

- *The Terminal.* Open **View › Tool Windows › Terminal**. It starts in the project folder,
  so a command from this page can be pasted as it is. On Windows, type `gradlew` in place of
  `./gradlew`. The terminal uses your system's Java, not Android Studio's. Gradle needs a
  full JDK, version 17 or newer. If your system has none, or only a runtime, point
  `JAVA_HOME` at the `jbr` folder inside the Android Studio installation first:

  ```bash
  export JAVA_HOME="<Android Studio folder>/jbr"
  ```

  On a Mac that folder is `/Applications/Android Studio.app/Contents/jbr/Contents/Home`.

- *Run Anything.* Press **Ctrl** twice and type the command with `gradle` in place of
  `./gradlew`, for example `gradle :wear:testDemoDebugUnitTest`. The **Execute Gradle Task**
  button at the top of the Gradle tool window (**View › Tool Windows › Gradle**) opens the
  same box. This way uses Android Studio's own JDK, so `JAVA_HOME` does not matter. The
  output appears in the Run or Build tool window at the bottom.

**Pick what to build.** Open **View › Tool Windows › Build Variants** and set the variant of
`:wear`. A variant is a flavor plus a build type, both explained under [The builds](#the-builds):
`demoDebug` for the demo, `liveDebug` for the app that talks to Home Assistant,
`liveSideload` for a real watch. The variant decides what the Run button installs. It also
decides which code the editor treats as active: the demo's sources and the tests in
`wear/src/testDemo/` with a demo variant, the Home Assistant client and `wear/src/testLive/`
with a live one.

**Run the app.** Choose a device in the toolbar's device list, leave the configuration next
to it on `wear`, and press the green **Run** arrow. Android Studio builds the chosen variant
and installs it on that one device. Look at the device list before pressing Run: a phone
attached over `adb` appears there beside the watch or emulator. Run opens the app's Details
screen; the tile still has to be added, as described under
[Try the demo in an emulator](#try-the-demo-in-an-emulator). To open the tile directly
instead, add a configuration of the type **Wear OS Tile** under **Run › Edit Configurations**
and choose the `wear` module.

The Run button builds without `-PrivianCommands=true`. A build with controls is made
with the command under [The builds](#the-builds) and installed with `adb`.

**Run tests.** Open a test file and click the green arrow in the margin beside a test or its
class, or right-click a test folder and choose **Run tests**. Only the tests of the active
variant can be run this way. To run everything, use the Gradle commands under
[Build, test, lint](#build-test-lint); they cover both flavors whatever variant is selected.

**Lint** is run with its Gradle command. The warnings the editor shows as you type are a
subset of it.

## The builds

There are two flavors of the app and they install side by side.

| Flavor | Application ID | What it is |
| --- | --- | --- |
| `demo` | `dev.zuba.rivian.demo` | The tile, the app screens and the safety logic against built-in made-up data. It has no network permission and cannot reach a Home Assistant server or a vehicle. |
| `live` | `dev.zuba.rivian` | Signs in to your Home Assistant and reads the snapshot sensor. |

A `live` build from source is **read-only** unless you ask for controls when building:

```bash
./gradlew :wear:assembleLiveSideload -PrivianCommands=true
```

Without `-PrivianCommands=true` the app has no Vehicle controls setting and makes no command
request, whatever Home Assistant allows. The APK on the Releases page is built with it. Either
way, controls stay off until they are turned on in the watch's Settings and in Home Assistant.

Build types:

| Build type | Use |
| --- | --- |
| `debug` | Development and tests. Lists stutter on a real watch because nothing is optimized. |
| `sideload` | For a real watch. Shrunk and optimized like a release, signed with your computer's debug key. |
| `release` | For publishing. Shrunk and optimized. Signed with your release key once you have set one up ([Signing a release](#signing-a-release)); unsigned until then, and Android will not install an unsigned APK. |

An APK you build is signed with your own key. Android will not install it over an APK signed
with a different key, such as one from the Releases page, or the other way round. The installed
app has to be removed first, which also removes its sign-in.

## Build, test, lint

```bash
./gradlew :wear:testDemoDebugUnitTest :wear:testLiveDebugUnitTest
```

```bash
./gradlew :wear:lintDemoDebug :wear:lintLiveDebug
```

```bash
./gradlew :wear:assembleDemoDebug :wear:assembleLiveDebug
```

```bash
./gradlew :wear:assembleLiveSideload
```

Never use Gradle's `install…` or `connected…` tasks if more than one device is attached: they
install on every one of them. Install with `adb -s <serial>` instead.

| Output | Where |
| --- | --- |
| Demo APK | `wear/build/outputs/apk/demo/debug/wear-demo-debug.apk` |
| Live APK, debug | `wear/build/outputs/apk/live/debug/wear-live-debug.apk` |
| Live APK for a watch | `wear/build/outputs/apk/live/sideload/wear-live-sideload.apk` |
| Live APK, release | `wear/build/outputs/apk/live/release/wear-live-release.apk`, or `wear-live-release-unsigned.apk` without a release key |
| Demo APK, release | `wear/build/outputs/apk/demo/release/wear-demo-release.apk`, or `wear-demo-release-unsigned.apk` without a release key |
| Tile previews | `wear/build/outputs/tile-previews/` |
| Test reports | `wear/build/reports/tests/test{Demo,Live}DebugUnitTest/index.html` |
| Lint reports | `wear/build/reports/lint-results-{demo,live}Debug.html` |

The read-only build and the build with controls write the same `sideload` file, so each
replaces the other.

The demo test run writes the tile previews: every demo scenario at 204 dp and 228 dp (the
41 mm and 45 mm Pixel Watch), a contact sheet for each size, a large-font sheet, a sheet of
short and long vehicle names, a sheet of the charging ring at stages of its pulse, a sheet of
the mark at the charge limit, a sheet of the widest charging texts, a sheet of the widest
texts for something open, and a sheet of the widest cabin temperatures. Look at the
contact sheets after any change to the tile layout. The same folder gets the Doors and Tires screens (`doors-screen_…`, `tires-screen_…`) and
their buttons in Details (`doors-button_…`, `tires-button_…`), and a two-line status on Details and
Doors (`details-status_…`, `doors-status_…`), at several sizes and font scales. Android Studio also shows live tile previews from
[TilePreviews.kt](../wear/src/demo/kotlin/dev/zuba/rivian/demo/TilePreviews.kt).

## Try the demo in an emulator

No vehicle, Home Assistant or watch is needed.

1. In Android Studio's Device Manager, create a **Wear OS Large Round** device with a recent
   system image, and start it.
2. Run the `wear` configuration with the `demoDebug` variant, or install the demo APK:

   ```bash
   adb -s <emulator-serial> install -r wear/build/outputs/apk/demo/debug/wear-demo-debug.apk
   ```

3. Add the tile: long-press the watch face, choose **Tiles**, then **Add tile**, then
   **Rivian Demo**. Swipe left from the watch face to reach it.

The tile can also be added and shown from the command line:

```bash
adb -s <emulator-serial> shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE --es operation add-tile --ecn component dev.zuba.rivian.demo/dev.zuba.rivian.tile.RivianTileService
```

```bash
adb -s <emulator-serial> shell am broadcast -a com.google.android.wearable.app.DEBUG_SYSUI --es operation show-tile --ei index 0
```

Using the demo:

- A fresh install shows **Set up**. The demo fills in `https://ha.example.org`. **Continue**,
  then **Sign in on phone** imitates the phone hand-off with a short delay. No browser opens.
- Tap the readings at the top of the tile to open Details. All controls are there, along with
  **Settings**.
- **Settings › Demo scenarios** switches between 52 made-up situations: each vehicle, a long
  vehicle name and none, every battery level the ring must draw, every liftgate and frunk
  state, connectivity present, away from Wi-Fi and not reported, tire pressures with a warning,
  with a puncture and a tire missing, in bar and not reported, one door open, everything open,
  one door not reported and no doors reported, and each kind of trouble
  (stale data, Home Assistant offline, sign-in expired, command not confirmed and so on). It
  also switches between a locked and an unlocked watch, and sets how the imitated sign-in ends.
- Demo commands take effect after a realistic delay, so "Starting climate…" and "Locking…"
  are visible before the result.

## Checking token storage

The Android Keystore does not exist on a desktop JVM, so the encrypted token storage has its
own small on-device test. Build it, then install and run it on an emulator by serial:

```bash
./gradlew :wear:assembleLiveDebug :wear:assembleLiveDebugAndroidTest
```

```bash
adb -s <emulator-serial> install -r wear/build/outputs/apk/live/debug/wear-live-debug.apk
```

```bash
adb -s <emulator-serial> install -r wear/build/outputs/apk/androidTest/live/debug/wear-live-debug-androidTest.apk
```

```bash
adb -s <emulator-serial> shell am instrument -w dev.zuba.rivian.test/androidx.test.runner.AndroidJUnitRunner
```

## Checking the Home Assistant package

```bash
python3 home-assistant/tools/check_package.py
```

This renders the templates in `home-assistant/rivian_watch.example.yaml` against made-up
states, and runs its command script through a table of situations: nothing allowed, each
refusal, and each action from the state it applies to. It also checks that the script
contains exactly its fourteen fixed actions, and that the file as first installed refuses
every command. It imitates Home Assistant's
template helpers; it is not Home Assistant. Run it after any change to the package or script.

## Signing a release

This is only for publishing your own builds. Every APK carries a signature, and Android
installs an update only when it is signed with the same key as the app already on the watch.
A release key is therefore made once and used for every later release.

**1. Create the key.** `keytool` comes with every JDK, including the one in Android Studio's
`jbr/bin` folder. Run this yourself, in your own terminal. Put the key file outside the
project folder.

```bash
keytool -genkeypair -v -keystore "$HOME/rivian-wear-release.jks" -alias rivian-wear -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Rivian for Pixel Watch"
```

It asks for a new password, twice. Nothing else is asked.

- `-dname` is the name written into the certificate. Anyone who has the APK can read it, so
  put nothing there you would not publish. A project name or your own name both work.
- `-validity 10000` is about 27 years. A key that has expired cannot sign an update.
- `-alias` is the name of the key inside the file.

**2. Keep it.** Copy the key file somewhere safe, and keep the password in a password
manager. If you lose either, you can never publish an update that installs over the
existing app: everyone would have to remove it and sign in again. If someone else gets both,
they can make an update that installs over yours.

**3. Tell the build where it is.** Copy `keystore.properties.example` to
`keystore.properties` in the project root and fill in its four lines: the path of the key
file, the password, the alias, and the password again. Git ignores `keystore.properties`,
`*.jks` and `*.keystore`. Never commit any of them, and never paste the password anywhere
else.

**4. Build.** Give the build its version:

```bash
./gradlew :wear:assembleLiveRelease -PrivianCommands=true -PrivianVersion=1.2.3
```

The result is `wear/build/outputs/apk/live/release/wear-live-release.apk`. Leave out
`-PrivianCommands=true` for a build that can only read.

The demo app is signed with the same key. The key belongs to the `release` build type, not
to one flavor:

```bash
./gradlew :wear:assembleDemoRelease -PrivianVersion=1.2.3
```

The result is `wear/build/outputs/apk/demo/release/wear-demo-release.apk`. It is a separate
app (`dev.zuba.rivian.demo`), so it installs beside the live one.

**5. Check the signature.** `apksigner` is in the Android SDK's `build-tools` folder.

```bash
apksigner verify --print-certs wear/build/outputs/apk/live/release/wear-live-release.apk
```

It prints the certificate's name and its SHA-256 fingerprint. The fingerprint is the same
for every release made with this key, demo or live. Publishing it in the release notes lets people check
that a download is yours.

**6. For each later release, use a higher version.** Android refuses to install a lower
version over a higher one. [Version numbers](#version-numbers) has the rule.

A `sideload` or `debug` build is signed with a different key. Moving a watch from one of
those to a release build means removing the app once and signing in again.

## Version numbers

No file holds the version. A build takes it from `-PrivianVersion`, which must be three
numbers such as `1.2.3`. Anything else stops the build.

Android compares two installs by a single whole number, the version code. The build works it
out from the same three numbers: major × 10000 + minor × 100 + patch. So `0.1.0` is 100,
`1.2.3` is 10203, and a higher version always installs over a lower one. Minor and patch
therefore stop at 99.

A build without `-PrivianVersion` is a development build: version `0.0.0-dev`, code 1.
Android will not install it over a published release signed with the same key. Pass a
version at least as high as the installed one to do that.

## Checks on GitHub

Two workflows in `.github/workflows/` run on GitHub Actions. Neither installs anything or
contacts a Home Assistant server or a vehicle.

`checks.yml` runs on every pull request. It does not run on a push to `main`; a release
runs it again (see below). It runs the unit tests and lint for both flavors, builds the
debug apps, builds (but cannot run) the on-device token storage test, builds the optimized
apps with controls, and runs the
[Home Assistant package check](#checking-the-home-assistant-package). It uses no secret, so
a pull request from a fork gets the same checks. Each run keeps the tile previews as a
download named `tile-previews`, and the test and lint reports when something fails.

To make a failing check block merging, add the two jobs as required status checks in the
repository's branch protection settings.

## Publishing a release

`release.yml` runs when a release is published on GitHub. The release's tag is the version:
tag `v1.2.3` builds version 1.2.3. It runs the tests, lint and Home Assistant package check
from above on the tagged commit, without their builds. Then it builds the `release` type of
both apps, signs them, and attaches three files to the release:

| File | What it is |
| --- | --- |
| `rivian-wear-1.2.3.apk` | The live app, built with `-PrivianCommands=true` |
| `rivian-wear-demo-1.2.3.apk` | The demo app |
| `SHA256SUMS.txt` | Checksums of the two APKs |

**Once: give GitHub the signing key.** The workflow needs the key from
[Signing a release](#signing-a-release) as four repository secrets, under **Settings ›
Secrets and variables › Actions**. They hold the same four things as `keystore.properties`.

| Secret | Value |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | The key file, base64-encoded |
| `RELEASE_KEYSTORE_PASSWORD` | `storePassword` |
| `RELEASE_KEY_ALIAS` | `keyAlias` |
| `RELEASE_KEY_PASSWORD` | `keyPassword` |

With the [GitHub CLI](https://cli.github.com/) the key file never passes through the
clipboard. On a Mac, write `base64 -i` in place of `base64 -w0`.

```bash
base64 -w0 "$HOME/rivian-wear-release.jks" | gh secret set RELEASE_KEYSTORE_BASE64
```

```bash
gh secret set RELEASE_KEYSTORE_PASSWORD
```

The second form asks for the value without showing it; use it for the other three. GitHub
never shows a secret again and hides it in logs. A pull request from a fork cannot read
secrets. Anyone who can push a branch to the repository itself can, by changing a workflow,
so give that right only to people you would give the key.

**For each release:**

1. On GitHub, open **Releases › Draft a new release**. Under **Choose a tag**, type a new tag
   such as `v1.2.3` and choose **Create new tag on publish**. Write the notes and publish.
2. Watch the **Release** run under **Actions**. It takes several minutes, and the release
   has no files until it finishes.
3. The run's summary shows the signing certificate's SHA-256 fingerprint and the checksums.
   The fingerprint must be the same for every release.

A tag that is not `v` and three numbers fails the run in its first step, before anything is
built. A release marked as a pre-release is built the same way; links to the "latest
release" skip it, which makes a pre-release a safe first try.

If a run fails for a reason outside the code, such as a missing secret, fix that and choose
**Re-run jobs**. The workflow can also be started by hand under **Actions › Release › Run
workflow**: choose the release's tag under **Use workflow from**. Either way the run uses
the code and the workflow file as they are at the tag. If one of those was wrong, publish
the fix as the next version.

## Running the workflows on your computer

[act](https://github.com/nektos/act), also installed as `gh act`, runs both workflows in a
container. It is a way to try a change to them before pushing. A full run takes 15 to 20
minutes. Three things differ from GitHub:

- act's standard image has no Android SDK. The container gets a folder that holds only your
  accepted SDK licence, named as `ANDROID_HOME`; the build downloads the rest into it.
- The steps that upload artifacts and attach files to a release are skipped under act.
- act uses the files in your folder, not a tag. The release workflow takes its tag from an
  event file.

Once, copy the licence from your SDK folder into a container volume:

```bash
tar -C "$HOME/Android/Sdk" -c licenses | docker run --rm -i -v rivian-act-sdk:/sdk catthehacker/ubuntu:act-latest tar -x -C /sdk
```

The checks:

```bash
gh act pull_request -W .github/workflows/checks.yml -P ubuntu-latest=catthehacker/ubuntu:act-latest --container-options "-v rivian-act-sdk:/opt/android-sdk" --env ANDROID_HOME=/opt/android-sdk
```

The release workflow needs two more things. One is an event file, kept outside the project,
that says which tag was published:

```json
{"action": "published", "release": {"tag_name": "v0.0.1"}}
```

The other is the four secrets. Use a throwaway key made for the test, never your release
key. With `-s NAME` and no value, act reads the secret from the environment variable of
that name:

```bash
gh act release -e <event-file> -W .github/workflows/release.yml -P ubuntu-latest=catthehacker/ubuntu:act-latest --container-options "-v rivian-act-sdk:/opt/android-sdk" --env ANDROID_HOME=/opt/android-sdk -s RELEASE_KEYSTORE_BASE64 -s RELEASE_KEYSTORE_PASSWORD -s RELEASE_KEY_ALIAS -s RELEASE_KEY_PASSWORD
```

`gh act` hands the run your own GitHub sign-in. That is why the step that attaches files to
a release never runs under act.

## Source layout

```
wear/src/main/kotlin/dev/zuba/rivian/
  domain/   Pure Kotlin: snapshot model, per-control decisions, view-state reducer,
            command coordinator, server address validation
  data/     Single-use tap IDs
  tile/     Tile service, tile controller, tile layout
  ui/       Compose screens: details, confirm, setup, settings
wear/src/demo/   Demo backend, made-up scenarios, scenario picker, Studio previews
wear/src/live/   Home Assistant client: snapshot parser, HTTPS calls, sign-in,
                 encrypted token storage, background refresh
wear/src/test/, wear/src/testDemo/, wear/src/testLive/   Unit and Robolectric tests
wear/src/androidTestLive/   On-device token storage test
home-assistant/  The package to add to Home Assistant, and its offline check
docs/            Guides, and the images the README uses
```

The tile and the app screens draw the same view state, produced by one reducer
(`ViewStateReducer`). The live flavor is the only code that may use the network, and
`HaApi` holds every network call it can make. [safety.md](safety.md) lists the rules the code
keeps and the tests that hold it to them.

Tests for the Home Assistant client run against a fake Home Assistant served over HTTPS on
the local machine, with a clock the test controls. No test contacts a real server.

## Versions

| | |
| --- | --- |
| Gradle (wrapper) | 9.6.1 |
| Android Gradle Plugin | 9.5.3 |
| Kotlin and Compose compiler | 2.5.0 |
| Java target | 17 |
| compileSdk / targetSdk / minSdk | 37.2 / 37 / 33 |
| Wear Tiles / ProtoLayout | 1.6.2 / 1.4.2 |
| Compose for Wear OS (Material 3) | 1.7.2, Compose BOM 2026.12.00 |
| DataStore | 1.3.0 |
| OkHttp (live flavor only) | 5.5.1 |
| WorkManager (live flavor only) | 2.12.0 |
| Wear phone interactions (live flavor only) | 1.1.1 |
| Robolectric | 4.18.1 |

All versions are pinned in [gradle/libs.versions.toml](../gradle/libs.versions.toml).

The app identifies itself to Home Assistant by its own Wear OS callback address,
`https://wear.googleapis.com/3p_auth/dev.zuba.rivian`. Home Assistant shows that address on
its sign-in page and accepts it without fetching anything, so there is no page to host. The
address contains the application ID: if you change one, change the default in
`wear/build.gradle.kts` too. A test fails if they drift apart.

`-PrivianOauthClientId=<url>` builds with a page you host as the identity instead. That page
must declare the callback address in a `<link rel="redirect_uri" href="…">` tag, and this has
not been tried against a running Home Assistant. Never use another app's identity.

## Images in the README

The tile images in `docs/images/` are copies of the 228 dp previews the demo tests write, with
the corners made transparent. The Details and confirmation images are screenshots of the demo
app in an emulator. All of them show made-up data.
