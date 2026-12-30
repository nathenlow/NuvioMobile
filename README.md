<div align="center">

  <img src="https://nuvio.tv/assets/nuvio-app-logo-wordmark.webp" alt="Nuvio" width="320" />

  <p>
    A fork of Nuvio for Android, iPhone and iPad, built around downloads.
    <br />
    Bring your own sources. Take whole seasons with you, choose how streams are picked, and control the player your way.
  </p>

  [Download](https://github.com/nathenlow/NuvioMobile/releases/latest) · [What's different](#whats-different-from-the-original) · [Original Nuvio](https://github.com/NuvioMedia/NuvioMobile) · [Support Nuvio](https://nuvio.tv/support)

</div>

This is an unofficial fork of [NuvioMedia/NuvioMobile](https://github.com/NuvioMedia/NuvioMobile). It is not affiliated with the Nuvio team. It is based on version 1.1.0-beta.12 of the original, with the changes below.

## What's different from the original

| | Original Nuvio | This fork |
|---|---|---|
| **Downloading a show** | One stream at a time | A season, a whole series or the episodes you tick |
| **Choosing the stream** | You pick each one | Download profiles pick for you, with your own rules |
| **Download order** | – | Queue with a limit, move to top and drag to reorder |
| **Where downloads go** | The device | The device, a USB drive (Android and iOS) or an SD card (Android) |
| **Watching offline** | Downloads page | Also a Downloaded view in the Library, with show pages that work offline |
| **Stream for auto-play** | First stream, or a text pattern | Also a profile, for example to skip 4K |
| **Watch history** | – | History view in the Library |
| **Keyboard, remote and gamepad** | Space and the arrow keys | 19 actions you can put on any key, with a profile per device |
| **Subtitle delay** | Up to 1 minute | Up to 24 hours, faster the longer you hold |
| **Oldest iOS version** | iOS 16.1 | iOS 15 |

### Downloads

- **Bulk downloads:** download a season, a series, the unwatched episodes or only the ones you tick. Movies have a Download button too.
- **Queue:** choose how many downloads run at once (1 to 10), move an episode or series to the top, or cancel everything for one series.
- **Switch stream:** an unfinished or failed download can move to another stream. A finished file under 1 MB is rejected, as it is not a real video.
- **One notification on Android:** it covers the whole queue, instead of one per download.
- **Downloaded streams come first:** a saved file is listed at the top of the stream list, on the details page and in the player, and plays from the device.
- **Subtitle Auto Sync** works on downloaded files too.
- **Clean up:** delete only the watched episodes of a series, or check the download list against the files on the device.

### Storage

- **Choose where downloads are saved** in Settings > Advanced > Download storage, or for one batch on the download page.
- **Move downloads** between the device and a drive, one episode, a series or everything, while you keep using the app.
- **Use a drive on several devices:** the titles on it show up on any device with this fork while the drive is plugged in.
- **Not enough space?** Split the downloads across storage, download what fits, pick smaller files or delete watched episodes.
- **Storage taken out:** on Android its downloads wait until it is back, and the others carry on.

### Download and auto-play profiles

- **Rules and exclusions** on cached state, source, addon, resolution, size, quality, codec, HDR, bit depth, audio format, audio language, embedded subtitles, edition or any text.
- **Stream format markers** teach the app what the symbols in an AIOStreams template mean, such as the one for an uncached stream.
- **Share a profile** as text or a QR code. The other phone asks before importing it.
- **Auto-play profile:** the same rules can pick the stream when a video plays by itself, under Settings > Advanced.

### Player

- **Custom shortcuts** for keyboards, remotes and gamepads, in Settings > Playback > Keyboard shortcuts. A shortcut can be a tap, a hold or a combination, such as `Hold B`, `L1 + A` or `Shift + N`.
- **Shortcut profiles:** a universal one for every device, and others for specific devices, such as a Bluetooth gamepad. One device can have several profiles and switch between them with a key.
- **Capture sync for subtitles:** see every subtitle line and move through them by time, so subtitles that are minutes off can still be matched.
- **Addon headings** stay visible in the stream list, also when you filter to one addon.

### Library, addons and settings

- **History** shows everything you watched, with sorting and filters. You can also remove titles from it.
- **Labelled buttons** on the details page: Library, Watched, Download, Shuffle and Sources.
- **Reload addons for all profiles** in one go, under Content & Discovery > Addons.
- **Addon links ask first** before anything is installed.
- **Posters stay current:** saved images are checked again after a week, and you can clear the image cache yourself.

The fork also has its own fixes for downloads, sync and playback. They are listed in the [release notes](https://github.com/nathenlow/NuvioMobile/releases).

New texts in this fork are mostly in English.

## Install

### Android

Download the APK from the [latest release](https://github.com/nathenlow/NuvioMobile/releases/latest). Most phones need the `arm64-v8a` file. The app tells you when a new version of this fork is out.

If you have the original Nuvio, uninstall it first. Both use the same app ID but are signed with different keys, so Android can't install one over the other. Uninstalling deletes the downloads and settings on the device. Settings you synced to a Nuvio account come back when you sign in.

### iPhone and iPad

1. Install [AltStore](https://altstore.io) or [SideStore](https://sidestore.io).
2. In its Sources section, add this address:

   ```text
   https://raw.githubusercontent.com/nathenlow/NuvioMobile/cmp-rewrite/store.json
   ```

3. Install Nuvio from that source.

The IPA is unsigned, so AltStore or SideStore signs it with your own Apple ID. To get pre-releases as well, use [the beta source](https://raw.githubusercontent.com/nathenlow/NuvioMobile/cmp-rewrite/store-beta.json) instead.

## Build from source

The app is built with Kotlin Multiplatform and Compose Multiplatform.

```bash
git clone https://github.com/nathenlow/NuvioMobile.git
cd NuvioMobile
```

### Android

Needs Android Studio and the Android SDK.

```bash
./gradlew :androidApp:assembleFullDebug
```

### iOS

Needs macOS and Xcode.

```bash
env NUVIO_IOS_DISTRIBUTION=full xcodebuild \
  -project iosApp/iosApp.xcodeproj \
  -scheme iosApp \
  -configuration Debug \
  -sdk iphonesimulator \
  -derivedDataPath build/ios-derived-full-simulator \
  CODE_SIGNING_ALLOWED=NO \
  build
```

## Credits and license

Nuvio is made by the [Nuvio team](https://github.com/NuvioMedia) and its contributors. If you like the app, please [support them](https://nuvio.tv/support).

Licensed under the [GNU General Public License v3.0](./LICENSE).
