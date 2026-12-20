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
