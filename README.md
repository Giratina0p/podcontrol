# PodControl

Control AirPods Pro 2 from an Android phone. Battery insights, noise control, custom button actions and in-ear detection. No root, no account, no internet permission.

<p>
  <img src="docs/home.png" width="190" alt="AirPods tab: battery, noise control, in-ear detection">
  <img src="docs/battery.png" width="190" alt="Battery tab: insights and 24-hour chart">
  <img src="docs/buttons.png" width="190" alt="Buttons tab: actions for each bud">
  <img src="docs/sound.png" width="190" alt="Spatial tab: spatial effect and phone sound settings">
</p>

*Screenshots show demo data.*

> **Status:** early version. It connects and controls noise modes on real AirPods Pro; other features are still being confirmed. Please open an issue with your phone, Android version and what happened.

## Features

**Battery**
- Level and charging state for the left bud, right bud and case. The case keeps its last seen level.
- Estimated listening time left, drain per hour, and how long a full charge lasts
- Average drain for each noise mode
- Difference between left and right
- Chart of the last 24 hours. History is kept for 14 days, on the phone only.

**Noise control**
- Noise cancelling, Transparency, Adaptive and Off
- Quick Settings tile that switches between noise cancelling and Transparency

**Buttons, set for each bud**
- Press once, twice or three times: play/pause, next, previous, volume up, volume down, mute, switch noise mode, or nothing
- Press and hold: switch noise mode, or assistant
- Choose which noise modes press-and-hold goes through
- Press speed, hold duration, swipe for volume, and what one press does in a call

**In-ear detection**
- Music pauses when a bud comes out and resumes when it goes back in within 10 minutes
- It never starts music it did not pause, and leaves calls alone

**Spatial effect**
- Stereo widening made on the phone, with adjustable strength
- Shortcut to the phone's own sound effects, such as Dolby Atmos on Samsung

## Requirements

- AirPods Pro 2. Other models may partly work.
- Android 17, which is One UI 9 on Samsung. The app installs on Android 16, but the AirPods link is likely to fail there because of a Bluetooth bug fixed in Android 17.
- Designed for the Samsung Galaxy Z Flip7.

## Install

1. Pair the AirPods in the phone's Bluetooth settings. Open the case and hold the back button until the light blinks white.
2. Download [PodControl-1.4.apk](PodControl-1.4.apk) on the phone, open it, and allow installing from unknown sources. Or [build it yourself](#build). If you have version 1.1 or older, uninstall it first: the signing key changed.
3. Open PodControl and allow Bluetooth and notifications.
4. Set **Settings → Apps → PodControl → Battery → Unrestricted**. Otherwise the phone may stop the app, and custom button actions and in-ear pause stop with it.

## Limits

- **Spatial Audio is not Apple's Spatial Audio.** The AirPods have no spatial switch to turn on; the phone makes the effect. There is no head tracking, and some phones may not support the effect.
- Android does not let an app switch Dolby Atmos or its own spatial audio, so PodControl only opens the settings.
- Button presses changed from the default work only while the app is running. Default ones run in the AirPods.
- Head gestures are not included.
- AirPods firmware updates still need an Apple device.

## Troubleshooting

| Problem | Try |
| --- | --- |
| "No control link" | Check for Android 17. Put the AirPods in the case, wait 10 seconds, take them out. |
| It connects, then drops | Turn off Bluetooth on nearby Apple devices. They can take the AirPods over. |
| Custom buttons stop working | Set battery use to Unrestricted (install step 4). |
| Battery shows "No data" while connected | Update to 1.4 or later. Then wait 30 seconds. |
| Music does not pause or resume | Open the AirPods tab, tap **Show events**, take a bud out and put it back. Include those lines in an issue. |
| Insights say "Not enough data" | Listen for about 15 minutes. |
| Spatial effect says "Waiting" | Restart playback in your music app. |

## Privacy

The app has no internet permission, so it cannot send data anywhere. Battery history and settings stay in the app's storage; Android's own backup may include them if you use it.

## Permissions

| Permission | Why |
| --- | --- |
| Nearby devices (Bluetooth) | Talk to the AirPods |
| Notifications | Show battery and noise mode while connected |
| Foreground service | Stay connected in the background, only while the AirPods are linked |
| Modify audio settings | Spatial effect |

## Build

You need JDK 21 and the Android SDK with API level 37.

```sh
./gradlew testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`.

Release builds are signed only if `sideload.jks` and `keystore.properties` are in the project root. They are not in the repository, so without them the release APK is unsigned.

| File | What it does |
| --- | --- |
| `Protocol.kt` | Encodes and decodes AirPods packets |
| `Pods.kt` | Connection and state |
| `PodsService.kt` | Background service and button actions |
| `Insights.kt` | Battery estimates |
| `EarPause.kt` | In-ear pause and resume |
| `Spatial.kt` | Spatial effect |

PodControl uses a hidden Android Bluetooth API, so a system update could break it.

## Credits

Protocol details come from the public documentation of [LibrePods](https://github.com/librepods-org/librepods). The connection method was checked against [Apods](https://github.com/miztaadam/apods) (MIT).

PodControl is an independent project, not affiliated with or endorsed by Apple or Samsung. AirPods is a trademark of Apple Inc.
