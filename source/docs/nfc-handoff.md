# Tap / flick to transfer (phone ⇄ PC handoff)

Move what's playing on your Android phone to Ghosttunes on your PC — same song, same second, same queue — and back again. Ways to trigger it:

| Trigger | Works when | How |
| --- | --- | --- |
| **NFC sticker** | App open *or in the background* | Tap the phone on a sticker near your PC |
| **Flick** | App open on screen | Flick the phone toward your PC |
| **Button** | App open | Full-screen Now Playing → **Send to PC** / **Get from PC** |
| **Air transfer** | App on screen, switch on (PC: Devices; phone: Settings) | Close your open palm in front of the screen (grab), carry it to another PC or phone, open it there (drop) |
| **Wave over phone** | App on screen (works in the dark) | Wave twice over the top of the phone: playing = send it off, not playing = catch it |

What happens depends on the phone:

- **Phone is playing → push.** The PC starts the same song at the same position. The phone keeps playing until the PC reports it is actually playing, then fades out (~0.9 s). No silent gap.
- **Phone is not playing, PC is → pull.** The phone picks up the PC's song, queue and position. Once the phone is actually playing, the PC fades out.
- **Neither is playing →** "Nothing is playing on your PC."

## Setup

1. **Same network.** Phone and PC on the same Wi-Fi (or the PC on Ethernet in the same LAN).
2. **Open Ghosttunes on the PC.** The desktop app runs the music server on port `3001` and keeps a connection open for handoffs.
3. **Server address on the phone.** The APK is built with `VITE_API_BASE_URL=http://<PC-IP>:3001`. To change it later: About → **Music server** → enter `http://<PC-IP>:3001` → *Save and reconnect*. Find the PC's IP with `ipconfig` (the IPv4 address of your Wi-Fi or Ethernet adapter, not WSL/Hyper-V/VPN).
4. **Firewall.** Windows must allow inbound TCP 3001 on *Private* networks. Windows usually asks the first time Ghosttunes starts; choose *Private networks*. To add the rule manually (admin PowerShell):

   ```powershell
   New-NetFirewallRule -DisplayName "Ghosttunes (TCP 3001)" -Direction Inbound -Protocol TCP -LocalPort 3001 -Action Allow -Profile Private
   ```

   Also make sure your Wi-Fi network is set to *Private* in Windows settings.

## Writing the NFC sticker

Any NTAG213/215/216 sticker works.

1. Install **NFC Tools** (wakdev) from the Play Store.
2. **Write** → **Add a record** → **Custom URL / URI**.
3. Enter `ghosttunes://handoff` and confirm.
4. Tap **Write** and hold the sticker to the back of the phone.
5. Stick it somewhere near your PC (desk, monitor stand, speaker).

Tapping the sticker opens Ghosttunes (or brings it to the front) and triggers the handoff. NFC must be turned on in Android settings. A double read within 4 s is ignored.

## The flick gesture

With Ghosttunes open on screen, hold the phone and give it a short, sharp flick toward the PC — a quick push that stops abruptly, like flicking water off your hand. The phone vibrates briefly when it registers.

- It needs a strong push (≥ 19 m/s²) mostly along one axis, then braking in the opposite direction within 380 ms.
- The phone has to be fairly steady just before the flick, so walking, running and picking the phone up don't trigger it (`tests/flick-gesture.cjs` simulates these).
- After a flick there is a 5 s cooldown. It only listens while the app is visible.
- Turn it off in About → **Flick to PC**.

## Air transfer (grab on one device, drop on another)

Like Huawei's air gestures: **grab** what's playing out of one screen and **drop** it on another. It works in every direction: PC → PC, PC → phone, phone → PC, phone → phone.

- **Grab:** in front of a device that's playing, hold your hand open toward the screen, then close it into a fist.
  - **PC:** the whole screen lifts off into a 3D card that follows your fist as you move. When your hand leaves the camera, it flies off in that direction.
  - **Phone:** the cover art lifts up into your hand and flies off.
  - The music keeps playing there until it lands somewhere else.
- **Drop:** in front of another device, open your fist.
  - **PC:** the song you're carrying rides in your fist as a card. Opening your hand drops it with a ripple, and it fills the screen.
  - **Phone:** the art drops in and lands with a pulse.
  - The song plays from the same second, and the device you grabbed from stops.
- **Put it back:** open your hand at the device you grabbed from, or wait 10 s. It drops back into place and keeps playing.
- **Nothing playing anywhere:** a grab then drop at a PC that isn't playing brings over whatever plays on a phone or another PC.

No labels appear on screen; the motion is the feedback. A small light on the PC's **Devices** button shows the camera is on (green; violet with night vision). Its tooltip says what it's doing.

**Rules (both apps, `handGesture.ts` / `AirGesture.kt`):**
- Grab = an open hand (held ≥ 200 ms) closing into a fist (held ≥ 150 ms) within 1 s.
- Drop = a fist opening within 1.5 s.
- A hand that just stays open or stays closed never does anything; neither do flickers.
- 0.9 s quiet after each.
- Fist or open is decided from the 21 MediaPipe hand points by distances only, so it doesn't matter how the hand is turned.
- Tests: `tests/hand-catch.cjs` (19 checks) and `AirGestureTest.kt`.

**Protocol (`serverAir.js`, tested in `tests/air-transfer.mjs` with two real servers):**

| Endpoint | Purpose |
| --- | --- |
| `POST /api/air/grab` | `{deviceId, name, type, snapshot}`. Puts the song "in the air" for 10 s and passes it on to the other PCs (`/api/air/held`). |
| `GET /api/air` | What's in the air now. |
| `GET /api/air/:id` | `held` → `landing` → `taken`, or `cancelled` / `expired`. The grabbing device polls this. |
| `POST /api/air/drop` | `{deviceId}`. Takes it (position moved on by the time in the air). Dropping on the device it came from puts it back. |
| `POST /api/air/:id/landed` | The dropping device is playing. The source is told to stop: the PC fades out, a phone pauses. If it was grabbed on another PC, that PC is told (`/api/air/:id/taken`). |
| `POST /api/air/:id/cancel` | The source let go (put back). |

### Night vision (dark rooms)

- **PC:**
  - In a dark room the webcam's own controls are set for night: auto exposure, exposure compensation at the top, brightness up, contrast down. High contrast crushes a dark picture to black.
  - Measured on the HP TrueVision HD in a dark room, the average brightness went from 1.4 to 134 of 255, with real detail.
  - Then frames are stacked to cancel the noise, and the contrast is stretched so a faint hand stands out.
  - The screen edges glow white to light your hand, brighter the darker it is.
  - The camera's settings are put back when the light returns or the camera stops.
  - Only if even that shows no detail does the tooltip suggest waving over the phone.
- **Phone:** the front camera's exposure compensation goes to the top, dim frames are brightened before the hand model sees them, and the screen edges glow white.
- **Total darkness, phone:** **Wave over phone** uses the proximity sensor's own infrared light.

## Wave over phone (works in a dark room)

Pass your hand over the top of the phone (where the earpiece is) twice, quickly. The phone vibrates.

- **Phone playing:** if another phone is around, the song goes into the air, so wave over that phone (or open your hand at a PC) to drop it there. If nobody catches it within 8 s, or no other phone is around, it goes to the PC as before.
- **Phone not playing:** it catches what's in the air, else it brings the PC's music here (as before).
- A wave is "near" for 30–600 ms, then "far". Two within 1.2 s fire. Staying near never counts: a pocket, a bag, or the phone at your face on a call. After a long near, 0.4 s of "far" is needed first. One or two slow waves do nothing, and there's a 5 s cooldown.
- Ignored during calls. Only while the app is on screen. Settings → Send to PC → **Wave over phone** (on by default).
- `WaveDetector.kt` (pure, `WaveDetectorTest.kt`) and `WaveSensor.kt`.

### Privacy

- **Video never leaves the device.** Frames are read into memory, looked at by the hand model on that device, and discarded: nothing is recorded, saved or uploaded.
- **The models ship with the apps:**
  - PC: `public/models/hand_landmarker.task`, plus the MediaPipe runtime copied by `scripts/copy-mediapipe.cjs` and served by the app's own local server.
  - Phone: `app/src/main/assets/hand_landmarker.task`.
- **Cameras run only while needed:** while the switch is on and the app is on screen.
  - PC: 320×240 at about 12 fps. It stops when the window is minimised or hidden (`ghosttunes:window-shown`, because the page stays "visible" in Electron while music plays).
  - Phone: it's bound to the screen's lifecycle.
- **Air transfer is off by default on both:**
  - PC: Devices → **Air transfer**.
  - Phone: Settings → **Air transfer**, which asks for the camera.
- **macOS:** `NSCameraUsageDescription` in `package.json` → `build.mac.extendInfo`.

## PCs on the same Wi-Fi

Every Ghosttunes PC also answers the "GHOSTTUNES?" discovery broadcast (UDP 3002), so PCs find each other too (`serverPeers.js`). Other PCs appear in **Devices** as `pc-<address>-<port>`, and phones connected to a PC see them as well. Commands and "Play on …" for them are passed on to that PC's own server (`/api/devices/pc/command`, `/api/handoff/push`). Only PCs actually found on the network are passed commands.

## How it works

The PC's server (`serverHandoff.js`) relays between the two apps:

| Endpoint | Who | Purpose |
| --- | --- | --- |
| `GET /api/handoff/events` | Desktop | SSE stream: `handoff` `{id, snapshot, stampedAt}` and `release` events, 15 s heartbeat |
| `POST /api/handoff/presence` | Desktop | Every 2 s: what the PC is playing (stamped with server time, expires after 8 s) |
| `GET /api/handoff/desktop` | Phone | `{online, nowPlaying}`, with the position brought up to date |
| `POST /api/handoff/push` | Phone | Sends `{track, queue, queueIndex, position, isPlaying, deviceName}`; `409 desktop_offline` if the PC app isn't connected |
| `POST /api/handoff/:id/status` | Desktop | `playing` or `failed` |
| `GET /api/handoff/:id` | Phone | Polled every 300 ms after a push |
| `POST /api/handoff/release` | Phone | Tells the PC to fade out (after a pull, or a timed-out push) |

**Landing on the exact second.** The server runs on the PC, so a push is stamped with server time, which is PC time. When the PC loads the song it seeks to `position + (now − stampedAt)/1000 + 0.35 s`. On a pull, the server brings the PC's position up to date and the phone uses the moment the reply arrived.

**Privacy and local files.** Before anything leaves a device, offline file paths and `file://` / custom-protocol artwork are stripped. Artwork falls back to `https://i.ytimg.com/vi/<id>/hqdefault.jpg`. The PC still checks its own offline copies. The queue is capped at 300 tracks around the current song.

**Failures.** If the PC fails to play, or doesn't confirm within ~15 s, the phone keeps playing. On a timeout the phone also sends a release, so you never end up with both playing.

**Android.** `MainActivity` handles `ghosttunes://handoff` from `NDEF_DISCOVERED` and `VIEW` intents (in `onCreate` and `onNewIntent`), and dispatches a `ghosttunes:handoff` window event. On a cold start it retries every 500 ms until the web app sets `window.__ghosttunesHandoffReady`.
