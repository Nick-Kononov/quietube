# Development log

Phase-by-phase notes, verification records and design decisions, moved here from
the original README. Newest entries are at the bottom.


A private, GPL-3.0-or-later Android YouTube client, built in Kotlin and Compose.

## Implemented phases

Phase 1: single activity, Navigation Compose, Material 3 dark UI, Hilt DI,
source-neutral `VideoRepository`, anonymous search, thumbnails, metadata,
continuation paging, suggestions, retry/empty states and query restoration.
Search was verified by the owner on a Pixel 8.

Phase 2: tap search or related results to play. Media3 1.11.1 playback lives
inside `MediaSessionService`, with notification, lock-screen and Bluetooth
controls, audio focus, headphone-disconnection handling and a playback wake
lock. Split video/audio tracks are merged with `MergingMediaSource`; muxed
streams and HLS/DASH manifests are fallbacks. Live streams prefer HLS.
Quality defaults to 1080p on unmetered Wi-Fi and 720p on other connections (a phone hotspot counts as metered) when selecting
a video; the quality dialog permits an override and switching preserves the
position. Available resolution depends on the video. Auto is a network-based
resolution cap; split direct streams are fixed selections, not an adaptive
bitrate ladder. Choose Auto again after changing networks to reapply its cap.

PiP auto-enters from the player on the Home gesture on Android 12+, with a
fallback on older devices and an explicit PiP button. Returning to search
keeps playback running and shows a shortcut back to the player. Room saves
local progress every five seconds, on pause, seek and track changes, and on
service shutdown. Completed videos restart. A new selection resolves fresh
anonymous stream URLs; a rejected URL is re-extracted once before showing an
error. Signed stream URLs remain in memory, never in the database or logs.

Phase 3 includes an experimental phone-only device-code OAuth path (see the
0.3.2 prototype below), Google sign-in in an isolated login WebView with a desktop
Chrome user agent, and Netscape cookies.txt import through Android's file picker. A candidate cookie
session must produce a signed-in YouTube homepage before it is stored. Cookies
are encrypted with an Android Keystore AES-256-GCM key in `noBackupFilesDir` (keys created
before 0.5.3 are 128-bit until the next sign-out).
WebView cookies/storage/cache are cleared after capture or cancellation; the
login activity is not exported, disables debugging/file access and prevents
screenshots. The app never logs session cookies or authorization headers.

Home, subscriptions, history, Watch Later, liked videos and playlist tabs use a
custom InnerTube `AccountSource`. Library playlists open through the same
repository. Parsers support legacy renderers and lockup view models, skip
malformed entries and support infinite continuation paging plus a Load more
button. Home and History hide Shorts. Signed-out home uses a local feed built
from anonymous search results, also without Shorts.
Read-only progress overlays from account pages can seed local playback resume.

The authenticated OkHttp client is separate from extractor/playback networking;
it disables redirects and can send credentials only to the exact HTTPS
`www.youtube.com` homepage or `/youtubei/v1/` paths. WEB version/context and
visitor data are scraped from ytcfg and refreshed every six hours. API auth uses
current yt-dlp SAPISIDHASH/1PHASH/3PHASH logic, including optional user-session
suffixes. Account requests are serialized at least one second apart; initial
feed pages are cached for 30 seconds to limit repeated refreshes. Expired
sessions produce a recovery message; import fresh cookies or sign in again.

Sign out removes the encrypted session and key, account feed/progress caches,
local feed and Room resume rows, image caches and WebView session data. Active
playback is cleared on account sign-out. DataStore contains sync preferences,
selected feed/playlist UI state and up to 20 recent search queries. Feed UI
preferences and recent searches are cleared on sign-out. The separate
`appearance_preferences` store (System/Light/Dark and opt-in wallpaper colours)
survives sign-out.
No account secrets are stored in DataStore.

Phase 4 reporting, ratings and subscriptions are implemented in 0.4.0; see the
acceptance checklist below. Watch Later mutations remain deferred.
No Google Play Services, Firebase, analytics or HTTP logging dependencies.
Application backup, device transfer and cleartext traffic are disabled.

## Build

Use JDK 17, Android SDK Platform 37.0 and Build Tools 36.0.0. The Gradle 9.4.1
wrapper is included and its download is checksum pinned. AGP 9.2.1 uses built-in
Kotlin 2.2.10 with the matching Compose compiler. minSdk 26, targetSdk 37.
Core library desugaring includes NIO as used by current NewPipe.

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

For daily use, install the optimised release build instead. It is shrunk with R8
(about 4 MB instead of 27 MB) and runs Compose without debug instrumentation, so
lists scroll noticeably smoother. It is signed with the local debug key, so it
installs over a debug build in place and keeps the signed-in session. Debug-only
tools (the `video_url` launch extra, `QuietubePerf` logging, `run-as`) are
unavailable in it. NewPipe and Rhino keep-rules live in `app/proguard-rules.pro`.

```sh
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

This workspace also has ignored local tools under `.tools/`. To use them:

```sh
export JAVA_HOME="$(find "$PWD/.tools" -type d -path '*/Contents/Home' | head -1)"
export ANDROID_HOME="$PWD/.tools/android-sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
./gradlew assembleDebug
```

`local.properties` points at that SDK and is intentionally ignored. On another
machine use Android Studio or set `sdk.dir` to your own SDK path.

## Device acceptance check

1. Install the APK and open **YouPoop**. Search for a normal 1080p video.
2. Tap a result. Check video and audio, and that Auto reports 1080p on Wi-Fi.
3. Select 720p, then 1080p. Confirm the current position is preserved.
4. Press Home from the player. Check PiP, its pause control and return-to-app.
5. Lock the phone while playing. Check continued audio and lock-screen controls.
6. Return to search. Confirm the player shortcut opens the same video.
7. Select a related video. Reopen the previous video and confirm local resume.
8. Test a live stream if available. It should use HLS.
9. Disable connectivity and select a video. Confirm the useful error and retry.

YouTube may change stream access independently of build success. If the server
rejects streams with 403 after one URL refresh, the app reports that proof-of-
origin verification may be needed. The NewPipe WebView PoToken provider is
intentionally deferred until a real playback failure demonstrates it is needed.

## Tests

Offline tests use fake repositories, virtual coroutine time and a local
MockWebServer. They check HTTP body/header handling, absence of session headers,
rate-limit/error mapping, stale search cancellation, pagination retry and
query restoration, distinguishing empty searches from parse failures, stream
selection (split vs muxed, missing audio, quality caps, manifests) and local
resume behavior. No automated test contacts live YouTube.

Account tests cover current auth hashes against independent SHA-1 fixtures,
Netscape import (expiry, domain/path isolation, HttpOnly, injection rejection),
legacy/modern renderers, malformed items, continuations, history progress, ytcfg
and credential destination restrictions. Captured public fixtures have tracking
fields removed; synthetic account fixtures are explicitly identified.

Six Android device tests use an isolated directory and Keystore alias with fake
credentials to verify encryption, restoration, sign-out deletion and corrupted
ciphertext handling. They make no YouTube requests. Run connected tests on a
separate test device: the Gradle runner may uninstall its target APK afterward.
Do not run them against an installation whose user data you want to preserve.

## Source and version verification

NewPipeExtractor **v0.27.0** (released 2026-11-07) was verified with the GitHub
releases API; it adds the comment-avatar fallback (#1525). Dependencies are
pinned. The links below still point at v0.26.5 sources; those APIs are unchanged
except that `Description` is now a record with a nested `Type`.
Checked sources (2026-11-07):

- [NewPipeExtractor latest release](https://github.com/TeamNewPipe/NewPipeExtractor/releases/latest)
- [Extractor v0.26.5 search API](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.26.5/extractor/src/main/java/org/schabi/newpipe/extractor/search/SearchInfo.java)
- [Extractor downloader contract](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.26.5/extractor/src/main/java/org/schabi/newpipe/extractor/downloader/Downloader.java)
- [Extractor artifact POM](https://jitpack.io/com/github/TeamNewPipe/NewPipeExtractor/v0.26.5/NewPipeExtractor-v0.26.5.pom)
- [Android SDK repository v3](https://dl.google.com/android/repository/repository2-3.xml)
- [AGP 9.2 compatibility](https://developer.android.com/build/releases/agp-9-2-0-release-notes)
- [Google Maven index](https://maven.google.com/web/index.html)

The older SDK repository v1 omits API 37; the current v3 repository contains
stable `platforms;android-37.0` as well as minor platform releases.

## Next phases (require go-ahead)

5. Watch Later add/remove, comment posting, SponsorBlock, downloads and settings.

NewPipeExtractor is GPL-3.0-or-later. This project is licensed compatibly; see
[LICENSE](LICENSE). Retain upstream notices when redistributing source/binaries.

## Build verification

`./gradlew assembleDebug testDebugUnitTest lintDebug --max-workers=4` passed.
All 77 offline unit tests passed on the current build. The 6 isolated Android storage tests passed before the Phase 4 changes. Lint has no errors; warnings include
newer-dependency notices and conservative checks for PiP and the exported
MediaSessionService. Custom service commands are restricted to this app. PiP
parameters are set dynamically, including auto-entry and the player bounds.
APK signature verification and 16 KB ZIP alignment checks passed.
Search acceptance passed on the owner’s Pixel 8. Phase 2 device checks are
recorded below as they are completed.

### Phase 2 references

- [Media3 1.11.1 release notes](https://developer.android.com/jetpack/androidx/releases/media3)
- [Service playback lifecycle](https://developer.android.com/media/media3/session/background-playback)
- [MediaSession 1.11.1 source](https://github.com/androidx/media/blob/1.11.1/libraries/session/src/main/java/androidx/media3/session/MediaSession.java)
- [PiP lifecycle](https://developer.android.com/develop/ui/views/picture-in-picture)
- [Extractor stream API](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.26.5/extractor/src/main/java/org/schabi/newpipe/extractor/stream/StreamInfo.java)

### Phase 2 device verification (Pixel 8, Android API 37)

- Debug APK 0.2.0 installed successfully over ADB.
- Big Buck Bunny (`aqz-KE-bpKQ`) played with rendered video at the default
  1080p selection; Android reported the session as PLAYING.
- Manual 720p and 1080p selections worked without restarting from zero.
- Local progress survived an APK replacement and fresh stream extraction.
- Home entered PiP (Android task mode `pinned`, PiP flag true) while playing.
- With the display dozing, the media session continued advancing and the
  service remained foreground with a media notification.
- The test video was paused afterward. Live HLS, Bluetooth hardware and
  cellular-network playback still need owner testing.
- No 403 or throttling failure occurred in this test; no PoToken provider was
  needed or added.

### Original audio fix (0.2.1)

Audio selection preserves NewPipe's track type and language metadata. An explicit
original track wins before codec/bitrate preferences, regardless of its language.
Unknown legacy tracks remain playable; known dubs and descriptive tracks are
fallbacks. Split original audio also takes precedence over potentially localized
muxed audio. Manifest playback prefers the detected original language and main
role instead of a hardcoded English preference. Regression tests cover Russian
and English originals, higher-bitrate dubs, legacy metadata and quality fallback.

## Phase 3 account acceptance

1. Open **Sign in / Account** and choose **Sign in with Google**. Complete the
   Google flow yourself. The app returns after verifying the YouTube session.
2. If Google blocks the embedded browser, close it and use **Import cookies.txt**.
   Export a Netscape file from a desktop browser signed in to youtube.com and
   transfer it to the phone. The file itself stays in your chosen storage;
   remove that export yourself when no longer needed. Never paste it into chat.
3. Return Home and compare recommendations with your youtube.com homepage.
   Try subscriptions, history, Watch Later, liked videos and playlists.
4. Scroll to trigger continuation loading. Select a playlist and play a video;
   stream URLs should still be resolved anonymously.
5. Close/reopen the app and verify the session restores.
6. Use **Sign out and clear session**. Confirm tabs return to signed-out home
   and account pages require sign-in. This removes the encrypted file and its key.
7. Sign in again if desired. Watching does not report progress back to YouTube
   until Phase 4, and like/subscribe/playlist mutations are not implemented yet.

Google may reject embedded WebViews regardless of user agent; the cookies.txt
path is always available. This is a full browser session, not an OAuth token.

Phase 3 sources checked on 2026-11-07:

- [yt-dlp current YouTube auth and WEB context](https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/extractor/youtube/_base.py)
- [yt-dlp current lockup and continuation parsing](https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/extractor/youtube/_tab.py)
- [ytmusicapi browser authentication](https://github.com/sigma67/ytmusicapi/blob/main/ytmusicapi/auth/browser.py)

Build 0.3.0 includes the implementation and automated checks. Owner-driven real
account sign-in/feed acceptance is recorded when completed; no private session
or authenticated response has been copied into this repository.

Phase 3 owner test: Google rejected the embedded WebView as an insecure browser
on this Pixel. The desktop user-agent path was attempted; cookies.txt import was
the recovery route before the device-code prototype. Real-account feed acceptance remains pending.
Use the current yt-dlp wiki's incognito export procedure to avoid cookie rotation:
https://github.com/yt-dlp/yt-dlp/wiki/Extractors#exporting-youtube-cookies

## Phone-only session maintenance (0.3.1)

The Android app works independently. No Mac companion, browser synchronization
service, public server, pairing receiver or ADB connection is needed during use.
The cancelled companion implementation was removed from source and the APK.

YouTube response Set-Cookie headers are now merged into the encrypted session.
Updates apply only to root-path youtube.com/www.youtube.com cookies. Foreign
cookies, malformed values and unrelated paths are rejected. Expiry metadata is
preserved across restarts, expired cookies are omitted, and server-deleted login
cookies invalidate and remove the stored session. Ordinary rotation preserves
the account revision so paging keeps working. Responses from a prior revision
cannot resurrect a session after sign-out. Existing encrypted header-only session
records remain readable and migrate on their next write. Login/import also save
any cookie updates returned during verification.

This maintains updates supplied by YouTube; it cannot recreate a revoked session
or bypass a Google requirement to sign in again. No artificial keep-alive requests
or permanent-login guarantees are added. The initial WebView login remains blocked
by Google on this Pixel, so real-account feed acceptance still requires import.

An initial/recovery import can be done entirely on the phone: Firefox for Android
supports the cookies.txt extension by Lennon Hill:
https://addons.mozilla.org/en-US/firefox/addon/cookies-txt/
Sign in to YouTube in Firefox, export the current site's cookies in Netscape
format, and select that download in YouPoop's Import cookies.txt picker. A
computer is optional for creating the export. Keep the export private and delete
it after import. The browser/extension is not needed for ordinary app playback.

Verification: assembleDebug, assembleDebugAndroidTest, testDebugUnitTest and
lintDebug passed. The five isolated Keystore tests were run directly with adb
instrumentation, preserving the installed app and user data (no Gradle connected
runner cleanup). The APK has no companion receiver or companion code and was
installed as version 0.3.1 on the Pixel.

## Phone-only device-code prototype (0.3.2-prototype)

Open **Account → Try device-code sign-in**, copy the displayed activation code,
and choose **Open Google in Chrome**. Complete Google's approval yourself, then
return to YouPoop. Google may identify the client as **YouTube on TV**, rather
than YouPoop. This prototype uses the published TV client's configuration,
discovered from YouTube's current TV page and script; it does not use a private
YouPoop Google Cloud client. No computer, cookie-export extension, Play Services
or embedded Google login is needed for this path.

The app polls at Google's requested interval, handles pending approval, slow-down,
denial and expiry, and allows cancellation. Approval alone does not replace an
existing session: the candidate must produce a nonempty Home feed, successfully
refresh its token, and load Home again with the refreshed token. These checks
require an account that has Home recommendations. After success, open Home and
compare the recommendations yourself. TV recommendations can differ from WEB.

Access and refresh tokens are stored in the same Android Keystore encrypted,
backup-excluded storage as cookie sessions. Access tokens refresh before expiry
when account requests need them. TV client version/visitor context is refreshed
periodically. Refresh tokens may still expire or be revoked, requiring approval
again. Sign out removes local tokens and their encryption key; it does not claim
to revoke Google's server-side authorization. Revoke that separately in Google
account settings if desired.

The TV account client uses an isolated cookie-free HTTP client, restricts account
destinations, disables redirects and never logs credentials. Anonymous extraction
and playback receive no OAuth tokens. TV Home maps to `default`, library to
`FEmy_youtube`; existing account tabs continue using the repository interface.
Parsing supports TV video/playlist tiles and continuation tokens in addition to
the existing WEB renderers. Watch reporting, likes, subscriptions and comment
posting are not part of this prototype.

This is a private YouTube client flow, not a guarantee supplied by the public
YouTube Data API. Google may change or reject it. Cookie import remains available.

Verification: debug assembly, all 52 offline unit tests and lint passed. All six
isolated Keystore device tests passed on the Pixel, including encrypted OAuth
restoration, refresh without a session revision change, and stale-token rejection
after sign-out. Synthetic TV renderer fixtures and OAuth parsing tests require no
live account. Manual public endpoint probes confirmed device-code issuance and
the pending-approval response. APK 0.3.2-prototype is installed on the Pixel.
The owner confirmed successful device-code sign-in and personalized Home on
2026-11-07. The successful sign-in path requires Home to load both before and
after an immediate token refresh. Long-term refresh across expiry/restarts,
subscriptions, history/library tabs, continuation paging and sign-out still need
owner acceptance checks. Phase 4 has not started.

Sources inspected for this prototype:

- [SmartTube device-code/token endpoints](https://github.com/yuliskov/MediaServiceCore/blob/master/youtubeapi/src/main/java/com/liskovsoft/youtubeapi/auth/V2/AuthApi.java)
- [SmartTube device-code and refresh request parameters](https://github.com/yuliskov/MediaServiceCore/blob/master/youtubeapi/src/main/java/com/liskovsoft/youtubeapi/auth/V2/AuthApiHelper.java)
- [SmartTube service source](https://github.com/yuliskov/MediaServiceCore)
- [SmarterTube phone client reference](https://github.com/CodeSculptor/SmarterTube)

## Reporting, ratings and subscriptions (0.4.0)

The owner confirmed all Phase 3 account checks worked before authorizing this
phase. Phone-only device-code login remains the primary tested account method.

The player now reads the current account rating, like count, creator channel ID
and subscription state from authenticated player/next metadata. Like and Dislike
are mutually exclusive; tapping the active rating removes it. Subscribe and
Unsubscribe use the creator's validated channel ID. Unknown subscription state
shows an unavailable control instead of guessing. Actions are serialized with
account requests and update the UI after an accepted response; Refresh retrieves
current state. Signed-out playback continues, with account mutations disabled.

Watch-history sync defaults on and can be disabled in the player. A separate
account player request obtains signed playback/watchtime tracking URLs; stream
resolution and media requests remain anonymous. One random 16-character playback
nonce is shared across the session's playback and watchtime pings. Tracking URLs
are restricted to HTTPS YouTube stats paths and are never logged or persisted.
Device-code sessions send them to `www.youtube.com` with the account's bearer
token (without it YouTube accepted the pings but did not record history);
cookie sessions send them without credentials. Reporting preserves the returned tracking parameters,
adds real playback position and watched start/end intervals, and runs every 30
seconds while playing, on pause/seek/video changes and on ordinary service stop.
It continues during background playback. Seeks, buffering and pauses do not count
as watched ranges, and no fully-watched shortcut is used. Sign-out/revision guards
prevent queued samples from being sent under a different session. Failed reports
show a player status and do not stop playback; failed segments are not queued to
disk. Forced process termination can lose the most recent unsent interval.

YouTube supplies the like count when available; hidden/missing counts show a dash.
**Estimate dislikes** is off by default. Enabling it fetches video-ID-only data
from Return YouTube Dislike, labels dislike totals with `≈`, and caches responses
in memory for 30 minutes. These are third-party estimates, not YouTube's private
exact totals; unavailable estimates leave a dash. No Google credentials or votes
are sent to that service. The sync and estimate toggles persist as ordinary
preferences. New videos use the current preferences.

Owner acceptance for this update:

1. Play a video, pause after at least 30 seconds, and check youtube.com History
   and resume progress. Seek ahead and confirm skipped time is not reported as
   watched. Check playback with the screen off and with sync disabled.
2. Like a video and verify the rating on YouTube; tap again to remove it. Test
   switching between Like and Dislike, then restore the desired rating.
3. Subscribe/unsubscribe on a creator and confirm the change on YouTube. Refresh
   should reflect the latest subscription and rating state.
4. Enable estimated dislikes if desired and check the approximate label. Disable
   them to stop third-party requests. Test offline failures and sign-out.

Watch Later mutations, comments and Phase 5 extras are not implemented in this
update. History was confirmed on a device-code account in 0.5.4; cookie-session
history and mutation acceptance remain unverified, and a successful HTTP response
alone is not proof that YouTube retained progress.

Current source references:

Verification for 0.4.0: `assembleDebug testDebugUnitTest lintDebug` passed with 66
unit tests and no lint errors. New offline coverage includes synthetic TV account
metadata, unknown states, unrelated channels, rejected action responses, tracking
destination restrictions, signed-parameter preservation and watched intervals
across seeks, pauses, buffering, account revisions and disabled sync. APK signing
and 16 KB ZIP alignment checks passed. The update was installed on the Pixel
without clearing its account data. No ratings or subscriptions were changed by
automated tests.

- [SmartTube action endpoints](https://github.com/yuliskov/MediaServiceCore/blob/master/youtubeapi/src/main/java/com/liskovsoft/youtubeapi/actions/ActionsApi.java)
- [SmartTube action request bodies](https://github.com/yuliskov/MediaServiceCore/blob/master/youtubeapi/src/main/java/com/liskovsoft/youtubeapi/actions/ActionsApiHelper.java)
- [SmartTube tracking parameters](https://github.com/yuliskov/MediaServiceCore/blob/master/youtubeapi/src/main/java/com/liskovsoft/youtubeapi/track/TrackingApi.java)
- [yt-dlp current mark-watched code](https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/extractor/youtube/_video.py)
- [Return YouTube Dislike data sources and estimation](https://github.com/Anarios/return-youtube-dislike/blob/main/Docs/FAQ.md)

### Like-count correction (0.4.1)

The player now carries NewPipe's public like count in its source-neutral video
model instead of discarding it during stream extraction. It uses that count if
TV account metadata omits likes, including during signed-out playback or account
metadata errors. Counts use the feed's compact K/M style; unknown/hidden counts
remain a dash and known zero remains zero. Feed cards themselves show views,
which are never substituted for likes. TV transport-control count text is also
supported even when it lacks a like action endpoint.

Debug assembly, lint and all 70 offline unit tests passed, including public-count
fallback, blank account fields, zero/unknown counts, account count precedence and
TV transport count parsing. A separate manual, anonymous public extraction probe
for `aqz-KE-bpKQ` returned 110,336 likes; no automated test contacts YouTube. APK
signature and alignment checks passed and version 0.4.1 was installed on the Pixel.

### Collapsible controls and comments (0.4.2)

The player title opens a **Details and controls** dropdown, collapsed by default
for each newly selected video. It contains quality, ratings, subscription actions
and sync/estimate toggles. Expanded controls scroll within a bounded area so the
community panel stays accessible. Playback errors and retry remain visible even
when details are collapsed. Landscape/PiP continue showing the video alone.

Below the dropdown, **Comments** opens by default. Swipe left to **Related videos**
and right to return; either tab can also be tapped. Selecting a different video
returns to Comments. Each tab scrolls vertically independently. Comment reading
uses anonymous NewPipe extraction behind VideoRepository, without account tokens.
It displays authors, avatars, text, date, likes, pinned/creator-heart labels and
expandable long text. Load more and retry preserve existing comments; disabled,
empty, loading and error states have separate messages. Posting, replies and
comment voting are not added in this update.

Jsoup 1.22.2, already present at runtime through NewPipe, is explicitly available
at compile time to turn optional comment HTML into plain text. No HTML is run in
a WebView. Comment requests and mapping run on IO. Changing/clearing playback
cancels pending requests and clears the previous comment list.

Verification: debug assembly, lint and all 77 offline tests passed. Added tests
cover comment mapping, HTML/entities, missing metadata, stale-result cancellation,
video changes, disabled comments and paging failure/retry/deduplication. A separate
manual anonymous probe loaded 20 public comments plus a second page of 20 for
`aqz-KE-bpKQ`, with no extraction errors. Automated tests make no live requests.
APK signature/alignment checks passed and 0.4.2 was installed with existing data
preserved. The Pixel was locked afterward; dropdown/gesture acceptance on the
physical screen remains for the owner to check.

Extractor APIs verified against the pinned release:

- [CommentsInfo paging API](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.26.5/extractor/src/main/java/org/schabi/newpipe/extractor/comments/CommentsInfo.java)
- [Comment item fields](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.26.5/extractor/src/main/java/org/schabi/newpipe/extractor/comments/CommentsInfoItem.java)

### Playback throughput fix (0.4.3)

YouTube's media servers throttle open-ended byte ranges to roughly real-time
speed. YouPoop fetched each split video/audio stream as one open-ended request,
so a 1080p60 stream (6.9 Mbps) downloaded at 5.6–6.1 Mbps and playback stalled
repeatedly. `ChunkedDataSource` now reads progressive `googlevideo.com` streams
(those advertising `clen`) as consecutive bounded ranges of at most 10 MB, like
yt-dlp and NewPipe. Streams smaller than one chunk, typically audio, also get a
bounded range: the throttle applies to any open-ended request and holds audio near
real time, which caused a 24.7 s stall before this was fixed. Manifests and live
segments without `clen` pass through unchanged.

Measured for the same 1080p stream: 6.1 Mbps open-ended vs 130.7 Mbps chunked on
the Pixel 8 (Wi-Fi), and 5.6 vs 325 Mbps from the development Mac. A 60 s 1080p60
playback run on the Pixel afterwards had no stalls and no dropped frames; video
chunks loaded at 61–108 Mbps. Cold start was 3.6 s to resolve and 5.7 s to the first
frame. Transfers while the 50 s buffer is full appear slow in `transfer` logs
because the player pauses reading, not because of throttling.

Also in this update: comment extraction starts after the stream resolves instead
of competing with playback startup; player state no longer emits a UI update for
every player event; picture-in-picture parameters are only sent to the system
when they change.

Debug builds log startup and stall timings under logcat tag `QuietubePerf`
(`resolve_ms`, `first_frame_ms`, `stall_ms`, and a summary every 15 s of
playback). No URLs or video IDs are logged:

```sh
./.tools/android-sdk/platform-tools/adb logcat -s QuietubePerf
```

Device tests in `ChunkedDataSourceDeviceTest` use an in-memory source. The live
throughput comparison runs only when requested:

```sh
./.tools/android-sdk/platform-tools/adb shell am instrument -w -e live true \
  -e class 'dev.quietube.playback.ChunkedDataSourceDeviceTest#liveThroughputOnThisDevice' \
  dev.quietube.test/androidx.test.runner.AndroidJUnitRunner
```

## Wi-Fi prefetch and rating buttons (0.5.0)

On Wi-Fi, videos that stay visible for 400 ms in Home/feeds, search results or the
Related tab are resolved before they are tapped (`PlaybackPrefetcher`), so a tap
can start loading media immediately. At most six visible videos are queued and two
resolve at a time; scrolling replaces the queue. A tap reuses a finished or
in-flight result. Results are kept for one hour (stream URLs last about six) and at
most 40 are kept. Failures are not cached, a tap that shared a failed prefetch makes
its own attempt, and a rate-limit response pauses prefetching for ten minutes
without affecting taps. If prefetched stream URLs are rejected, for example after
moving from Wi-Fi to mobile data, the existing retry re-extracts instead of reusing
the cache. Nothing is prefetched on mobile data or metered Wi-Fi such as a hotspot.

Like and dislike buttons now sit under the video title instead of inside the
collapsed details. They show counts in compact form (dislike estimates are marked
`≈`) and are enabled when signed in; tapping the active rating removes it.

## Mini player and pull-to-refresh (0.5.1)

Leaving the player while a video is active shows a mini player above the bottom
edge of every screen: live video, title, channel, play/pause and a close (×)
button. Tapping it reopens the full player. Close saves resume progress, sends the
final watch-history interval and stops playback. Picture-in-picture still starts
from the full player when leaving the app.

The player title now opens and closes the details section by itself; the
"Details and controls" label is gone (the chevron remains).

Home and the other feeds refresh by pulling down. The current items stay visible
until fresh results arrive, and a pull skips the 30-second feed cache. The Refresh
button was removed.

## Feed fixes and comment pull-to-refresh (0.5.2)

- History was empty: on the TV client its tiles open Shorts with
  `reelWatchEndpoint`, which the parser ignored. Those tiles are now videos.
- History stopped after the first page: TV continuation responses also contain
  a stub `contents`, and the parser read that instead of `continuationContents`.
  Paging now continues. The fix applies to every TV feed; only History was
  checked on the device.
- Playlists showed unrelated videos: the TV client remapped
  `FEplaylist_aggregation` to `FEmy_youtube`, a mixed overview page. It now
  requests the owner's playlists directly, and playlist tiles that open via
  `browseEndpoint` `VL<id>` are parsed with their video count.
- Back from an opened playlist returns to the playlist list instead of leaving
  the app.
- The feed name heading was removed (the selected chip already shows it); an
  opened playlist still shows its title.
- Comments refresh by pulling down, keeping current comments visible; the Refresh
  button was removed.

## Feed and account fixes (0.5.4)

- Watch history was not recorded: YouTube accepted the anonymous tracking pings
  but did not add the videos to History. Device-code sessions now attach the
  bearer token. Verified on the device: a video played in the app appeared
  first in History. History had looked wrong because it showed only what other
  devices had recorded, mostly Shorts (which stay hidden).
- History skips up to five pages of Shorts at a time, up from three.
- Playlists showed an endless spinner: the TV client returns a continuation that
  repeats the same playlists. Paging stops once a page adds nothing new.
- Pull-to-refresh on Home lists videos you have not seen yet first, fetching up
  to two more pages when needed, then the earlier videos in shuffled order. The
  list returns to the top. YouTube's TV Home changes only slightly between
  requests, so without this the top of the feed looked the same.
- Your account avatar replaces the Account button and appears with your name on
  the account screen (`account/accounts_list`).
- Comment avatars load again after upgrading NewPipeExtractor to v0.27.0.
- The app name in the header is written "YouPoop", with the logo to its left on
  Home and Search. The wordmark uses the system's bold condensed Roboto, the
  closest free match to YouTube's proprietary YouTube Sans. Body text was
  already Roboto, as in YouTube; text colours now match YouTube's dark theme
  (#F1F1F1 primary, #AAAAAA secondary).
- Screen transitions follow Android instead of crossfading (`ui/ScreenMotion.kt`).
  Opening a screen slides it in from the right while the previous one shifts
  left and dims; the back arrow reverses it. The back gesture reproduces the
  system cross-activity animation that Settings uses, with values taken from
  AOSP `DefaultCrossActivityBackAnimation`. While dragging, the screen scales to
  90% and (left-edge swipe) moves to 8dp from the right edge, never further; the
  previous screen waits 96dp to the left at the same scale under an 80% black
  scrim. After release the screen fades out over the first 90ms of a 450ms
  emphasized animation as the previous one grows to full screen; cancelling
  springs back. Progress comes from the NavigationEvent dispatcher, while NavHost
  still performs the pop.
- New round logo from `art/logo.svg`. The SVG wraps a 426×426 PNG whose poop
  shape is a transparent cutout; the app fills it white and ships it as bitmaps.
  The launcher icon uses the logo's red (#C10800) as its adaptive background and
  sizes the circle to the 72dp visible area, so any launcher mask is filled to
  the edge. `drawable-nodpi/ic_quietube.png` is the header logo.
- The player has no "Now playing" bar: the video sits at the top, and Back, Play
  on TV and picture-in-picture overlay it, shown and hidden with the player
  controls.
- **Play on TV** (`cast/`): finds TVs on the Wi-Fi with SSDP/DIAL and plays the
  current video, from the current position, in the TV's YouTube app, then pauses
  the phone. YouTube's phone app does it the same way: a DIAL launch with a
  one-time pairing code, which YouTube exchanges for the screen's lounge token,
  then a Lounge (MDX) `setPlaylist`. Lounge is not a public API and may break.
  The TV plays under its own account, so ads appear unless that account has
  Premium. DIAL is plain HTTP, so those few requests use a socket limited to
  private IPv4 addresses, and cleartext stays disabled app-wide. Android 17 asks
  for the nearby-devices (local network) permission the first time. Verified
  with a Hisense VIDAA 55Q6Q.
- **Direct from phone** (experimental, no ads): for TVs with a DLNA media
  renderer, the phone serves the video itself. It downloads YouTube's separate
  H.264 (up to 1080p) and AAC tracks and remuxes them on the fly into one
  Matroska file. Then it sends the file's address to the TV with UPnP
  AVTransport. Only the TV's address may connect, at a random path. A
  foreground service (`StreamService`) keeps the phone streaming with the screen
  off and has a Stop action. Lounge seeks in YouTube-app mode are implemented but
  not yet tested.
  - TV players seek by byte offset, so the stream poses as a complete file of
    fixed size. Its header has the segment size, the duration and Cues. Byte
    offsets in the cluster area map linearly to time, and a request for any
    offset is answered with clusters from the keyframe for that time.
  - The Hisense ignores the Cues and estimates the offset from size and
    duration, which the linear map matches. It counts its clock from the first
    timestamp it receives, so the file starts at 0:00. Once frames are showing,
    the phone seeks the TV to the cast position.
  - While the TV plays, the phone's seek bar shows the TV's position, polled
    each second. Seeks and ±5/15s on the phone move the TV, and the paused phone
    player loads nothing. Pressing play or Stop on the phone continues there
    from the TV's position.
  - Verified on the Hisense: playback, pause and resume, screen off, and
    AVTransport seeks from the phone's seek bar and +15s button. Seeks to 2:00,
    5:00 and 20:00 were served from 119s, 299s and 1199s, and the TV reported
    matching times. Seeking with the TV remote is still to be checked by hand.

## UI refresh — Phase 1

Account now has System (default), Light and Dark appearance controls, and an
opt-in wallpaper-colour switch on Android 12+. Appearance lives in its own
DataStore and is not part of account cleanup. It applies to the current screen
and mini player without recreating the activity or restarting playback.

The full light/dark palettes were generated from #FF0033 using Material Color
Utilities 0.3.0 (Tonal Spot), with near-black dark surfaces and stronger action
reds adjusted for contrast. The generated constants ship in the app; no colour
library or network dependency was added. All Material 3 colour roles, Roboto
text styles and corner shapes are explicit. Video surfaces remain black and
video overlay icons and thumbnail badge text remain white. Predictive-back
geometry and its black scrim retain the existing platform animation.

Android 12+ remembers the app's light/dark launch mode for the native splash.
Older Android versions disable the starting-window preview and wait for the
saved appearance before drawing, avoiding a mismatched system-theme flash.
The launch background is neutral rather than wallpaper-derived. The adaptive
icon now has a monochrome vector traced from the original logo's alpha cutout.

Verification and remaining device checks are recorded in
[the Phase 1 report](ui-refresh/phase1-report.md).

## UI refresh — Phase 2

Video cards now show a thin watched-progress bar when progress and duration are
known: hidden below 2%, full from 95%, and hidden for live streams. Feed, search
and related results use saved Room progress when available, falling back to the
progress supplied by YouTube. Results read progress when they load. Each card
exposes one accessibility label including its metadata and watched percentage;
the thumbnail is decorative. The player title announces its expanded state.

YouPoop accepts HTTPS video links for youtube.com, www.youtube.com,
m.youtube.com and youtu.be, including watch, shorts and live URLs. Sharing plain
text containing a YouTube video link also works. Links are validated and reduced
to a canonical watch URL; supported t/start timestamps override saved resume
positions for that launch. Other hosts, userinfo, malformed IDs and invalid
timestamps are rejected with a snackbar. Tracking parameters are discarded.
The app does not claim domain verification: Android's link settings/defaults
control which app opens these domains. The debug-only video_url extra stays
restricted to debuggable builds, and recreation does not replay launch intents.
History reporting still follows the existing sync preference.

Account, engagement, history-sync and cast messages use consumed snackbars;
errors with retry and empty/disabled content states stay inline. Feed and search
share skeleton cards with a subtle shimmer that stops when system animations
are disabled. No new service, network integration or dependency was added.

Verification: debug assembly, all 115 JVM tests and lint passed (zero errors,
41 existing warnings, no new warnings). On the Pixel 8, VIEW at 90 seconds,
SEND at 120 seconds, invalid-link feedback, watched progress in feed/search,
and merged card accessibility labels were checked. See
[the Phase 2 report](ui-refresh/phase2-report.md) for file references, screenshots
and the remaining device checks.

## UI refresh — Phase 3

Settings is now a separate screen, reached from Account, the feed/search account
menu and video details. It contains appearance, playback notes, watch-history
sync, the opt-in Return YouTube Dislike setting and its data disclosure, and
version/licence information. SponsorBlock and DeArrow are listed as unavailable;
no integration or network requests were added for them. Existing preference
stores and defaults are unchanged. Appearance still survives sign-out.

The player title opens a partially expanded description sheet with channel,
views/date, quality, subscription actions, Settings and the extractor's available
description as selectable plain text. HTML is converted locally with Jsoup;
no WebView or additional request is used. The previous inline details panel and
its sync switches are gone. Quality uses radio rows in a bottom sheet, retaining
the current position when changed. Play on TV also uses a sheet with scanning,
separate YouTube-app/direct options, Search again and the existing explanation.
The local-network permission flow is unchanged.

Account has a large app bar, a connected profile and action list when signed in,
and a primary Google sign-in action when signed out. Device-code sign-in stays
experimental; its pending code and browser/copy/cancel actions appear in a card.
The clipboard remains sensitive on supported Android versions, and browser
launch still prefers Chrome then falls back. Sign-out now asks for confirmation
before its existing cleanup. Sign-in explanations expand on demand. Playlist
rows use Material list items with a 16:9 cover.

Verification: debug assembly, all 120 offline JVM tests and lint passed (zero
errors, 41 existing warnings, no new findings). Pixel checks covered Settings
navigation/live appearance, Account and sign-out cancellation, description and
quality sheets, position retention on 720p selection, and discovery/options for
the Hisense TV. No actual cast or sign-out was performed. See
[the Phase 3 report](ui-refresh/phase3-report.md) for evidence and remaining checks.
The proposed Phase 4 navigation was approved and is implemented below.

## UI refresh — Phase 4

Home, Subscriptions and Library are now the top-level destinations. Library opens
History, Watch Later, Liked videos and Playlists in one more tap. Signed-out
Subscriptions and Library offer sign-in instead of disabling navigation. Material
3 NavigationSuiteScaffold shows a bottom bar on phones and a rail from 600dp of
window width. The player hides the navigation; its mini player sits above the
phone's bottom bar. Expanded search temporarily fills the window and hides the
navigation and mini-player dock while playback continues.

FeedViewModel keeps loaded feed/playlist pages, cursors and retry state in memory
for the current account. Each feed and opened playlist has separate saveable
scroll/app-bar state. Re-tapping the selected destination scrolls to the top and
refreshes its feed. Library's static list only scrolls to the top. Top-level
navigation closes search/account/settings overlays; Library consistently opens
its list. Back from a top-level Subscriptions or Library screen returns to Home;
Library's child feeds and opened playlists retain their normal back steps.
All routes continue through the existing ScreenCard and predictive-back motion.

Feed app bars hide on upward scrolling and return on downward scrolling, with
pull-to-refresh retained. Account and Settings have collapsing large app bars.
Search uses a full-screen expandable Material search bar, recent-search rows and
Clear history, with the existing result cards, paging, suggestions and error
states. Recent searches stay in the local `search_history` DataStore, newest
first, capped at 20 distinct queries (500 characters each). Clearing history or
signing out removes them. Restoring an existing query does not add it back to
cleared history; unfinished drafts also survive process restoration.

The navigation-suite dependency uses version 1.3.2 from the existing Compose BOM;
no BOM upgrade or new service integration is included. Account networking,
stream URL handling, casting and playback-service logic are unchanged.

Verification: debug assembly, all 130 offline JVM tests and lint passed (zero
errors, 41 existing warnings, no new findings). Pixel checks and screenshots are
recorded in [the Phase 4 report](ui-refresh/phase4-report.md). Phase 5 has not started.

## UI refresh — Phase 5 (0.5.5)

The app now uses Material 3 Expressive motion, connected rating toggles and
filled/tonal subscription controls with shape and colour morphing. Accepted
rating/subscription actions emit one Confirm haptic; recomposition, refresh and
network rollback do not. Actions update immediately, serialize requests and
roll back on failure with Retry. Unsubscribe offers Undo. Notice IDs, video
context and account revisions prevent stale responses or snackbar actions from
modifying a different video/account. The EngagementViewModel owns all action
state; no new account storage or service integration was added.

Indeterminate circular loaders use Expressive loading shapes, including
pull-to-refresh. Remove animations switches them to static shapes and also
stops skeleton shimmer. The observer reads the setting directly to avoid stale
ValueAnimator cache values during a live setting change. Appearance settings,
privacy restrictions and ScreenMotion's navigation/back timings are unchanged.

Compose BOM is pinned to 2026.09.00 and Material 3 to 1.5.0-rc01. The owner
approved the release candidate because stable 1.4.0 lacks the required APIs.
The upgrade also migrates deprecated list, tab, sheet and search APIs. Search
keeps its existing route/results/history and now uses TextFieldState with
one-way draft updates, avoiding lost characters from a feedback loop.

Verification: debug/sample assembly, all 143 offline JVM tests and lint pass
(zero errors, 41 existing warnings, no new findings). Pixel checks cover
anonymous playback, PiP, mini-player return, search typing/submission and an
edge-back commit. Reduced-motion loading captures match pixel-for-pixel.
A separate samples variant provides reproducible light/dark captures of the
production controls using synthetic data; it does not read the owner's session.
See [the Phase 5 report](ui-refresh/phase5-report.md) for screenshots, exact scope
and remaining manual acceptance. Phase 6 has not started.

## Phase 5 review fixes (0.5.6)

The profile button now opens Account directly; Settings stays on Account. The
persistent signed-out rating note is removed. Attempting to tap a disabled
rating shows a short sign-in snackbar, without enabling the action; the same
explanation is available as an accessibility action. Successful watch-history
session starts and progress reports are silent. Failures still report that sync
was not confirmed. The video buffering overlay returns to a white circular
spinner; the mini player and other loaders retain Expressive indicators.

Predictive-back completion now keeps the outgoing screen hidden until NavHost
removes it. Previously our 450 ms animation reset its alpha while Navigation
could retain the outgoing layer for its 1000 ms hold, revealing it again. The
change preserves the gesture geometry and timings and supports another back
gesture while the previous layer is still settling.

Thumbnail loading was separate from playback prefetch: images only started
loading when their cards appeared. Feeds, search and Related now warm two covers
ahead and one behind through the existing anonymous Coil loader and cache, at
the card's decoded size. Work is deduplicated, bounded to three requests and
cancelled when no longer relevant. Speculation is restricted to unmetered Wi-Fi;
visible images keep their existing network behaviour. Sign-out cancels pending
look-ahead before wiping the image cache. No new dependency, credentials or
network integration is involved. Outgoing search/player callbacks can no longer
replace the active feed's playback-prefetch queue; Related only prefetches while
its tab is selected.

Six new offline tests cover cover selection, unknown/skeleton keys, image
fallbacks, request reuse/cancellation, network policy, bounds and size changes.
All 149 JVM tests pass with no new lint findings. Native checks on the Pixel
confirm tap-only feedback, direct Account/Settings navigation, short/long
edge-back completion and an offscreen 960 × 540 decoded thumbnail in memory.
Updated synthetic light/dark samples are included in the Phase 5 report. The
release variant is used for the final install to avoid debug rendering overhead.

## Dark Settings flicker investigation

The owner noticed a slight brightness flicker on empty-area taps in dark
Settings on the Pixel 8. In the separate signed-out installation, a 15,000-pixel
background region stayed exactly #101215 before and after tapping the empty
Settings header. Display diagnostics instead showed the physical mode switching
60 → 120 → 60 Hz on touch. Holding 120 Hz kept the mode stable, and the owner
confirmed the visible flicker stopped. The temporary refresh/stay-awake overrides
were restored after comparison; the owner chose to retain adaptive refresh.

This was a display refresh-rate effect rather than an app background-colour
change. No theme, ripple, navigation or playback change was made for it. A
phone-wide fixed refresh rate is a workaround with a battery-use tradeoff;
it is kept separate from the app defaults. Source and test results remain those
of 0.5.6.

## Foreground 120 Hz UI (0.5.7)

Following the display-flicker diagnosis, the owner requested steady 120 Hz inside
the app while retaining adaptive refresh for the phone. MainActivity now applies
a window-scoped refresh-rate preference while resumed outside PiP. It selects
120 Hz (including fractional 119.88 Hz modes) at the current resolution, falls
back to an available rate on other displays, and restores the original window
preference when paused or in PiP. Configuration/focus changes reapply the request
without repeatedly rewriting unchanged attributes. Android 15+ window frame-rate
balancing is disabled only while the foreground request is active and restored
on release. No system setting, theme colour, artificial animation or permission
was added. Android retains authority over user limits, power saving and thermal
constraints.

On the Pixel 8, dark Settings stayed at 120 Hz in all 15 measured idle/tap samples,
with global min refresh unset and peak refresh unchanged. The window request
cleared after leaving the app and entering PiP, then returned on PiP expansion.
Playback and PiP worked in the isolated signed-out app. Five new offline tests
cover Pixel/fractional modes, 90/60 Hz fallback, higher-rate-only displays and
invalid/missing rates. Verification and final installation are recorded in the
Phase 5 report.

## Account idle refresh correction (0.5.8)

The owner's Account-page report exposed a gap in the 0.5.7 check: DisplayManager
reported the requested/cached 120 Hz, while SurfaceFlinger's pacesetter showed
the actual render and physical modes dropping to 60 Hz while idle. Those earlier
DisplayManager readings were insufficient to claim a steady physical 120 Hz.
Explicit display-mode and View/Compose frame-rate preferences were tested but
also allowed the compositor's idle fallback; they were not retained.

SmoothRefreshRate now keeps a foreground-only, vsync-scheduled redraw cadence
alongside the existing window preference. It changes no visual property and
stops/removes its callback on pause and PiP. This keeps static pages active for
the compositor, at the cost of higher GPU/battery use while the app is open and
idle. Global adaptive settings, permissions and dependencies are unchanged.

In the isolated Account screen, SurfaceFlinger—not DisplayManager—reported
120 Hz render and physical modes in all 25 idle/tap samples. Lifecycle, release
build and signed-in Account checks are recorded in the Phase 5 report. This is a
rendering workaround for the panel/idle-policy interaction, not a theme-colour
change or a claim that a refresh hint alone pins the panel.

The installed optimized release also passed 25 signed-in Account idle/tap
samples at a real 120 Hz, and the owner confirmed the visible flicker is gone.
The PiP check rendered zero UI frames over two seconds with its refresh preference
cleared. All 154 offline tests and builds passed, with no new lint findings.
Temporary stay-awake was restored; global adaptive refresh remains enabled.

## Review fixes and restructuring (0.5.9)

A read-through of the whole app found four defects, several avoidable requests
and a few structures that had grown hard to read. Nothing here adds a feature,
dependency, permission or network destination.

Fixed behaviour:

- Feed paging: a failed "load more" used to be requested again as soon as it
  failed, for as long as the end of the list was on screen. Signed in, that was
  one request per second against an account that may already be rate-limited.
  Automatic paging now waits while an error is shown; "Try again" and "Load
  more" still work.
- Direct casting: dismissing the cast sheet or rescanning while a send was in
  progress cancelled the send but left its stream, foreground service and wake
  lock running with nothing in the UI to stop them. A cancelled or failed send
  now ends the stream it started, and a cast cancelled before its stream exists
  never replaces the one already playing.
- Liking or subscribing cleared the account's resume positions along with the
  feed cache. Only the feed cache is cleared now.
- Playlist and related videos now recognise audio-only live streams, as search
  already did.

Fewer requests. Opening a video signed in fetched the account `player` response
twice (once for engagement, once for history tracking), each a second apart
behind the account request lock. The two callers now share one response for up
to a minute; a second watch of the same video still fetches its own tracking
URLs. The response is held in memory only, tied to the session revision and
dropped on sign-out. Changing a sync setting no longer reloads the playing
video's account details, and the dislike estimate no longer waits for them.
Resume positions are pruned once per service start rather than on every save.

Privacy-relevant details: the direct-stream failure log now records only the
exception type, because a source error's message can quote the URL it failed
on. The unused `final` flag is gone from watch reporting, so the TV client's
"mark whole video watched" shortcut cannot be sent by mistake.

Structure: `MainActivity` is an `App` composable plus one composable per
destination; `PlayerScreen` takes grouped actions; `AccountPageParser` has a
function per renderer kind; feed selection storage lives in `FeedPreferences`;
JSON helpers, YouTube ID patterns and watch segments each have one definition.

`assembleDebug`, the offline unit tests (including new ones for paging,
engagement settings and the JSON walk) and lint pass with no new findings.

The R8 release build of this branch was then installed over the signed-in app
on the Pixel 8 and checked by hand:

- Launch: cold start in about 0.35 s, signed-in Home loaded.
- Paging: with Wi-Fi and mobile data off, the end of Home showed "Feed
  unavailable / Try again" and stayed there for 12 s with no spinner; back
  online, "Try again" loaded the next page.
- Watch history: 45 s of playback produced no sync message, and History listed
  the video first with progress matching the paused position. Likes and the
  dislike estimate both appeared on the player.
- Direct cast to a Hisense VIDAA TV: dismissing the sheet mid-send, by tapping
  outside it or dragging it down, stopped the stream service within two
  seconds and the TV never fetched the stream. A completed cast followed a
  15 s seek on the phone, and Stop ended the service.

One thing the fix does not cover: Back (key or gesture) while a send is in
progress does not reach the sheet's dismiss callback, so the cast completes
and shows the usual "Playing on ... Stop" row. Released 0.5.8 behaves the
same, so this is existing Material sheet behaviour rather than a regression,
and nothing is orphaned. Not checked on the device: the sign-in and sign-out
flows, the YouTube-app (Lounge) cast, and casting a second video over a
running one.

## Typed JSON for fixed-shape payloads (0.5.9)

A review suggested replacing hand-written JSON reading with annotated
kotlinx.serialization classes. That was applied where the shape is fixed and
either ours or a documented contract: the two encrypted session formats
(cookies and the device-code session), the OAuth device-code and token
responses, the Return YouTube Dislike response and the Lounge pairing token.
This adds the Kotlin serialization compiler plugin (same version as Kotlin);
the runtime library was already a dependency.

The stored session formats are unchanged byte for byte, and tests pin them
against strings written by earlier versions: a mismatch would have signed
existing users out on upgrade. Decoding failures are rethrown without the
library's message, which quotes the input and could otherwise carry a token
into an exception. The classes are plain, not data classes, so they have no
generated `toString()`.

Deliberately not converted: the InnerTube parsers (`AccountPageParser`,
`ActionParser`, `WebConfigurationParser`) search undocumented responses for
known renderers at any depth and skip malformed items; fixed classes would
make them fail whole pages when YouTube moves a field. Search history keeps
its element-by-element filter for the same reason.

Build, unit tests, lint and the R8 release build pass. This change was not
installed on a device; the first launch after upgrading is the one to watch,
since it reads the stored session through the new classes.

## Dependency updates and vulnerability alerts

Added Dependabot configuration for weekly Gradle and GitHub Actions update
PRs, capped at five open version-update PRs per ecosystem. Related Kotlin
compiler plugins, Hilt, Room, Coil, coroutines and OkHttp artifacts are grouped
so their versions move together. Versions remain pinned and updates require
review; there is no auto-merge or automatic release.

Gradle vulnerability scanning needs the resolved dependency graph, including
transitive libraries, rather than just the declarations in the build scripts.
A main-only workflow submits that graph to GitHub after pushes and daily, with
a manual trigger as well. Dependabot alerts and security update PRs were
enabled in the repository settings and their enabled state was verified through
the GitHub API. Fix PRs depend on GitHub's advisory coverage and ability to
update the affected dependency; JitPack artifacts in particular may have gaps.
This is ongoing alerting, not a PR vulnerability gate or a local lint task.

A separate read-only PR/main workflow runs the debug build, JVM tests and
Android lint with JDK 17, Platform 37.0 and Build Tools 36.0.0. Actions are pinned
to release commit hashes, checkout credentials are not retained, and graph
submission alone receives contents-write permission. Gradle wrapper validation
is enabled and caching uses GitHub's basic cache provider. No build scans are
published. Only source/build dependency metadata is involved; the app gains no
dependency or network integration, and no account data is read or sent.

Verification: `assembleDebug testDebugUnitTest lintDebug` passed using the local
JDK and offline dependencies: 163 tests, no failures, and 24 existing lint
warnings with no app/build-source changes. All three YAML files parsed and
actionlint 1.7.12 passed both workflows. GitHub workflow execution and actual
graph submission remain unchecked until these files reach `main`; no claim is
made that the current dependency graph is vulnerability-free. No on-device
checks were run for this tooling-only change, and the installed app was left
alone.

## Critical vulnerabilities in Android build tooling

The first submitted dependency graph exposed three critical alerts: Bouncy
Castle's GOST counter reuse (CVE-2025-14813), its certificate name-constraint
bypass (CVE-2026-8763), and Netty's fragmented ClientHello SNI fallback
(CVE-2026-75595). Bouncy Castle 1.79 comes through AGP's SDK/build/signing
libraries; Netty 4.1.93 and 4.1.110 come through Android's device-test platform
and emulator-control tooling. Neither library appears in the app's release
runtime configuration. The presence of a vulnerable build dependency alone
does not establish that the affected operation is reachable in this project.

Settings now apply targeted version rules before each project's build script
resolves. Bouncy Castle's existing provider, PKIX and utility modules are aligned
at 1.85; existing Netty modules are aligned at 4.1.137.Final, excluding the
separately versioned tcnative artifacts. The rules cover both buildscript and
project configurations so lint and device-test tool configurations cannot keep
an older copy. These versions cover all three critical advisories. Updating AGP
alone was insufficient: even 9.5.1's SDK library still requests Bouncy Castle
1.80.2. Remove or revisit the overrides when upstream tooling supplies patched
versions. No dependency is added to the app and no app network or account
behaviour changes.

The same graph-generation plugin used by CI was run locally without submitting
anything. Its complete snapshot contained only Bouncy Castle 1.85 across all
three modules and Netty 4.1.137.Final across all eleven modules, with no older
copies. Separate release-runtime dependency reports found neither library.
The GitHub alerts will remain open until a graph from the patched main branch
is submitted; no alerts were dismissed or excluded from scanning.

`assembleDebug testDebugUnitTest lintDebug assembleRelease` passed with the
patched dependencies: 163 tests, no failures, and no lint errors. The online
lint run refreshed version metadata and reported 41 warnings: 21 existing
code warnings and 20 dependency-update notices (the earlier offline run had
only three update notices). No new code warning appeared. The R8 release APK
was built and signed successfully. No
on-device checks or device tests were run; the emulator-control and device-test
execution paths remain unchecked. The installed app was not changed and no
release was published.

## Remaining dependency vulnerability fixes

After the critical build-tool fixes reached main, GitHub reported six remaining
alerts: three high and three medium. The existing settings-level rules now also
patch Guava to 33.7.2 (CVE-2026-102554), jose4j to 0.9.6 (CVE-2024-29371),
JDOM to 2.0.6.1 (CVE-2021-33813), Commons Lang to 3.18.0 (CVE-2025-48924) and
Apache HttpClient to 4.5.14 (CVE-2020-13956). The tool configurations previously
resolved multiple versions of Guava and HttpClient; every configuration must
be covered, not only the root plugin classpath.

Guava is also a Media3 runtime dependency. Its rule preserves the Android
variant for Android requests and the JRE variant for build tools. The other
four libraries are tooling dependencies: bundletool uses jose4j, Jetifier uses
JDOM, SDK tooling uses Commons Lang and the Android tool libraries use Apache
HttpClient. Nothing adds an app network destination, logging or account data
access, and existing privacy restrictions remain in place.

The remaining Kotlin build-cache deserialization alert (CVE-2026-53914)
requires a compiler/toolchain upgrade. Compose and serialization compiler
plugins now use stable Kotlin 2.4.20 together, which also selects the matching
Kotlin Gradle plugin over AGP's transitive 2.2.10. AGP remains 9.2.1 and the
wrapper remains 9.4.1, within Kotlin 2.4.20's documented compatibility range.
No prerelease compiler or additional plugin was introduced.

Kotlin 2.4 makes the existing annotation default-target option redundant; it
was removed while retaining the same default. Its improved null analysis also
allowed removing an unnecessary assertion in the direct-cast sample selection
and unnecessary safe calls on the extractor's non-null description text.
Description handling still accepts a missing description and filters blank
text, as pinned by the existing unit tests.

Local generation with the CI graph plugin confirmed patched versions for all
six affected packages and preserved the Bouncy Castle/Netty critical fixes.
The release runtime report selected Guava's Android runtime variant at
33.7.2-android. The graph was not submitted and no alerts were dismissed;
GitHub can close alerts after the patched main graph is submitted.

Final verification: `assembleDebug testDebugUnitTest lintDebug assembleRelease`
passed, including all 163 unit tests with no failures. The final compilation
reported no compiler warnings, and lint retained the same 41 warnings (21 code
findings and 20 dependency-update notices), with no errors or new findings.
The optimized APK built and signed successfully. No device was connected, so
on-device playback, casting and device-tooling checks were not run. No APK was
installed and no release was published.

## Dependency update PR review

Reviewed the five initial Dependabot update PRs against the patched main branch.
Kotlin's Compose and serialization compiler plugins move together from 2.4.20
to the stable 2.4.21 maintenance release, within the existing AGP/Gradle
compatibility range. Coroutines 1.11.0 fixes cancellation races and an R8
optimization affecting `shareIn`/`stateIn`; its Android and test artifacts move
together. Room's runtime, KTX and compiler move together to 2.8.5, including
connection/Flow fixes. Its minimum SDK 23 remains below this app's 26. The
regenerated database retains version 1, the same table definition and schema
identity; no migration or destructive fallback was added.

Coil 3.6.3 includes cache, cancellation and decoder fixes. Its minimum SDK 23
also fits. The earlier PR failure used Kotlin 2.2 against Kotlin 2.4 metadata;
the security update to Kotlin 2.4 removes that compiler mismatch. Its OkHttp
integration still requests OkHttp 4.12.0, so the image update does not take the
separate OkHttp 5 upgrade. Existing client, cache and prefetch configuration is
unchanged; no integration or credential destination is added.

The OkHttp 5.5.1 PR was held back. Its three cookie-rotation test failures were
reproduced with current main merged into an isolated checkout. The Android
variant cannot load the public-suffix list in plain JVM tests without Android
platform initialization. This needs deliberate JVM/Android variant or test
setup work before merging; it is not evidence that production cookie rotation
is broken, and the authentication assertions were not weakened. No device was
connected, so on-device playback, casting, database upgrade and image-loading
checks were not run. No app release was published.

## OkHttp 5 platform migration

The OkHttp 5.5.1 update initially failed three cookie-rotation tests because
Android unit-test classpaths selected OkHttp's Android artifact. Its public
suffix list lives in Android assets and needs an initialized application
context; plain JVM tests have neither. Unit-test compile and runtime
configurations now substitute OkHttp's JVM artifact at the same pinned version.
The substitution is scoped to those configurations, leaving app and device-test
dependencies on Android. No new test framework, simulated context, internal
OkHttp hook or weakened cookie assertion is needed. OkHttp and the existing
MockWebServer compatibility artifact share one version constant.

OkHttp 5's response body is non-null, including empty HTTP responses. Account,
OAuth, dislike-estimate, extractor and Lounge response readers now use that
contract directly, removing redundant null checks and assertions. Status/error
handling and the dislike response-size cap are unchanged. Credential routing,
redirect restrictions, cookie isolation, call timeouts and log behaviour are
unchanged; no new network service is enabled.

The Android library supplies an unexported AndroidX Startup provider entry to
initialize OkHttp's application context and a bundled public-suffix asset.
Those entries are present in both merged app manifests. Initialization needs
no account data and introduces no additional network destination. The JVM
tests use the equivalent classpath resource instead of reading Android assets.

Verification: `assembleDebug testDebugUnitTest lintDebug assembleRelease`
passed. All 163 existing tests, including all eight cookie-rotation tests,
passed without changing their assertions. Compilation reported no warnings;
lint reported 32 existing warnings, down from 34, with no errors or new code
findings. The debug and R8 release APKs contain the Android suffix asset and
startup metadata, and neither contains the JVM suffix resource. Dependency
inspection confirmed the JVM implementation on debug unit-test compile/runtime
classpaths and the Android implementation on debug/release app runtimes.
No device was connected, so Android startup, signed-in requests, playback and
casting were not checked on a device. No APK was installed or release published.

## Version bump for 0.5.10

Bumped versionCode from 20 to 21 and versionName from 0.5.9 to 0.5.10 for the
dependency security fixes, compatible dependency updates and OkHttp 5 platform
migration above. This prepares the next release; it does not publish a GitHub
release or change signing.

`assembleDebug testDebugUnitTest lintDebug` passed; lint retained the same 32
warnings with no errors. The debug APK metadata reports versionName 0.5.10 and
versionCode 21. No device was connected, so no installation or on-device check
was run for this metadata-only change.

## UI refresh — Phase 6 (0.6.0)

The player is no longer a navigation route. `PlayerLayer` draws one layer over
the app with a single PlayerView, which moves between the full player and the
mini player docked above the navigation bar as the sheet's fraction changes. A
drag from either end follows the finger and settles by fling or nearer end;
the docked player swipes sideways to close. Back collapses the full player
and follows the predictive-back gesture to half-way; the app's own back
preview ignores gestures while the player covers it. The video surface is moved
by layout placement, not a graphics layer, because a SurfaceView ignores layer
transforms. The fraction is read only in layout and draw, so a drag doesn't
recompose the player. Settings opened from the description collapses the
player first. Fullscreen still follows rotation, and Back there collapses the
player. Collapse and expand use a critically damped spring four times stiffer than
Material's MediumLow, which settles in half the time; the owner found the
first version too slow on the release build.

Opening a card flies its thumbnail into the video area as a shared element; it
stays as a poster until playback starts, fails or is paused, at most 20 s. The
layer's first frame is slow (the whole player composes), so the flight waits
until it has drawn once. Started earlier, the thumbnail sat on the card for
that frame and then jumped. The card's already-decoded image is drawn
directly, so the flying copy isn't blank while Coil loads it again.

Gestures run in a plain View inside PlayerView's overlay frame, beneath the
Media3 controller, so the controller's buttons keep their touches. Feedback is
drawn in Compose. Double-tapping a side third seeks 10 s and further taps
within 700 ms add up; holding plays at 2× until release; a vertical swipe
enters or leaves fullscreen or collapses; pinching in fullscreen switches
between fit and zoom. TalkBack gets the same actions as custom actions on the
video, and the mini player offers Expand and Close.

Chapters (stream segments) are drawn as Media3's extra ad-group markers,
which give the time bar its gaps. The current chapter is labelled above the
bar, and scrubbing shows the chapter, the time and a storyboard frame.
Chapters need at least two valid entries; live videos get neither chapters
nor storyboards. Parsing failures drop only that feature, not playback.

Ambient mode blurs a tiny copy of the thumbnail behind the player in dark
theme on Android 12+, portrait only, and not in PiP or Battery Saver. The tab
row is transparent so the glow fades out behind it. The video's colours come
from Material's quantizer and content scheme on a 112 × 63 thumbnail, off the
main thread with a small cache. Only the accent roles are replaced; surfaces,
background and error colours stay the app's, so contrast is unchanged. Both
features have Settings switches, on by default.

Privacy: the new dependency is
`com.materialkolor:material-color-utilities:6.0.0` (approved by the owner),
which does pure colour maths with no network access. Storyboard sprites load
through the existing anonymous Coil loader with the disk cache disabled, so
their signed URLs stay in memory (playback state and Coil's memory cache) like
stream URLs. Chapters and storyboards come from the anonymous extractor
response the player already fetched; there's no new request type, destination
or setting that sends data anywhere.

Verification: `assembleDebug testDebugUnitTest lintDebug` and
`assembleSamples` pass offline. All 186 JVM tests pass, 23 of them new
(timeline parsing, sheet maths and settling, gesture helpers, scrub placement,
ambient conditions, card/player matching and colour extraction). Lint lists 33
entries, all in unchanged code or dependency-version notices. Pixel 8 checks
ran on the signed-out samples installation; they are listed in
[the Phase 6 report](ui-refresh/phase6-report.md), along with what wasn't
checked. The samples installation was removed afterwards and device settings
were restored. Phase 7 has not started.

Bumped versionCode from 21 to 22 and versionName to 0.6.0 for this release.

## UI refresh — Phase 7, part 1: SponsorBlock and DeArrow

Both are read-only, off by default, and switched on under Settings → Third-party
services, which says what each one receives. They share `ThirdPartyHttp`, which
follows the `DislikeEstimates` pattern: its own OkHttp client with
`CookieJar.NO_COOKIES`, no redirects, a 10 s call timeout and a 512 KB body
cap. Both send only the first four hex characters of the SHA-256 of a video
ID, a bucket that many videos share, and pick the video out of the answer
locally. Answers, including "nothing known", are cached in memory for 30
minutes (SponsorBlock) or an hour (DeArrow); nothing is written to disk.
Settings credits the data's CC BY-NC-SA 4.0 licence.

SponsorBlock asks for every category on every request, so a request doesn't
reveal which categories this viewer skips; the choices are applied locally.
Each category can be Skip, Show only or Off. Sponsor defaults to Skip and the
others to Show only, except filler, which defaults to Off because
SponsorBlock's docs warn that it marks a lot. Skipping happens in
`PlaybackService`, so it also works in the background, in PiP and from the
lock screen. A 200 ms check runs only while playing with segments to skip. A
segment is skipped only when playback runs into its start; seeking into one
plays it. Skips land past any touching skipped segments. "Skipped sponsor ·
Undo" appears in the app when the skip happened in the last 3 s, so a skip
made in the background isn't announced late. Undo seeks back and lets that
segment play for the rest of the video. Show-only segments offer a Skip
button while the controls are hidden, and a TalkBack action. Live streams get
no segments.

Segments are marked over Media3's time bar, using SponsorBlock's familiar hues
blended towards the theme's primary and set to one mid tone. Its yellow and
cyan were otherwise near-white and invisible on the white played track. The
marks leave a hole around the scrubber, which is tracked every frame while the
controls show, without recomposing.

DeArrow is titles only, as the owner chose: its thumbnails come from a server
that receives each video's full ID. A title is used only when it's the first
(best) entry and is locked or not voted down; an `original` entry keeps the
uploader's title. The `>` keep-formatting markers are stripped, since there's
no auto-formatter. Titles are requested as cards appear, three at a time, and
applied to cards, the player title, the mini player and their accessibility
labels. The description sheet shows the original title when it was replaced.
The media notification keeps the original. Turning DeArrow off shows the
originals again at once and stops all requests.

Verification: `assembleDebug testDebugUnitTest lintDebug` and
`assembleSamples` pass offline. All 198 JVM tests pass, 12 of them new. They
cover parsing, hash prefixes, skip and chaining rules, defaults, MockWebServer
checks (only the prefix in the path, all categories, no cookies, 404 as empty,
redirects and oversized bodies refused, caching) and a test that no title is
requested while DeArrow is off. Lint is unchanged at 33, none in new code.

On the Pixel 8, using the signed-out samples installation, since removed:
- **Auto-skip:** a video with a sponsor at 0–23 s jumped straight to 23.4 s and
  showed "Skipped sponsor · Undo". Undo went back to 0 and played through.
- **Show only:** self-promotion offered "Skip self-promotion", and the marks
  sat at the right places.
- **DeArrow:** replaced a search result's title, with "Original title: …" in
  the description sheet.
- **Both off:** no marks, no Skip button and original titles.

A network capture wasn't possible over adb, so "no requests while off" rests
on the unit test and the code paths (each request is gated on its setting).
Part 2 (calm options, long-press menu, app shortcuts) has not started.

## UI refresh — Phase 7, part 2: calm options, card menu, shortcuts

**Calm options.** They live in their own DataStore (`calm`), all off by
default, under Settings → Feed; Autoplay is under Playback. Hiding view counts
covers cards, their TalkBack labels and the description sheet. Hiding like
counts covers the rating buttons (icons only), dislike estimates and comment
likes. Grey thumbnails apply a zero-saturation colour filter on cards only, so
the opened video, its poster and the player's colours stay in colour.

"You're all caught up" goes in Subscriptions above the newest video with
local progress (any saved resume position, finished videos included). Nothing
is shown when nothing has been watched.

**Autoplay.** It runs in `PlaybackService`, so it also works with the screen
off. When a video ends, an "Up next in N" card offers Cancel and Play now for
5 seconds. Videos opened from an open playlist carry the rest of that playlist
(watch URLs and titles, at most 200) to the service. Autoplay continues
through the playlist and stops at its end rather than drifting into related
videos. Elsewhere it takes the first related video that isn't live, a Short or
the same video. Seeking back during the countdown cancels it, as does closing
the player.

**Card menu.** Long-pressing a card (TalkBack: "More options") opens Share
and Copy link. Both use a plain `watch?v=` link without playlist, timestamp
or tracking parameters. The sheet shows the original title when DeArrow
replaced it. Below Android 13 a toast confirms the copy, since newer versions
confirm copies themselves. Open channel, Watch Later and Not interested are
left out because there's no channel page or account action behind them yet.

**Shortcuts.**
- **Search:** a static shortcut (`res/xml/shortcuts.xml`; the samples build
  type has its own copy because static shortcuts name their package
  literally). It collapses the player and opens a fresh, expanded search.
- **Continue watching:** a dynamic shortcut for the last unfinished video,
  updated alongside each resume save to Room. It's published once a video is
  30 s in and removed when that video finishes, or at sign-out together with
  the resume positions. It holds only the plain watch link and the title,
  never a stream URL, and uses `pushDynamicShortcut`, which isn't
  rate-limited in the background.

Verification: `assembleDebug testDebugUnitTest lintDebug assembleSamples`
pass offline. All 202 JVM tests pass, 4 of them new: caught-up placement,
autoplay choice including the playlist end, share links and shortcut labels.
Lint is unchanged at 33.

On the Pixel 8, using the signed-out samples installation, since removed:
- Grey thumbnails and hidden view and like counts.
- The card menu; the share sheet showed the clean link.
- Autoplay's countdown, Play now (automatic after 5 s, three videos in a row)
  and Cancel.
- The Search shortcut, after a fix: it had returned to old results rather than
  an open search field.
- The Continue watching shortcut appearing, resuming the video and
  disappearing when the video finished.

The shortcuts were fired with their exact intents through adb rather than from
the launcher. Not checked on the device: the caught-up marker and the sign-out
shortcut removal, which both need a signed-in account; TalkBack's long-press
action; and autoplay through a playlist (covered by a unit test).

Bumped versionCode from 22 to 23 and versionName to 0.7.0 for the Phase 7 release.

## Video-only feeds

Home put a card at the top that looked like a video but read "No videos" and
opened to "Feed unavailable". It was a TV playlist tile, most likely a YouTube
Mix (`RD…`): Mixes have no browse page, so opening `VL<id>` failed and showed a
misleading network error. Playlist cards were also always drawn above the
videos, which is why it sat first.

Every feed except Library → Playlists now drops playlist items
(`videoFeedPage` in `InnerTubeAccountSource`). Home and History still hide
Shorts; a page left empty by filtering moves on to the next one, as the Shorts
filter already did. Unit tests cover both cases. On the phone, Home started
with videos and Library → Playlists still listed playlists. The removed card
could not be checked again because Home's recommendations changed after the
reinstall.

## Search: suggestions and a calmer screen

Search had no autocomplete, and its Material search bar looked unlike the rest
of the app. Expanded, it was a grey sheet with black list rows and a divider.
Collapsed, it was a floating pill instead of the top bar used by Home and
Library.

Search now uses the same `Scaffold` and `TopAppBar` as the feeds. The field
sits in the title slot, the list uses the app background, and on the results
page the bar hides on scroll like Home's. Opening Search still starts in the
field. Back closes the field and returns to the results it came from, or
leaves Search if nothing was searched. Each row has an arrow that puts its
text in the field for editing.

Suggestions come from YouTube's autocomplete through NewPipeExtractor's
`suggestionList`, on the same cookie-less extractor client as anonymous
search, so no new dependency or host is involved. Privacy notes:

- What you type is sent to YouTube without the account, 250 ms after you stop
  typing, trimmed and capped at 100 characters. Results are cached for the
  last 50 queries.
- The text a submitted search writes back into the field is not sent again.
  It is sent only when you start editing that query again, and YouTube
  already has it from the search.
- Settings → Search → "Search suggestions" is on by default, because this is
  YouTube itself and not a third party. The setting is stored with search
  history. Clearing history, including on sign-out, keeps the setting.
  Nothing is sent until the saved setting has loaded.

The list under the field shows at most 10 rows: up to 10 recent searches when
the field is empty, or the typed text, up to 3 matching recent searches and
then suggestions. It scrolls when it doesn't fit above the keyboard. At first
it couldn't scroll: the results page's hide-on-scroll top bar behaviour was
installed on the whole screen, and while editing, with no bar attached, it
took every scroll gesture. It now runs only over results.

Unit tests cover merging recent searches with suggestions, cleaning the
suggestions, the debounce, not re-sending a submitted query, and the setting
being off. On the phone I checked suggestions while typing, picking one,
results with the bar hiding on scroll, editing again (suggestions shown),
Back from the field to the results to Home, and no suggestions while the
setting was off.

## Watch history sync and finished-video progress

Videos watched in the app stopped appearing in YouTube History. With a TV
(device-code) session, the player showed "Watch sync unavailable
(ExtractionBroken)". YouTube now answers a TV `player` request with no
signature timestamp as `UNPLAYABLE`, reason "The page needs to be reloaded",
and leaves out `playbackTracking`, so there were no tracking URLs to report
to. A temporary debug log of the response's structure (keys, status and
tracking host and path only, no query strings or credentials) showed this; the
log was removed. Sending the timestamp alone, the Cobalt user agent, or
yt-dlp's pinned client version made no difference. What works is the player
script's timestamp with the TV variant's "001" suffix (yt-dlp's
`FORCE_STS_SUFFIX`): 20795 becomes 20795001.

TV `player` requests now carry `playbackContext.contentPlaybackContext` with
that timestamp (`tvSignatureTimestamp`). NewPipe reads the timestamp from
YouTube's public player script through the cookie-less extractor client, and
caches it, so no credentials, host or allow-list change is involved; the video
ID is the only input. If the timestamp can't be read, the request goes out as
before. Not checked: cookie (WEB) sessions, which use a different client.

Sync failures now say what happened in words instead of an error name, for
example "This video won't appear in your YouTube history (couldn't reach
YouTube). Playback continues."

Finished videos lost their progress bar. A finished video was saved to Room as
0 so it would restart, and that local 0 also replaced YouTube's own "100%".
Room now keeps the real position, clamped to the duration. Starting playback
still turns a near-end position into 0, and the Continue watching shortcut
still gets 0 for a finished video. A local 0 no longer hides progress YouTube
reports, which also repairs rows saved by older builds.

On the phone (TV session): the `player` response included tracking again, two
watched videos appeared at the top of Library → History, no sync warning
appeared, a finished video was saved at its end and showed "100 percent
watched", and reopening it started from the beginning. Progress bars still
update when a list loads, not live while you watch, as before.

Bumped versionCode from 23 to 24 and versionName to 0.7.1.

## Channel pages

Long-press a video and choose Open channel, or tap the creator in video
details. Some cards, especially TV tiles, have a name but no channel ID.
Those keep the old menu. We only use a validated ID from uploader links,
bylines or the current video's engagement details. Names aren't unique.

The profile and Videos tab use NewPipe anonymously even when signed in.
Each navigation entry has its own SearchViewModel so going back keeps the
search results and scroll position. Later pages keep the header and local
watch progress, drop duplicate URLs and keep the cursor on failure for Retry.
The initial spinner needs a different list key from the paging footer.
Otherwise Compose follows it to the bottom as the first uploads arrive.

## Channel shortcuts on video cards and in the player

The 48dp channel button beside the title opens the creator directly. A long
press on a card now offers both Open video and Open channel. Open video uses
the same playback and queue handling as tapping the card.

For cards without a channel ID we use the video ID to look up the uploader
only when asked. This reuses the anonymous playback cache and can fetch
video details from YouTube. It doesn't start the player or report a watch.
Later pages use the ID from the loaded profile.

## Channel artwork

Cards and the player now show the uploader's image in the channel button.
A coloured initial stays visible while the image loads or if it is missing.
Channel uploads can reuse the profile image. For TV cards without artwork,
existing anonymous playback extractions supply avatar URLs in memory for up
to 40 videos. This adds image loads but no extra watch or channel requests.

## Channel transition background

The channel list drew directly over the previous screen while both were
moving. Its full bounds now paint the theme background inside ScreenCard,
including empty space while uploads load. The existing slide, rounded
corners and predictive back gesture still apply to the whole page.

## Preload channel icons with thumbnails

On unmetered Wi-Fi the same two cards ahead and one behind now warm their
48dp channel images through Coil. The queue deduplicates shared icons and
runs at most three speculative image requests at once. It observes the
anonymous uploader cache too, so a newly discovered image can load before
the next scroll.

For tiles without artwork, playback prefetch now includes the next two
videos after visible ones. The list settles for 180 ms instead of 400 ms.
This can send additional video IDs to YouTube anonymously. The existing
two workers, six-video bound and rate-limit pause still apply.

## Start icon and preview work together

Separate timers used to hold a new list's preview requests for 150 ms and
uploader lookups for 180 ms. Both now use the same visible cards and start
immediately on first layout and when scrolling stops. During a fling the
visible set still has to hold for 150 ms.

Coil can queue up to three channel icons alongside three previews on
unmetered Wi-Fi. Previously three slow previews could block every icon.
When a TV tile has no image URL the icon still depends on the anonymous
lookup. As soon as it arrives the image queue updates without restarting
playback extraction or delaying an available preview.

## Resolve channel images independently of playback

A TV Home page on the phone had twelve videos and no channel image URLs.
Even with the pictures in Coil's disk cache, three icons took 2.6–4.5 seconds
to reappear. The corresponding covers took 43–79 ms. Playback extraction was
doing the work of rediscovering the URLs.

For a missing icon we now send the video ID to YouTube's next endpoint
anonymously, asking only for the owner thumbnail and avatar stack. The first
image in a stack belongs to the uploader on a collaborative video. The
request carries no account credentials, doesn't follow redirects, times out
after four seconds and reads at most 32 KiB of JSON. Four requests can run
at once and a 429 pauses lookups for ten minutes. Playback can still supply
an image if the lookup fails. Covers never wait for artwork.

On unmetered Wi-Fi the next five cards can look up missing images. Automatic
feed paging starts four rows earlier to cover that window. The existing
two-ahead, one-behind Coil queue handles the actual images. Playback
prefetch is back to visible videos only. Other connections still load icons
on demand.

A DataStore index holds up to 400 validated public image URLs under SHA-256
hashes of video IDs. A feed restores entries less than a day old before
publishing the cards. Sign-out clears the index and in-memory results, and
a session revision check keeps late results from putting them back.

Temporary timing probes on the phone measured Coil success callbacks on 43
Home cards across four pages. No icon finished more than 8 ms after its
cover in that run. A first encounter with an uncached TV card can still need
an extra network round trip. The probes were removed after measurement.

## Prefer the uploader's title over YouTube translations

The TV feed and the extractor ask for English metadata. On a public Russian
upload, YouTube's English watch response supplied an English title while
oEmbed still had the Russian one. Changing the whole client to Russian would
also translate some English uploads and change the labels used to parse
views and dates.

Cards, Up next, the player, mini player and details now use the public
oEmbed title when available. A lookup sends only a clean watch URL and
format to YouTube with no credentials or redirects. There are at most
three concurrent requests, a four-second timeout and a 16 KiB response
limit. Rate limiting pauses requests for ten minutes. The in-memory cache
holds up to 300 results for an hour and is dropped on sign-out. Unmetered
Wi-Fi also warms titles for the same nearby cards as the covers.

A missing or blocked embed leaves YouTube's existing title in place.
Playback starts without waiting. Notification metadata uses the original
when already resolved at preparation time, as does Continue watching when
saving. DeArrow remains optional. A replacement in a different dominant
writing system is skipped so an English suggestion can't undo a Russian
title. This check can't distinguish two languages that share a script.

Bumped versionCode from 24 to 25 and versionName to 0.8.0 for channel pages
and original titles.

## Recover from missing media streams

On the Pixel, Media3 reported HTTP 404 while opening a bounded media range.
The player showed a connection warning. Retry playback reused the cached
extraction and playback resumed at the saved position. The response didn't
explain why the range was temporarily unavailable.

A media 404 now gets the same single anonymous URL refresh as 403 and 410,
keeping the position and play/pause state. If the refreshed stream also
returns 404, the player says the stream couldn't be found. Rejected URLs
are evicted even on the last attempt so Retry playback can start fresh.
A media 429 shows the rate-limit message and skips the refresh. No new
logging, storage or authenticated requests.

Bumped versionCode to 27 and versionName to 0.8.2. The manual retry was
verified on 0.7.1. The new automatic recovery path has not been exercised
on a device.

## Keep segment marks on the sliding time bar

Media3 hides its controls in two steps. The buttons fade first while the time
bar slides down, then the bar stays alone at the bottom for about two seconds.
The slide is a view translation, which triggers no layout callback, so the
SponsorBlock marks and the chapter label stayed where the bar had been.

The marks are now a drawable in the time bar's own view overlay instead of a
Compose layer above the player. They move, appear and disappear with the bar
by construction, and redraw when it does, so their per-frame scrubber tracking
is gone. A first attempt that only copied the bar's translation still faded the
marks out after Media3 had removed the bar at once. The chapter label is still
Compose and follows the bar's translation while the controls show. No privacy
change.

## Resolve playback only on a tap

"YouTube returned an unreadable response" appeared now and then on the phone.
On an emulator the same message turned out to be YouTube's "Sign in to confirm
you're not a bot". NewPipe reports that as a parsing error, so it was shown as
a broken extractor. It now maps to the rate-limit message, which asks to try
again later. The phone's own errors were not captured, so the match is likely
rather than proven.

On unmetered Wi-Fi up to six visible videos used to be resolved ahead of a tap.
Each costs five or six anonymous requests, about half the wait being the
related-videos page. The dwell had also drifted from 400 ms to 0–150 ms, so
browsing alone could send many requests. YouTube publishes no safe limit, and
stability matters more than the initial wait, so playback prefetch is gone.
Details are requested when a video is opened, cast or played next, or when a
channel is opened from a tile without a channel ID. On a Mac's connection that
took 1.4–1.9 seconds after the first video.

Results are still shared for an hour, so reopening a video sends nothing new.
A failure is dropped as soon as it arrives and is never retried by itself.
Titles, thumbnails and channel images still load slightly ahead on unmetered
Wi-Fi. Privacy: videos that are only scrolled past no longer have their
playback details requested. This lowers the number of anonymous requests; it
can't guarantee that YouTube never asks for verification.

## Update checks

Releases are published on GitHub, but the app never said when there was a new
one. Settings now has an Updates section: a manual check, an optional daily
check and, when a newer release exists, a row that opens the release page. The
update itself is still downloaded and installed by hand. Downloading
and installing inside the app would need two install permissions and is left out
for now.

The daily check is off by default and runs when the app comes to the foreground,
so there is no background work and no new permission or dependency. It announces
each version once in a snackbar; Settings keeps offering it until it is
installed. Only a successful check counts towards the day, so an offline start
tries again next time.

`AppUpdates` reads `api.github.com/repos/Nick-Kononov/quietube/releases/latest`
through `ThirdPartyHttp`: no cookies, no redirects, a call timeout and a capped
body. GitHub receives the IP address and OkHttp's default user agent, not the
installed version. Drafts, prereleases and unexpected tags are ignored. The page
the app opens is a constant, never an address from the response. If the
repository is ever renamed, GitHub answers with a redirect and checks fail until
the constant is updated.

Versions compare by number, so 0.5.10 follows 0.5.9. An installed beta such as
0.8.3-beta.1 is offered 0.8.3; betas themselves are never offered. The preference,
the last check time and the version found are kept in their own DataStore. They
say nothing about the account, so sign-out leaves them.

Checked on an Android 16 emulator: a live check, an offline check, the snackbar
and its link, the Settings row and 2× text. No newer release existed, so the
"available" state used a version written into the app's preferences by hand. Not
checked on a phone or on older Android versions.

## Suggest another network when YouTube limits requests

On the phone, YouTube's bot check went away after switching to mobile data or a
VPN, so the block follows the network address at least in part. The rate-limit
message now says so and suggests switching networks as well as waiting. The app
never changes networks or retries by itself. No privacy change.

## Google sign-in in the app's WebView

Google refused the in-app sign-in after the email step ("This browser or app
may not be secure"). The WebView claimed to be desktop Linux Chrome while
running on a phone. Other open-source clients with a working in-app sign-in
(Metrolist, InnerTune) keep WebView's own user agent, and Grayjay fixed the same
refusal by updating its user agent, so the override is gone. API requests
still use the desktop user agent.

Sign-in now returns through YouTube's own sign-in handler, as those clients do.
The WebView may also visit regional Google account hosts such as
`accounts.google.co.uk`, which some accounts are redirected through; everything
else stays blocked. The authenticated OkHttp allow-list is unchanged. Client
hints and page scripts are not altered to hide the WebView, so Google can still
refuse it.

The owner confirmed that Google sign-in works with this build on 2026-12-31.
Not checked: accounts redirected through a regional host.

## Cookie file import removed

With in-app Google sign-in working again, importing a cookies.txt file is gone:
the Account action, the file picker and the Netscape parser. Sign-in is now
Google in the WebView, with device-code sign-in as the fallback. Sessions that
were imported earlier use the same encrypted storage and keep working. Earlier
sections that mention the import describe older versions.

The login screen no longer has a Close button and status text above the page;
Back closes it. A session that can't be verified or saved shows a toast, and
returning without signing in suggests device-code sign-in on the Account
screen. No privacy change.

Checked on an Android 16 emulator: the Account screen, the full-screen Google
page and Back. The owner confirmed a complete sign-in after this removal. Not
checked: a session imported by an older version.

## Start playback after one request and preload again

Starting a video sometimes took six to ten seconds. Two separate waits caused it.

The extractor sends five requests per video, one after another (six for the
first), and playback waited for all of them. Only one, the player answer,
contains the streams. `ExtractorDownloader` now lets a playback extraction send
just that one. The web client's optional metadata is skipped, and the
related-videos page is requested once the first frames are showing, by replaying
the player answer into a second extraction. Related videos, chapters, likes, the
date, the uploader's image and the full description appear a moment later. If
that request fails the video keeps playing and Related offers a reload. The date
now comes from the related-videos page and can differ by a day from before.

The longer wait was YouTube refusing the media itself. YouTube is running an
experiment on guest identities: in it, any request beyond about the first
megabyte of a separate video or audio track gets a 403, for almost every video.
From a Mac, about half of the new guests were affected, whichever requests were
sent. Media3 repeated the refused request for about six seconds before the app
extracted new URLs. A 403 or 410 on such a track is now final at once, and the
player switches to the HLS version from the same player answer, which affected
guests may read in full. No new guest or player request is needed, and later
videos start with HLS right away until the guest identity is renewed. Casting
straight to a TV needs the separate tracks, so it checks that they can be read
first and tries as a new guest up to twice.

The guest identity that YouTube hands out used to be requested twice per video.
One is now kept for up to six hours, in memory only. It is dropped on sign-out,
after a bot check and when both kinds of stream are refused. Privacy: videos
opened within those hours can be linked to one another by YouTube as the same
guest, as in a browser without an account. They were already linkable by IP
address. Nothing about the account is attached to it.

With one request per video, preloading is back. On unmetered Wi-Fi the first
three videos on screen get their streams, one at a time, once the list has
rested for half a second. It stops at 100 videos an hour. A 429 or a bot check
pauses preloading together with title and channel-image lookups for ten minutes;
taps still go through. YouTube's "try again later" answer now counts as rate
limiting instead of a missing video. Privacy: videos that stay on screen have
their playback details requested again, without the account. This makes the bot
check less likely but can't rule it out.
