# PodControl

AirPods Pro 2 control for Android 17 / One UI 9. No root. No internet permission.

Build (JDK 21, Android SDK 37):

    ./gradlew testDebugUnitTest assembleRelease

- `Protocol.kt`: AirPods packets
- `Pods.kt`: connection and state
- `PodsService.kt`: background service, button actions
- `Insights.kt`: battery estimates
- `Spatial.kt`: phone-side stereo widening
- `sideload.jks`: signing key, not in git. Updates need the same key. Without it, release builds are unsigned.

Protocol facts come from the public LibrePods documentation. Hidden socket call checked against Apods (MIT).
Not affiliated with Apple.
