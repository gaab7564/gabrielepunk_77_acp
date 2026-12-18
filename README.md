# Gabrielepunk 77 ACP (Android Control Panel)

Android app for **Gabrielepunk 77 WCP**, the web control panel of the Gabrielepunk 77 Minecraft
server (repository `gabrielepunk_77_wcp`).

The app is a full-screen WebView of the WCP's public address. Nothing of the WCP is
bundled: every page, script and style is loaded from the server each time, so when the
site changes the app shows the new version without being updated.

Download the APK from the [Releases](../../releases) page. Releases up to v1.8 are marked **Beta** (pre-releases);
v2.0 is the first stable version.

## Updates, reports and changelog

**The site and the app are updated when the owner asks for it**, also from what users report. In the site (and in
the app), the **Reports** page lets anyone report a **bug** or suggest an **improvement**, saying whether it is about
the **site** (WCP) or the **app** (ACP): that choice is the reporter's guess (this app shows the site, so many "app"
problems are in the site), so what really needs fixing is checked each time. Reports of users who cannot both approve
and delete reports wait until someone with `reports.review` approves (or rejects) them; who has `reports.review` and
`reports.delete` publishes at once, and `reports.delete` deletes any report it can see, also all of them at once.
Who has `reports.hidden` can send a **hidden** report: only its author and who has `reports.see_hidden` see it.
Open reports are handled in this order: **bugs first, then improvements**; each handled report is marked done with
the product (WCP or ACP) and version that fixed it. Every change of every version, of the site and of the app, is
listed in the **Changelog** page (with a link to the app's GitHub release).

The app tells when a newer version can be downloaded (with a button that opens its release page in the phone's
browser), and an app **more than 3 versions behind** can no longer be used until it is updated: it sends its version
in its User-Agent (`Gabrielepunk77ACP/<version>`) and the site compares it with the versions in its changelog.

## Features

- Supports Android 7.0 to Android 16 (minSdk 24, targetSdk 36).
- Package id `gabrielepunk_77.acp` since v1.4 (`it.gabrielepunk77.panel` before): v1.4 does not install
  over older versions, uninstall them first; later versions install over v1.4.
- Stays signed in (session cookie kept by the WebView).
- Uploads (profile picture, file manager, plugins, chat attachments, several at once): the app first asks
  **Photo or File** — Photo opens the default gallery app, File the system file manager (pages that only take
  files that cannot be photos, like plugins, go straight to the file manager).
- Downloads (files, backups, chat attachments): the system file manager asks **where to save and with which name**,
  then the file is downloaded in the background with the app's session, with a progress notification (Cancel)
  and "saved — tap to open it" at the end (since v1.6; before it went to Downloads directly).
- Home screen widgets (since v1.6, see below).
- Links to other sites open in their own app (browser, mail...).
- A "site is off" screen when the WCP can't be reached (for example the PC is off after a power cut, or the page
  has not loaded after 20 seconds), or "no internet" when the phone is offline: the app tries again every few
  seconds and reopens the site by itself (since v2.0; before, a stopped PC could leave the app hanging).
- The app's own texts (notifications, widgets, dialogs) follow the language chosen in the site, English or Italian
  (since v2.0; before, they followed the phone's language).
- The site calls itself **Gabrielepunk 77 ACP** inside the app, and the profile's device list marks the app's session.
- Edge to edge: the system bars take the colors of the page (light and dark theme)
  and the page shrinks above the keyboard.
- Back button: the page first (a cancelable `appback` event on `window`), then the page
  history, then the app goes to the background.
- Phone notifications, also while the app is closed (since v1.5): new messages and announcements, requests to
  decide (since v2.1 also requests to send a command, with the command), decisions on your requests, and
  Gabrielepunk 77 coming online after a manual start or restart (not after the automatic ones, like the daily
  restarts). Tapping one opens that chat or page. Their status bar icon is the app's logo (since v2.0).

## Home screen widgets

Three widgets (long-press the home screen → Widgets → Gabrielepunk 77 ACP), drawn like the WCP (its colors, cards,
state pills and buttons; light or dark with the phone; since v1.7). Each can be resized from 1×1 up and changes its
layout with its size (since v1.8; Android 12+ switches by itself while resizing, older versions use the size the
launcher reports):

- **Server** (4×2): state pill, players online, and only the actions that apply: Start when it is off, Restart and
  Stop when it is on (they ask first, saying how many players would be disconnected). 2×2: the buttons show only their
  icons; one row high (2×1 to 4×1): name, state with the players and the main action (Start or Stop); about 1×1: the
  logo and the state pill (this replaces the former Server status widget, removed in v1.8).
- **Messages** (3×1): sender (their profile picture, or their initial), unread count and the newest unread message;
  tapping it opens that chat. Two rows or more: a longer part of the message; about 1×1: the picture with the count.
- **Quick actions** (4×1): save the world, make it day, clear the weather. Narrow: icons only; two rows or more: one
  under the other.

Only the buttons the account may use are shown (the WCP says which). They follow the server live while
notifications are on (every answer of the notifications connection updates them), and otherwise refresh when
added, every 30 minutes, with their refresh button and a few times after one of their actions. Signed out, they
say so and open the app. Needs Gabrielepunk 77 WCP v1.5 or newer.

## Notifications

They need Gabrielepunk 77 WCP v1.4 or newer (v1.5 for "Photo"/"file" in message notifications, v2.5 for requests
of commands: the WCP does not send those to older versions of the app, which would show them as requests of
permissions). No Google services: `NotifyService` keeps one request to the WCP
open at a time (`Feed`, `GET /api/notifications`, which the WCP holds until there is something new), signed in with
the app's session. Android requires a small permanent notification while it runs ("Background connection", silent,
it can be hidden in the system settings): it shows only the app's name, and expanded what it is doing. Each kind has its own channel (Messages, Requests, Server, Account), so
each can be turned off or made silent in Android's settings.

- After signing in the app asks, once, for the notification permission (Android 13+) and to be left out of battery
  optimization (so notifications keep coming while the phone sleeps).
- It starts again by itself after a reboot or an update (`StartReceiver`) and is checked every 15 minutes
  (`WatchdogJob`). Nothing is posted while the app is on screen (the page shows it).
- Signing out stops it and removes its notifications; when the session ends elsewhere it shows "Notifications
  paused" until you sign in again. Turning off the app's notifications in Android also stops it.
- Messages and requests that arrive while the app is on screen are posted when you leave it, if they are still
  unread / waiting (since v1.6).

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
| `src/gabrielepunk_77/acp/MainActivity.java` | The WebView of the WCP |
| `src/gabrielepunk_77/acp/NotifyService.java` | Notifications while the app is closed (foreground service) |
| `src/gabrielepunk_77/acp/Feed.java` | The request to the WCP that waits for news (plain Java) |
| `src/gabrielepunk_77/acp/StartReceiver.java` | Starts the notifications after a reboot or an update |
| `src/gabrielepunk_77/acp/WatchdogJob.java` | Starts them again if Android ended them |
| `src/gabrielepunk_77/acp/DownloadService.java` | Saves downloads where the user chose (foreground service) |
| `src/gabrielepunk_77/acp/Widgets.java` | The home screen widgets: data, drawing, buttons |
| `src/gabrielepunk_77/acp/WidgetProvider.java` and `*Widget.java` | The three widget kinds |
| `src/gabrielepunk_77/acp/PanelApi.java` | The widgets' actions on the WCP (plain Java) |
| `src/gabrielepunk_77/acp/ConfirmActivity.java` | Asks before the widget stops or restarts the server |
| `src/gabrielepunk_77/acp/WidgetRefreshJob.java` | Refreshes the widgets after one of their actions |
| `src/gabrielepunk_77/acp/Lang.java` | The app's texts in the language chosen in the site |
| `src/gabrielepunk_77/acp/Ui.java` | The app's dialogs (Photo or File, stop/restart confirmation) |
| `tools/notify_icon.py` | Makes the notification icon (`res/drawable-*dpi/ic_notify.png`) from the logo |
| `AndroidManifest.xml` | App declaration and permissions |
| `res/` | Icon, colors, theme and texts (English and Italian) |
| `build.sh` | Builds and signs the APK |
| `release.sh` | Publishes a version on GitHub |

## License

The code is released under the [MIT License](LICENSE). The Gabrielepunk 77 logo
(`res/drawable-nodpi/server_icon.png`) is not covered by the license.
