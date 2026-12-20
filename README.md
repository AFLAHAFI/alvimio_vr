# ALVIMIO Vision

Mixed reality on your phone, right in the browser. Floating apps sit in the room around you. Turn your phone to look around, and control everything with your hand.

Built by **ALVIMIO Technologies**.

## Try it

1. Enable GitHub Pages for this repo: **Settings → Pages → Deploy from a branch → `main` / root**.
2. Open `https://aflahafi.github.io/alvimio_vr/` in **Chrome on Android**.
3. Tap **Enter Vision**, then allow camera and motion access.
4. Turn the phone to landscape. Use it in your hand or in a VR box.

The page must load over HTTPS, or the camera stays blocked.

## Controls

| Action | How |
| --- | --- |
| Click | Pinch thumb and index finger |
| Move a window | Pinch and hold its title bar, then move your hand |
| Scroll a window | Pinch and drag inside it |
| Slider | Pinch on it and slide |
| Look around | Turn the phone (no gyro: drag the background) |
| Recenter | 🎯 button, or the `r` key |
| Lock view | 🔒 button freezes the view, handy when lying down |
| Environment | 🌌 button cycles Real, Dim and Space |

Touch works everywhere too.

## Apps

Home, YouTube, Wikipedia (English and Malayalam), Weather, Clock with world times, Timer, Notes with voice typing (English and Malayalam), Calculator, Air Draw, Photos, Ambient sounds, Maps, Pinch Pop game, Laptop Cast and Settings.

Window positions, sizes and settings are saved on the phone.

## Laptop Cast

1. Open **Laptop Cast** in Vision. A 6-digit code appears.
2. On a computer, open `cast.html` from the same site and enter the code.
3. Press **Start casting** and choose a screen or tab.

The stream goes directly between the devices over WebRTC. The free PeerJS server only helps them find each other.

## Tech

- Three.js `CSS3DRenderer` places real HTML windows in 3D space.
- Device orientation drives the camera, with adaptive smoothing.
- MediaPipe Hand Landmarker tracks the hand. Pinch detection uses hysteresis, and the cursor uses one-euro style smoothing.
- One static `index.html`. No build step and no server code.

## Files

- `index.html` - the app
- `cast.html` - laptop screen sender
- `manifest.webmanifest`, `icon.svg` - install as an app from Chrome

Inspired by the SK Vision idea by Sudhakaran7. All code here was written from scratch.

## Android app (native)

The `android/` folder holds the native ALVIMIO Vision app (Kotlin). It runs faster and smoother than the web version.

**Install on your phone**

1. On the phone, open `https://github.com/AFLAHAFI/alvimio_vr/releases/latest`.
2. Tap the `ALVIMIO-Vision-v….apk` file to download it.
3. Open the download and tap **Install**. If Android asks, allow installs from your browser for this one time.

**Controls (v1.1, hand gestures ported from SK Vision)**

- ☝ Point your index finger and hold still = click (a ring fills up).
- 🤏 Pinch = click. Pinch and move = scroll or drag.
- Pinch and hold still on a screen = grab it, then move your hand to move it.
- While grabbing, pinch with your other hand, then pull apart = bigger, push together = smaller.
- 🖐 Open palm held still = round app ring around your hand. ✊ Fist = close it.
- ⌨ Keyboard: a floating VR keyboard you can grab and move. Tapping a web text box opens it.
- ⬇ Update in the app ring: downloads the newest APK from Releases and opens Android's installer.

**How it's built**

- CameraX for passthrough, MediaPipe Hand Landmarker (GPU) for hands, game rotation vector for head tracking.
- One Euro filtering, pinch hysteresis, a pre-pinch position lock and button snapping keep clicks accurate.
- GitHub Actions (`.github/workflows/android.yml`) builds the APK and publishes it to Releases on every push to `android/`.

**Signing key:** the key is not in this repo. The workflow reads it from GitHub Secrets: `KEYSTORE_B64` (base64 of the .jks), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Without them, each build gets a temporary key, and you must uninstall before installing a newer build.

Hand gesture design (dwell click, grab, two-hand resize, palm app ring, hand drawing) is ported from [SK Vision](https://github.com/Sudhakaran7/SK-Vision) by Sudhakaran7, MIT License.
