# Spud

Mac app for Spigen SA-TW P10 earbuds: noise control, equalizer, balance, gaming and sleep modes, touch controls, rename, reset, battery. Unofficial; not affiliated with Spigen.

## Build and run

    ./build.sh install
    open /Applications/Spud.app

Needs macOS 14+ and the Xcode Command Line Tools. macOS asks for Bluetooth access on first launch.

The icon is drawn by `tools/make-icon.swift`. To regenerate it:

    swift tools/make-icon.swift /tmp/Spud.iconset
    iconutil -c icns /tmp/Spud.iconset -o Resources/Spud.icns

`swift run P10Checks` checks the packet code against bytes captured from real earbuds.

## Android

`android/` holds the Android version (Android 8+, Kotlin and Jetpack Compose) with the same settings, plus a Quick Settings tile for noise control.

    cd android
    ./gradlew testDebugUnitTest assembleRelease
    adb install -r app/build/outputs/apk/release/app-release.apk

Release builds use the debug signing key, which is fine for your own phone but not for a store. To see the interface without earbuds, install the debug build and run `adb shell am start -n app.spud/.MainActivity --es demo Ready`.

`Protocol.kt` mirrors `Protocol.swift`. Change both together.

## Good to know

- Only earbuds paired with this Mac are controlled.
- The earbuds may accept one controlling app at a time. Close the Spigen app if they are not found.
- Firmware update is left out on purpose: a failed update can brick the earbuds. Use the Spigen app for that.

## Features beyond the Spigen app

| Feature | Notes |
| --- | --- |
| Find my EQ | Eight blind A/B rounds with your own music. Pairs are matched in loudness. The old equalizer is stored first and restored if the test is stopped, the app quits or the earbuds drop out. |
| Scenes | Noise control, equalizer, gaming and sleep together. |
| Battery history and alerts | 90 days, stored only on the device. The Mac logs while Spud runs; Android reads the advertisement about every 15 minutes while audio is connected. |
| Find my buds | Rising tone, signal meter, last seen. Location is optional and stays on the device. |
| Mic guard | The Mac switches microphone automatically. Android does not allow that, so the app guides you to the earbuds' "Phone calls" setting and shows whether it is off. |

The shared logic is in `Sources/P10Core/Features.swift` and `android/.../Features.kt`. Change both together.

To see the Mac interface without earbuds, run a debug build with `SPUD_DEMO=1` set.

## Two devices

No multipoint (two live audio connections) setting is known for this model, and Spud cannot add one: it would need new firmware. Instead, **Release** and **Use on this Mac** hand audio over. Settings use a separate Bluetooth LE link, so Spud can still change them without the Mac's audio connection.

## Audiophile presets

Eight tuned curves live in `TunedEQ` in `Sources/P10Core/Protocol.swift`. They are based on review consensus for this hardware, not on a measurement, because none is published. They cut rather than boost to avoid clipping, so they play quieter than Default; match the volume before comparing.

## Protocol

The P10 is a rebadged QCY HT07. Settings use BLE service `A001`; see `Sources/P10Core/Protocol.swift`.

| Characteristic | Use |
| --- | --- |
| `0007` | Firmware version, left then right |
| `0008` | Battery: left, right, case. Top bit means charging |
| `000B` | Equalizer: preset id (`FF` is custom), then 10 signed bands |
| `000D` | Touch controls: pairs of gesture id and action id |
| `1001` | Commands: `FF len id n data` |
| `1002` | State: `FF len`, then repeated `id n data` |
