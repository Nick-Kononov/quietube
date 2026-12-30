# Quietube

A private, ad-free Android YouTube client written in Kotlin and Jetpack Compose.
It plays videos without Google Play Services, sends no analytics, and keeps your
YouTube session encrypted on the device. On the home screen the app is named
**YouPoop**.

> Quietube is an unofficial personal project. It is not affiliated with or
> endorsed by YouTube or Google. It relies on undocumented YouTube interfaces
> (via [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) and
> InnerTube), which can change or break at any time.

## Features

- **Search and playback without an account**: search with suggestions,
  infinite paging and related videos. Playback uses Media3 with a background
  `MediaSessionService`, so notification, lock-screen and Bluetooth controls
  work. Quality is chosen by connection (1080p on Wi-Fi, 720p otherwise) and
  can be overridden. Live streams play over HLS.
- **Original video titles**: Quietube prefers the uploader’s title when
  YouTube offers a translation. If the original is unavailable, the title
  from the feed or player stays visible.
- **Picture-in-picture, mini player and fullscreen**, with local resume
  positions stored in Room. Drag the player down into the mini player (or use
  Back) and up again; a card's thumbnail flies into the player as it opens.
  Double-tap the sides to seek 10 s, hold for 2× speed, swipe up or down for
  fullscreen and pinch to fill the screen. Chapters and storyboard previews
  show on the seek bar. The player's accents take the thumbnail's colours, and
  in dark theme an ambient glow of the video sits behind it (both optional).
- **Optional YouTube account**: sign in through an isolated WebView or an
  experimental TV device-code flow. You then get Home, Subscriptions, History,
  Watch Later, Liked videos and Playlists, plus like, dislike and subscribe
  actions. Watch-history reporting is optional; successful history updates are
  silent.
- **Comments and descriptions**, with optional dislike estimates from
  [Return YouTube Dislike](https://returnyoutubedislike.com/) (off by default).
- **SponsorBlock and DeArrow** (both off by default): skip or mark sponsor
  segments and other categories from [SponsorBlock](https://sponsor.ajay.app/),
  with Undo, and replace clickbait titles with
  [DeArrow](https://dearrow.ajay.app/)'s crowd-sourced ones (titles only).
  Each request sends only a 4-character hash prefix of the video ID.
- **Calm options** (all off by default): hide view and like counts, grey
  thumbnails, a "You're all caught up" line in Subscriptions, and autoplay
  with a 5-second Cancel that follows playlists and stops at their end.
- **Channel pages** show the creator’s profile and uploads. Tap the channel
  icon beside a video title or long-press a video and choose **Open channel**.
  Channel browsing is anonymous.
- **Card menu and shortcuts**: long-press a video to open it, share it or copy
  a clean link; launcher shortcuts for Search and "Continue watching".
- **Play on TV**: launches the video in a TV's YouTube app through DIAL/Lounge,
  or, as an experimental option, streams directly from the phone to a DLNA
  renderer with no ads.
- **Opens YouTube links**: shared and opened links for youtube.com and youtu.be,
  including timestamps.
- **Update checks**: Settings can ask GitHub for the newest release and open its
  download page. An optional daily check when you open the app is off by default.
- **Material 3 Expressive interface**: System/Light/Dark themes, optional
  wallpaper colours, expressive controls and loading indicators, predictive
  back, a bottom bar on phones and a navigation rail on wider screens. Ratings
  and subscriptions update immediately, roll back on failure with Retry, and
  offer Undo after unsubscribe. Signed-out rating buttons explain sign-in only
  when tapped; the profile button opens Account directly.

## Privacy and security

- No Google Play Services, Firebase, analytics, crash reporting or HTTP logging.
- Session cookies are encrypted with an Android Keystore AES-256-GCM key and
  excluded from backups and device transfer. Cleartext traffic is disabled.
- The authenticated HTTP client sends credentials only to `www.youtube.com`
  and does not follow redirects. Cookies and authorization headers are never
  logged.
- To check original titles, Quietube sends clean watch links to YouTube’s
  public oEmbed endpoint without account credentials. The title lookup cache
  stays in memory and clears on sign-out.
- Update checks run when you tap Check for updates, or once a day if you turn
  that on. GitHub receives your IP address; no cookies, account data or
  installed version are sent. Nothing is downloaded or installed.
- Signed stream URLs stay in memory only.
- Signing out deletes the session, its key, caches, local resume data and
  search history.

The [development log](docs/development-log.md) has the full details.

## Building

Requirements: JDK 17, Android SDK Platform 37.2 and Build Tools 36. The Gradle
wrapper is included. Set `sdk.dir` in `local.properties`, or set
`ANDROID_HOME`.

```sh
./gradlew assembleDebug                      # debug APK
./gradlew testDebugUnitTest lintDebug        # unit tests and lint
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

For daily use, build the release variant. It is shrunk with R8 (about 4 MB) and
scrolls much more smoothly than the debug build:

```sh
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

The release build is signed with the local debug key, so it installs over a
debug build and keeps the signed-in session. Do not distribute it as is.

When a card has no channel image, Quietube asks YouTube for the uploader’s
image using the video ID without account credentials. It caches up to 400
image addresses under hashed video IDs for reuse within 24 hours. Signing
out clears this index and the images.

On unmetered Wi-Fi, Quietube looks up missing channel images up to five cards
ahead and preloads titles, thumbnails and icons two cards ahead and one behind.
It also looks up the streams of the first three videos a list settles on, up to
100 an hour, so they start faster when tapped.
Video buffering uses a white circular spinner. Other loading indicators
remain Expressive.

The foreground app requests 120 Hz on supported displays, using an available
fallback on other displays. To prevent low-brightness flicker when the panel
switches to its idle rate, the app keeps redrawing while in the foreground—even
on static pages. This uses more foreground idle GPU/battery power. Redraws and
the refresh request stop in PiP and when paused. Global adaptive-refresh settings
are unchanged; Android can still apply display, power-saving and thermal limits.

### UI samples

The isolated `samples` variant renders the production controls with synthetic
state, without reading an account or making requests from its sample screen:

```sh
./gradlew assembleSamples
adb install -r app/build/outputs/apk/samples/app-samples.apk
adb shell am force-stop dev.quietube.samples
adb shell am start -n dev.quietube.samples/dev.quietube.ui.ExpressiveSamplesActivity --ez dark true
```

It installs beside the normal app. Use `--ez dark false` for light samples.
This variant and its sample activity are excluded from debug/release builds.
For an offscreen image-cache check, add `--ez thumbnails true`; this mode requests
one public YouTube thumbnail and shows whether it was cached before display.

### Tests

- `app/src/test`: offline JVM tests using fakes, MockWebServer and sanitized or
  synthetic fixtures. No test contacts YouTube.
- `app/src/androidTest`: a few device tests for encrypted session storage and
  the chunked data source. Run them on a spare device, because the test runner
  may uninstall the app and its data.

### Dependency checks

Dependabot checks Gradle dependencies and GitHub Actions weekly and opens
update PRs. Related Kotlin compiler plugins, Hilt, Room, Coil, coroutines and
OkHttp artifacts update together. Each PR runs the debug build, offline JVM
tests and Android lint; updates still need review and are not auto-merged.

The Dependency graph workflow submits resolved dependencies, including
transitive libraries, to GitHub on pushes to `main` and daily. Keep **Dependabot
alerts** and **Dependabot security updates** enabled in the repository's
Settings → Advanced Security. Known vulnerabilities appear in Security →
Dependabot, with fix PRs where GitHub can produce one. Advisory coverage varies,
especially for JitPack artifacts; a clean report is not a security guarantee.
These are GitHub checks, separate from Android lint, and do not add code or
network traffic to the app. They become active when the configuration is on
`main`; either workflow can also be run manually in Actions.

## Project layout

```
app/src/main/java/dev/quietube/
  account/    sign-in, encrypted session, InnerTube client and feed parsers
    actions/  likes, subscriptions, history reporting, sync preferences
    oauth/    TV device-code flow (experimental)
  cast/       Play on TV: DIAL/Lounge and direct DLNA streaming
  data/       VideoRepository, NewPipeExtractor source, comments, lookahead
  di/         Hilt modules
  links/      YouTube link parsing
  playback/   Media3 service, player state, resume database
  ui/         Compose screens, theme, navigation
docs/
  development-log.md   phase-by-phase notes and verification records
  ui-refresh/          brief and phase reports for the Material 3 redesign
art/logo.svg           source artwork for the launcher icon
```

## Contributing

Coding agents and human contributors should read [AGENTS.md](AGENTS.md) first.
It covers the workflow, code style and the privacy rules every change must keep.

## License

GPL-3.0-or-later. See [LICENSE](LICENSE). NewPipeExtractor is also
GPL-3.0-or-later; keep upstream notices when redistributing.
