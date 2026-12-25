# ALVIMIO Vision

Mixed reality on your phone. Windows float in your room, and you control them with your bare hands.

Built by **ALVIMIO Technologies**.

## Install on Android

1. On the phone, open `https://github.com/AFLAHAFI/alvimio_vr/releases/latest`.
2. Tap `ALVIMIO-Vision-v….apk` to download it.
3. Open the download and tap **Install**. If Android asks, allow installs from your browser this one time.

Needs Android 8 or newer. On phones that support Google ARCore, windows stay fixed in the room while you walk. The app also checks the camera picture: when ARCore slides although you stand still, nothing moves. When ARCore loses its place, for example at a plain wall, the app counts your steps. It also makes its own map of the room (`Atlas.kt`) in a short scan at the start, compares the camera picture with it, and puts the windows back when ARCore was wrong. The map stays on the phone: only numbers that describe small marks, no pictures. **Sit mode** in the settings is for the chair: windows cannot move at all. On other phones the app watches the camera picture itself to find out how you move. While you stand or sit, windows do not move at all; after some walking they can be a little off, and **Recenter** puts them back. A phone that also has no gyro sensor keeps windows in their direction only.

## Hands

| Do this | And this happens |
| --- | --- |
| 🤏 Pinch | Click, also on the keyboard. Pinch and move to scroll |
| ☝ Point at a key and bend the finger | Types that key |
| ☝ Point and hold still | Click without pinching |
| ↔ Pinch a corner or side and pull | Resize. The opposite corner stays where it is |
| Pinch the white line below or the title, or pinch and hold inside | Move the window anywhere. Reach out or pull in to change distance |
| 🙌 Pinch with both hands | Pull apart or together to resize and move |
| 🖐 Open hand, hold still | The dock with your apps appears. A fist closes it |
| ✌ Two fingers, hold still | Take a photo |

Your real hand is always drawn in front of the windows, cut out of the camera picture along its real edge. A window moves only while you hold it. Touching the glass with a finger works too.

## Updates

The app looks for a new version when it starts and downloads it by itself. A small bar at the top right shows the progress, and then an **Install** button. Android always asks you to confirm.

## What is inside

- **Dock and app library**: time, battery, your apps, open windows and one page with all settings. The minus on a window puts it away into the dock.
- **Browser** with tabs and an address field, **YouTube**, and other sites as floating windows, up to 5 pages.
- **Phone**: the apps on your own phone, opened inside a floating window. See below.
- **3D Studio**: pull a cube, ball, cylinder, cone or ring out of the air, or one of 15 ready-made models, such as a house, robot, car, auto rickshaw, house boat, coconut tree or nilavilakku; draw lines in the air, grab with one hand, turn and scale with two. Export to GLB with colours, or to STL in millimetres for 3D printing.
- **Balloons**: a one-minute game. Pop balloons with your finger tips, take the golden stars, leave the bombs.
- **Keyboard**: floats, moves and resizes like any window. Pinch on the keys, point and bend a finger, or slide over a word. The lit key is always the one that will be typed. English with suggestions, Malayalam (Inscript), numbers and voice.
- **Laptop**: see your computer screen in the room. Open `cast.html` on the computer and enter the code.
- **Rooms**: your real room, dimmed, or space. In space, the real room fades back in when you walk away from your starting point.
- **VR box** view for a headset, **Arrange**, **Recenter**, **Photo**, and an **Update** button.
- **Lite, Normal and Full mode.** The app picks one for the phone and changes it when the phone cannot keep up. Lite needs no ARCore and shows one page at a time.
- **Report**: phone, speed, camera and hand numbers as plain text that you can share. Tap the line beside ☰.

Windows and 3D shapes are saved and come back at the next start.

## Phone apps in VR (Shizuku)

Android does not let a normal app show other apps in its own window. The free, open-source app [Shizuku](https://shizuku.rikka.app/) makes it possible without root.

1. Install Shizuku from the Play Store.
2. In Shizuku, choose **Start via Wireless debugging** and follow its steps.
3. In Vision, open the dock, **Phone**, and press **Allow**.

Shizuku gives an app the same access as a computer connected with a USB cable. Vision uses it only to open a hidden display, start the app you pick on it, and send your touches and typing to it. Turn Wireless debugging off when you do not need it. Shizuku must be started again after a phone restart. Everything else in Vision works without it. Protected apps, such as banking and some video apps, can show a black picture.

## How it is built

- Kotlin and OpenGL ES 3. Every window is a GPU texture. Web pages draw straight into theirs, and our own windows redraw only when something changes.
- [ARCore](https://developers.google.com/ar) for position. Phones without it use our own camera tracker (`RoomTracker.kt`, `RoomMap.kt`) with the gyro.
- [MediaPipe Hand Landmarker](https://ai.google.dev/edge/mediapipe/solutions/vision/hand_landmarker) for hands. Pictures from the camera are processed on the phone and never sent anywhere.
- `Cutout.kt` finds the edge of your hand in the picture that the hand AI saw. `Hands.kt` decides what is a pinch; its limits were tuned on videos of real hands.
- [Shizuku API](https://github.com/RikkaApps/Shizuku-API) for the Phone window.
- `android/` holds the app. Pushing it to `main` builds the APK and publishes it to Releases. Pushing to `dev/**` runs the unit tests and an emulator test.

**Signing key:** the key is not in this repo. The workflow reads it from GitHub Secrets: `KEYSTORE_B64` (base64 of the .jks), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Without them, each build gets a temporary key, and you must uninstall before installing a newer build.

## Thanks

- Hand gesture ideas (point and hold, grab, two-hand resize, palm menu, hand drawing): [SK Vision](https://github.com/Sudhakaran7/SK-Vision) by Sudhakaran7, MIT License.
- The idea of using shell access for a hidden display: [scrcpy](https://github.com/Genymobile/scrcpy).
- Word list for suggestions: [wordfreq](https://github.com/rspeer/wordfreq), CC BY-SA 4.0. See `words_LICENSE.txt`.

## Web version

The first version runs in the browser, with no install. It has fewer features than the Android app.

### Try it

1. Enable GitHub Pages for this repo: **Settings → Pages → Deploy from a branch → `main` / root**.
2. Open `https://aflahafi.github.io/alvimio_vr/` in **Chrome on Android**.
3. Tap **Enter Vision**, then allow camera and motion access.
4. Turn the phone to landscape. Use it in your hand or in a VR box.

The page must load over HTTPS, or the camera stays blocked.

### Controls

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

### Apps

Home, YouTube, Wikipedia (English and Malayalam), Weather, Clock with world times, Timer, Notes with voice typing (English and Malayalam), Calculator, Air Draw, Photos, Ambient sounds, Maps, Pinch Pop game, Laptop Cast and Settings.

Window positions, sizes and settings are saved on the phone.

### Laptop Cast

1. Open **Laptop Cast** in Vision. A 6-digit code appears.
2. On a computer, open `cast.html` from the same site and enter the code.
3. Press **Start casting** and choose a screen or tab.

The stream goes directly between the devices over WebRTC. The free PeerJS server only helps them find each other.

### Tech

- Three.js `CSS3DRenderer` places real HTML windows in 3D space.
- Device orientation drives the camera, with adaptive smoothing.
- MediaPipe Hand Landmarker tracks the hand. Pinch detection uses hysteresis, and the cursor uses one-euro style smoothing.
- One static `index.html`. No build step and no server code.

### Files

- `index.html` - the app
- `cast.html` - laptop screen sender
- `manifest.webmanifest`, `icon.svg` - install as an app from Chrome

Inspired by the SK Vision idea by Sudhakaran7. All code here was written from scratch.
