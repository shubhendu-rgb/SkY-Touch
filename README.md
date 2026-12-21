<div align="center">

# SkY Touch 🎯✨

**Turn your phone's camera cutout and screen edge into a smart control hub.**

Notch gestures · Side Deck · OTP detector · Text Assistant & AI · Live wallpapers · Auto clicker

![Platform](https://img.shields.io/badge/Platform-Android-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)
![Min SDK](https://img.shields.io/badge/minSdk-24-blue)
![Target SDK](https://img.shields.io/badge/targetSdk-36-blue)
![Version](https://img.shields.io/badge/version-8.8-orange)
![License](https://img.shields.io/badge/License-MIT-green)

</div>

---

## 📸 Screenshots

| Dashboard | Side Deck | Media Viewer | Wallpapers |
| :---: | :---: | :---: | :---: |
| ![Dashboard](./screenshots/dashboard.png) | ![Side Deck](./screenshots/side_deck.png) | ![Media Viewer](./screenshots/media_viewer.png) | ![Wallpapers](./screenshots/wallpapers.png) |

---

## 🌟 Overview

SkY Touch is an Android utility built with **Kotlin and Jetpack Compose**. It uses Android's **Accessibility Service** to add gestures around the front camera, a floating edge panel (the **Side Deck**), automatic OTP detection, system-wide text expansion with AI, and a full live-wallpaper toolkit.

---

## 🚀 Features

### 📐 Notch Gestures
- Assign actions to **single tap, double tap, triple tap, long press, swipe left / right and swipe holds** around the camera cutout.
- Actions include flashlight, screenshot, volume, brightness, launching apps, wallpaper changes and silent camera recording.
- Live calibration: adjust width, height, X/Y offset, shape (circle, capsule, rectangle) and color with instant feedback.

### 📂 Side Deck
A slim panel that slides in from the edge of the screen.

- **Edge handle** on the left or right with adjustable size, color, roundness and position.
- **Fixed-size deck**: the deck always keeps the same size. System controls, apps and the **+** button live in one scrolling list, and apps that scroll out are cut by the deck's own rounded corners.
- **Deck layout options**: show apps in **1 or 2 columns**, and change the deck **width** (85–150%) and **length** (40–95% of the screen height). No screen dimming when the deck opens.
- **Pinned apps**
  - Tap an app to open it as a floating window.
  - **Hold, then drag** an app out of the deck to open it in **split screen**. A rounded rectangle in the icon's own dominant color appears behind the icon while you drag. A plain swipe does nothing, so scrolling is never confused with a drag.
  - Optional **app names** under the icons.
- **System controls** (each can be shown/hidden and re-arranged):
  - Screenshot, Quick Settings, Flashlight, Lock screen
  - **Screen Recording** (starts the phone's own screen recorder)
  - **Audio Recorder** (opens the phone's sound recorder)
  - **Recent Files**
- **Edit menu (+ button)**: add or remove apps, re-arrange apps and system controls by holding and moving them, and add file folders.
- **Easy Media Viewer**: turns the deck into a large photo, video and file viewer with sharp previews.
  - Icon-only tabs: **Recent**, **Images** (photos only), **Files**
  - **1 or 2 column** layout
  - Video duration badges
  - **Files** come from folders you choose (any number of custom folders, with per-folder filtering). Photos, videos and PDFs show a preview; other files show their type, size and date
  - Tap to open · hold to select · keep holding and **drag & drop** into another app
- Back-gesture protection around the handle so swiping the deck open never triggers "back".

### 🛡️ OTP & Verification Code Detector
- Scans notifications and SMS for one-time passwords and 2FA codes.
- Copies the code automatically and shows a heads-up notification with a **Copy** button.
- Built-in test sandbox for regex, digit range and keyword filters.

### 🤖 Text Assistant & AI Snippets
- Type short triggers (for example `?addr`) in any text field to expand them into full text.
- AI snippets (powered by Gemini) can fix grammar, rewrite formally, summarize, translate and more, directly inside any app.
- Needs an internet connection and your own API key for the AI snippets.

### 🖼️ Wallpapers
- **Wallpaper Changer** for static wallpapers with separate **home** and **lock** screen pools. A screen with no pictures selected is skipped. It never borrows the other screen's wallpapers.
- Rules and schedules for automatic changes, plus gesture and Quick Settings tile triggers.
- **Live / video wallpapers**
  - **Master volume** for all video wallpapers in one place
  - **Auto-mute** while another app is playing audio, restored when it stops
  - Pause rules to save battery

### 🌙 Battery & Game Tools
- **Night Battery Saver** (on by default from **11:00 PM to 6:00 AM**).
- **Game Mode** and **excluded apps** to hide overlays where you do not want them.
- **Disable in full screen** (on by default).

### 🧰 More
- **Auto Clicker** with custom intervals, multi-point sequences and a floating control panel.
- **Equalizer**, **Widget Studio** (including a To-Do widget), **Video Editor** tools and **Recordings** manager.
- **Quick Settings tiles** for the main features.
- **Backup & Restore** of settings to a portable file.

---

## ⚙️ Default Settings (fresh install)

| Setting | Default |
|---|---|
| Night Battery Saver | **On**, 11:00 PM – 6:00 AM |
| Disable in full screen | **On** |
| Side Deck | Off |
| OTP & Code Detector | Off |
| Text Assistant & AI snippets | Off |

---

## 🔐 Permissions

SkY Touch asks only for what each feature needs. The most important ones:

| Permission | Why |
|---|---|
| **Accessibility Service** | Gestures, the Side Deck overlay, text expansion, system actions. Tap the status badge on the dashboard to open the accessibility settings quickly. |
| **Notification access** | OTP detection and detecting other apps' media playback (auto-mute). |
| **Photos & videos** (`READ_MEDIA_*`) | Easy Media Viewer. |
| **Folder access (system picker)** | Only for the file folders you add. |
| **Camera / Storage / Notifications** | Silent recording, saving files, alerts. |
| **Internet** | AI snippets and online features. |

The app never reads anything you do not enable. Review the permissions in `AndroidManifest.xml`.

---

## 📲 Installation

1. Download the latest APK from the **Releases** page (or build it yourself, see below).
2. Allow installing from your browser/file manager when asked.
3. Open SkY Touch and follow the permission steps on the dashboard.
4. Enable **SkY Touch** in *Settings → Accessibility*.

### ⚠️ Google Play Protect warning

New or directly downloaded apps are sometimes flagged by Play Protect. If the installation is blocked:

1. Open the **Play Store** → tap your **profile icon** → **Play Protect** → ⚙️ **Settings**.
2. Turn off **Scan apps with Play Protect** and install SkY Touch.
3. Turn Play Protect back on afterwards.

### Allow Restricted Settings – Guide

If Android blocks SkY Touch from enabling Accessibility or other special permissions, follow these steps:

Step 1: Open your phone's Settings.

Step 2: Go to Apps → See all apps.

Step 3: Find and select SkY Touch.

Step 4: Tap the three-dot menu (⋮) in the top-right corner.

Step 5: Select Allow restricted settings.

Step 6: Confirm using your phone's PIN, password, or fingerprint if requested.

Step 7: Return to your app and enable the required permission.

Note: Menu names may vary depending on your Android version and phone manufacturer. Only allow restricted settings if you trust.

---

## 🛠️ Build from source

**Requirements:** Android Studio (latest stable), JDK 17+, Android SDK 36.

```bash
https://aistudio.google.com/u/2/apps/06b48d41-5d48-42f3-8d76-0b2960aa2e47?showAssistant=true&showCode=true
```

The APK is created in `app/build/outputs/apk/debug/`. You can also open the folder in Android Studio and press **Run**.

### 📦 Build the APK on GitHub

No Android Studio needed: GitHub builds the APK for you.

1. Put this project in a GitHub repository (branch `main`). The folder `.github/workflows` must be in it.
2. **Debug APK (quick test):** open the **Actions** tab > **Android CI** > the latest run > **Artifacts** > `Android-APK`.
3. **Release APK (signed):** add your signing key once as *secrets* (repository **Settings > Secrets and variables > Actions > New repository secret**):

   | Secret | What it is |
   |---|---|
   | `RELEASE_KEYSTORE_BASE64` | your `.jks` key file, as base64 text |
   | `RELEASE_STORE_PASSWORD` | the keystore password |
   | `RELEASE_KEY_ALIAS` | the key alias |
   | `RELEASE_KEY_PASSWORD` | the key password |

   Then open **Actions > Build Signed Release APK > Run workflow**. The APK is in the run's **Artifacts** (`release-apk`).
   To publish it, push a tag (for example `v8.8`): the APK is attached to a GitHub Release of that tag automatically.
4. Without the secrets the workflow still works, but the APK is signed with the standard debug key (installable, not your release signature).
   Updates only install over an older version when both were signed with the same key, so keep using the same key.

Make a key (once, on a computer): `keytool -genkeypair -v -keystore my-upload-key.jks -alias upload -keyalg RSA -keysize 2048 -validity 10000`,
then `base64 -w0 my-upload-key.jks` gives the text for `RELEASE_KEYSTORE_BASE64`. Never put the `.jks` file itself in the repository.

| | |
|---|---|
| Package | `com.skytouch.sk` |
| Min SDK | 24 (Android 7.0) |
| Target SDK | 36 |
| UI | Jetpack Compose + Material 3 |
| Storage | Room + SharedPreferences |

---

## 🗂️ Project structure

```
app/src/main/java/com/example/
├── MainActivity.kt          # Dashboard and navigation
├── service/                 # Accessibility service, Side Deck, wallpaper workers, tiles
│   ├── NotchAccessibilityService.kt
│   ├── SideDeckViewer.kt        # Media / file viewer
│   ├── SideDeckEditMenu.kt      # "+" edit menu
│   ├── SideDeckData.kt          # Side Deck settings, media and folder queries
│   ├── wallpaper/               # Live wallpaper engine and audio policy
│   └── tiles/                   # Quick Settings tiles
├── ui/                      # Compose screens (one file per tab)
├── data/                    # Room entities, DAOs, repository
├── util/                    # Helpers (night saver, quiet hours, ...)
└── widget/                  # Home screen widgets
```

---

## ❓ Good to know

- **Screen Recording** control: Android has no public API to start the system recorder, so SkY Touch opens Quick Settings and taps the *Screen record* tile for you. Keep that tile on the **first page** of Quick Settings. Wording differs between phone brands.
- **Drag & drop to other apps** works only in apps that accept dropped files (for example mail, messaging and file apps).
- Some phone brands limit background services. If gestures stop working, disable battery optimization for SkY Touch.

---

## 🤝 Contributing

Issues and pull requests are welcome. Please open an issue first for large changes, and keep new features behind clear settings so existing users are not surprised.

---

## 📄 License

This project is licensed under the **MIT License** — see the [LICENSE](./LICENSE) file for details.

---

<div align="center">

Made with ❤️ for people who love their phone's little extras.

</div>

Ai Text Assistant credit -@swiftslate

## Google Drive backup

Backup & Restore has a Google Drive switch that saves all settings to a hidden app folder in the user's own Drive and
re-saves them automatically after any change. It needs a one-time Google Cloud setup: see
[DRIVE_BACKUP_SETUP.md](DRIVE_BACKUP_SETUP.md).
