# Patricia Overlay

An Android overlay that reads a Lichess board from the screen, runs the
[Patricia 5.1](https://github.com/Adam-Kulju/Patricia) chess engine, and draws
the best moves and arrows on top of the Lichess app.

It uses screen capture (`MediaProjection`) for realtime board reading. An
accessibility service is also used: it is the fallback screen reader if you
deny screen capture.

## Install

The release APK is in `dist/patricia-overlay-arm64-v8a-release.apk`.

- Android 11 (API 30) or newer, **arm64-v8a only**.
- Copy the APK to the phone, allow install from unknown sources, and open it.
- You do not need Android Studio or a PC after install.
- The debug APK (`dist/patricia-overlay-arm64-v8a-debug.apk`) is also there.
  The release APK has a different signature, so uninstall the debug build
  before you install the release APK.

### If Google says the app is dangerous

This APK is not from the Play Store, so Google Play Protect warns about it.
The APK is not broken; Google shows this warning for most apps installed from
an APK.

1. If you see **"For your security, your phone is not allowed to install
   unknown apps from this source"**: open **Settings → Apps → Special access
   → Install unknown apps**, and turn on your browser or file manager.
2. In the Play Protect dialog, tap **More details → Install anyway**.
3. If Play Protect blocks the install with no "Install anyway" button:
   open **Play Store → profile icon → Play Protect → gear icon**, turn off
   **Scan apps with Play Protect**, install the APK, then turn it back on.
4. If you have a PC with adb, `adb install -r patricia-overlay-arm64-v8a-release.apk`
   also skips the warning.

After install, on Android 13 and newer, you must still allow restricted
settings before you can turn on the accessibility service (see below).

## Use

1. Open **Patricia Overlay**.
2. Pick your colour (White or Black), the number of lines (1 or 3), and think
   time (0.50 s to 5.00 s). Tap **Start overlay**.
3. Allow **display over other apps** when asked. Return to the app.
4. Turn on **Patricia Overlay** in **Settings → Accessibility**. Return to the
   app.
   - On Android 13 and newer, the switch can be greyed out for apps installed
     from an APK. Open **Settings → Apps → Patricia Overlay → three dots →
     Allow restricted settings**, then turn the switch on.
5. Allow **screen capture** in the system dialog. This gives realtime frames.
   If you deny it, the app uses accessibility screenshots instead, which are
   slower. The app also asks for notification permission so the service can
   keep running; the overlay still works if you deny notifications.
6. Open the **Lichess** app and show the board in the **starting position**
   with your colour at the bottom (normal orientation). The overlay calibrates
   the pieces from that frame, then reads every move from the game. On your
   turn, Patricia starts and the arrows appear.
7. Tap **Sync** after you start a new game or if the board gets out of step.
   Tap **White** / **Black** in the panel to switch colour (this also resets
   calibration). Tap **Stop** to close the overlay.

The floating panel can be dragged by its header and collapsed with the
button on the right. If the panel covers the board, it moves below (or above)
the board automatically. You can also place it in the empty area next to or
below the board.

## How it works

- Screen capture via `MediaProjection` in a foreground service. Frames are
  read about every 0.14 s when no arrows are shown, and about every 0.65 s
  while arrows are shown. Frames are scaled to a 960 px long edge.
- If screen capture is denied, `PatriciaAccessibilityService`
  (`takeScreenshot`) reads the screen instead. That service only takes
  screenshots; it does not read text or control other apps.
- `BoardDetector` finds the 8x8 board with a checker-pattern search and edge
  alignment. `PieceClassifier` learns the piece images and colours from the
  starting position, then classifies each square on every frame.
- `GameTracker` matches each read board to the legal moves of the game, so
  single-frame misreads are ignored. It keeps the full timeline, so takebacks
  and redo work.
- `PatriciaEngine` runs the bundled engine binary through UCI with MultiPV.
  The top 1 or 3 moves are shown as numbered arrows (green, amber, blue) and
  as SAN moves with scores in the panel.
- Arrows are hidden for 115 ms before a capture only while they are shown. A
  panel that overlaps the board is hidden the same way.

## Fair play

Use this only for unrated games, games against bots, studies, and analysis.
Using engine help in rated games on Lichess is cheating and against the
Lichess rules.

## Build from source

Needs JDK 17, Android SDK platform 35 and build-tools 35.0.0. Gradle is
provided by the wrapper.

```sh
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

The release build is signed with `keystore/patricia-overlay-release.jks`
(alias `patricia-overlay`, store and key password `patricia-overlay`).
You can override the store password, key password and key alias with the
environment variables `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_PASSWORD` and
`RELEASE_KEY_ALIAS`. Keep this key safe: Android needs the same key for
every update of the app.

The arm64 engine binary is already in
`app/src/main/jniLibs/arm64-v8a/libpatricia.so`. To rebuild it, install the
Android NDK (27.2.12479018 tested) and run:

```sh
tools/build-engine.sh
```

It compiles `engine/` (Patricia 5.1, MIT licence) for arm64-v8a into the
`jniLibs` folder. Patricia uses 128-bit integers, so 32-bit ARM is not
supported. The APK contains only arm64-v8a native code.

## Limits

- The accessibility service must stay on while the overlay runs. If you turn
  it off, the overlay stops.
- Screen capture asks for permission each time you start the overlay.
- The board must be fully visible on screen and match the starting position
  when you calibrate. The app tracks the game from that frame onward; it does
  not read a position in the middle of a game.
- The board theme can be any colour scheme, but the piece images must be the
  ones on screen when you calibrate, on that board size.
- The overlay briefly hides its arrows during each screen read while arrows
  are shown.
- The app has not been tested on a phone yet.
