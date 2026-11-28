# Gabrielepunk 77 ACP (Android Control Panel)

Android app for **Gabrielepunk 77 WCP**, the web control panel of the Gabrielepunk 77 Minecraft
server (repository `gabrielepunk_77_wcp`).

The app is a full-screen WebView of the WCP's public address. Nothing of the WCP is
bundled: every page, script and style is loaded from the server each time, so when the
site changes the app shows the new version without being updated.

Download the APK from the [Releases](../../releases) page.

## Features

- Supports Android 7.0 to Android 16 (minSdk 24, targetSdk 36).
- Package id `gabrielepunk_77.acp` since v1.4 (`it.gabrielepunk77.panel` before): v1.4 does not install
  over older versions, uninstall them first; later versions install over v1.4.
- Stays signed in (session cookie kept by the WebView).
- File uploads (profile picture, file manager, several files at once).
- Downloads (files, backups) saved in the phone's Downloads folder with the app's session.
- Links to other sites open in their own app (browser, mail...).
- Error screen, in English and Italian, when the WCP can't be reached.
- Edge to edge: the system bars take the colors of the page (light and dark theme)
  and the page shrinks above the keyboard.
- Back button: the page first (a cancelable `appback` event on `window`), then the page
  history, then the app goes to the background.

## Building

No Gradle: `build.sh` calls the Android build tools directly
(aapt2 → javac → d8 → zipalign → apksigner).

Requirements:
- Java 17 or newer with the `jdk.compiler` module.
- Android SDK pieces in `$ANDROID_HOME`, or in a `sdk` folder next to this one:
  `build-tools/36.1.0` and `platforms/android-36`.

```bash
./build.sh
```

The APK is written to `dist/gabrielepunk_77_acp_v<version>.apk` (up to v1.1 the name was
`gabrielepunk_77_v<version>.apk`). The first run creates a
signing key in `keystore/` (not in this repository): keep a backup of it, because an
installed app can only be updated by an APK signed with the same key.

## Versions and releases

Every APK has its own version (`VERSION_CODE` and `VERSION_NAME` in `build.sh`).
To publish a new one: raise both numbers, commit, then run

```bash
./release.sh "What changed in this version"
```

It builds the APK, pushes the code, tags the commit `v<version>` and creates a GitHub
release with the APK attached.

## Project layout

| Path | What it is |
| --- | --- |
| `src/gabrielepunk_77/acp/MainActivity.java` | The whole app |
| `AndroidManifest.xml` | App declaration and permissions |
| `res/` | Icon, colors, theme and texts (English and Italian) |
| `build.sh` | Builds and signs the APK |
| `release.sh` | Publishes a version on GitHub |

## License

The code is released under the [MIT License](LICENSE). The Gabrielepunk 77 logo
(`res/drawable-nodpi/server_icon.png`) is not covered by the license.
