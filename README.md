# AfroTap — Feel the Ripple 🎵

![AfroTap](docs/assets/banner.jpg)

**Native Android rhythm game** (Kotlin / Jetpack Compose). Tap, hold and swipe tiles to the beat of Afrobeats — and your own songs. Fill the fever bar and its shield absorbs one miss.

## ⬇️ Download

### [Download AfroTap 1.0.7 APK](https://github.com/aburosinzu/afrotap/releases/download/v1.0.7/AfroTap-v1.0.7.apk)

Android public beta · [Website](https://aburosinzu.github.io/afrotap/) · [All releases](https://github.com/aburosinzu/afrotap/releases)

1. Download `AfroTap-v1.0.7.apk` and install (allow installs from your browser/file app if asked). One universal APK: arm64, 32-bit ARM and x86_64 phones/emulators.
2. First open: calibrate your audio, then save your account with Google/email or skip as guest.
3. Pick a first song — the tutorial teaches you while it plays.

> Signed with a new key: it will not install over older private test builds. Uninstall the old build first; signing in restores account, scores, stars and coins.

## Features

- 🎵 **Your songs, your chart** — import from your phone or find songs in-app; charts are built from the music
- 🔥 **Fever & shield** — Perfect streaks fill the bar; a full bar absorbs one miss
- 🏅 **Stars & medals** — five stars, then Gold → Platinum → Diamond → Diamond Perfect
- ⚔️ **Online** — ranked matches, live room races, friend challenges (`TAP-XXXXXX` codes), leaderboards, tournaments
- 🎨 **Style** — avatars, banners, discs, cassettes, themed sets, combo effects on the letters themselves
- 🧬 **Music DNA & Wrapped** — rhythm personality, top artists, share cards
- 🗺️ **Tour** — Ile-Ife to The O2, 37 stops
- ♿ **One-hand mode** for accessibility

## Feedback

This beta exists for feedback: [open an issue](https://github.com/aburosinzu/afrotap/issues/new/choose) (phone model, Android version, song/screen, screenshot if you can; crashes: Settings → Last crash → Share) or join [Discussions](https://github.com/aburosinzu/afrotap/discussions).

## Build from source

```bash
./gradlew assembleDebug
```

Release signing is read from environment variables (`AFROTAP_KEYSTORE`, `AFROTAP_KEYSTORE_PASSWORD`, `AFROTAP_KEY_ALIAS`, `AFROTAP_KEY_PASSWORD`) — no keystore lives in this repo. GitHub Actions builds the APK on push and attaches it to tagged releases.

## Credits

Icons game-icons.net (CC BY 3.0, `ICON_CREDITS.md`) · Sounds/textures Kenney & ambientCG CC0 (`ELEMENT_CREDITS.md`) · Agu Display OFL · Spleeter by Deezer (MIT).
