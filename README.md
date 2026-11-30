# Ghosttunes 3.0.1 (phone) / 3.0.0 (PC)

Music player for Android, Windows and Mac, with **Air transfer**. Grab the song that's playing out of one device with your hand (open hand → fist), carry it to another device, and open your hand there. It plays from the same second.

## Downloads in this repo

| Device | Where | How to install |
|---|---|---|
| **Android** | `android/Ghosttunes-3.0.1.apk` | Copy to the phone, open it, allow "install unknown apps" if asked. |
| **Windows** | `windows/` (2 parts) | GitHub doesn't take files over 100 MB, so the installer is in two parts. Download both parts and `JOIN-ME.bat` into one folder, double-click `JOIN-ME.bat`, then run `Ghosttunes-Setup-3.0.0.exe`. If Windows says "protected your PC": More info → Run anyway. |
| **Mac** | **Releases** page (`.dmg` for Apple Silicon `arm64` & Intel `x64`) or **Actions** tab → **Build Mac app** → latest run → **Artifacts** → `Ghosttunes-Mac` | Open the `.dmg` (or unzip `Ghosttunes-Mac`), drag Ghosttunes to Applications. The first time, right-click the app → **Open** (it isn't signed with an Apple certificate). |

The Mac app can only be built on a Mac, so GitHub builds it on its own Macs after each push (`.github/workflows/build-mac.yml`). You can also start it by hand: Actions → Build Mac app → Run workflow.

## Air transfer

1. Install on every device you want to use, all on the **same Wi-Fi**.
2. Turn it on:
   - **Phone:** the sparkle button at the top right (allow the camera).
   - **PC / Mac:** Devices (bottom right) → Air transfer.
3. **Grab:** hold your open hand toward the device that's playing, then close it into a fist. The whole screen shrinks into your fist.
4. **Drop:** at the other device, open your fist. The song bursts onto the screen and plays there; the first device fades out. If two devices see your hand, the one you're closest to catches it.
5. **Dark room or poor camera:** sweep your hand quickly past the camera twice instead.

The camera only runs while the app is open on screen, and video never leaves the device.

## Update notices on the phone

The phone app reads `version.json` from this repo (papa24-afk/Ghostunes, branch `main` or `master`) once a day. When `versionCode` there is higher than its own, it shows "Ghosttunes X is out" with a **Download** button for the APK named in `apk`. You can also check from Settings → Updates → **Check**.

**To release a new phone version:**
1. Put the new APK in `android/`, for example `android/Ghosttunes-3.1.0.apk`.
2. In `version.json`, raise `versionCode` to the new APK's version code (3.0.1 is 45, so the next is 46 or higher), and set `versionName`, `apk` (the path from step 1) and `notes`.
3. Push. Phones see the notice within a day, or right away with Check.

## Screenshots

*(Screenshots of PC and phone apps to be added)*

## Source

The full source is in `source/`: the desktop app (Electron + React), its local server, and the Android app (`source/mobile-android`).
