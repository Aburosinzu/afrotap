# AfroTap

Native Android rhythm game (Kotlin / Jetpack Compose). Tap, hold
and swipe tiles to the beat of songs from your phone, or find
songs in the app. One miss ends the song — fill the fever bar
and its shield absorbs one miss.

## Download the beta (Android)

1. Open **Releases** on this repository.
2. Download `AfroTap-v1.0.apk` from the latest release.
3. Install it (Android may ask you to allow installs from your
   browser/file app).
4. First open: save your account with Google/email or skip as
   guest, pick a first song, and the tutorial teaches you while
   it plays.

Note: this public beta is signed with a new key, so it will not
install over older private test builds. Uninstall the old build
first if Android refuses; signing in restores your account,
scores, stars and coins. Songs on the phone may need to be
re-added or re-downloaded.

## Feedback

This is a public beta — feedback is the point. Please open a
GitHub **Issue** with:

- your phone model and Android version,
- what you were doing (song, screen, online/race or solo),
- what happened vs what you expected,
- a screenshot or screen recording if you can,
- for crashes: Settings → Last crash → Share crash log, and
  paste/attach it.

Feature ideas are welcome as Issues too. Please search existing
Issues first so duplicates can join one thread.

## Build from source

Clone and open in Android Studio, or:

```bash
./gradlew assembleDebug
```

Release signing is read from environment variables
(`AFROTAP_KEYSTORE`, `AFROTAP_KEYSTORE_PASSWORD`,
`AFROTAP_KEY_ALIAS`, `AFROTAP_KEY_PASSWORD`) — no keystore or
password lives in this repository. GitHub Actions builds
`AfroTap-v1.0.apk` on every push and attaches it to tagged
releases. Until the release-signing secrets are configured in
the repository settings, Actions signs with an ephemeral runner
key: the APK installs, but a later properly signed build will
not install over it (uninstall first; sign-in restores progress).

## Credits

Icons from game-icons.net (CC BY 3.0) — see `ICON_CREDITS.md`.
Sounds/textures: Kenney and ambientCG (CC0) — see
`ELEMENT_CREDITS.md`. Agu Display font under OFL — see
`AGU_DISPLAY_OFL.txt`. Deep analysis: Spleeter by Deezer (MIT).
