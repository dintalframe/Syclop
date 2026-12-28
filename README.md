<div align="center">
  <img src="docs/assets/syclop-primary-head.png" alt="Syclop mascot" width="96" height="96" />
  <h1>Syclop</h1>
  <p><strong>Your media. Made for TV.</strong></p>
  <p>Syclop is an Android TV media player for your own library and connected services.</p>
  <p>
    <a href="https://github.com/dintalframe/Syclop/releases/latest"><strong>Download the latest release</strong></a> ·
    <a href="https://github.com/dintalframe/Syclop/releases">Release notes</a> ·
    <a href="https://dintalframe.github.io/Syclop/">Website</a>
  </p>
</div>

![Syclop Home showing details for the selected movie beside rows of movies and series](assets/screenshots/home.png)

## Install on Android TV

You need **Android 7.0 or later** and a media source you’re authorized to use. Syclop does not include movies, shows, or subscriptions.

| Download | When to use it |
| --- | --- |
| [**Universal APK**](https://github.com/dintalframe/Syclop/releases/latest/download/syclop-release.apk) | Choose this if you’re unsure. It supports ARM64, 32-bit ARM, x86, and x86-64. |
| [**ARM64 APK**](https://github.com/dintalframe/Syclop/releases/latest/download/syclop-arm64-release.apk) | Choose the smaller build if your TV runs 64-bit Android on ARM (`arm64-v8a`). |

Open the signed APK on your TV and follow Android’s installation prompts. To verify the download, compare its SHA-256 hash with the [published checksums](https://github.com/dintalframe/Syclop/releases/latest/download/SHA256SUMS).

**Already have Syclop?** Select **Update now** when the prompt appears on Home. To check manually, go to **Settings → App → About and updates → Check for updates**. Confirm the update in Android. Your profiles and library stay in place.

## Connect your library

1. On first launch, choose **Essential** for a simpler setup or **Advanced** for more control over playback and discovery.
2. Open **Settings → Sources & Accounts → Add-ons and media servers**.
3. Select **Media servers** for Jellyfin or Emby. For a compatible add-on, select **Addons**. Some services require a separate account.
4. Pick a movie or episode on Home. If the title shows **Set up playback**, use it to open Addons, then press **Back** to return to your selection.

<details>
<summary>View the Sources &amp; Accounts menu</summary>

![Settings with Sources and Accounts selected and Add-ons and media servers in focus](assets/screenshots/sources-and-accounts.png)

Under **Sources & Accounts**, use **Debrid services** for a supported provider or **Connected accounts** for Trakt, Simkl, MDBList, and MyAnimeList. Sync options vary by service.

</details>

## Playback and profiles

- Select a title in **Continue Watching** on Home to resume it, or choose **Start from beginning** on its details page.
- To switch streams, open **Sources** in the player. The current source is marked **Playing**.
- If a provider times out, press **Up** from the first result. Choose **Retry failed providers** when available to keep browsing your results, or **Refresh all** to start a new search.
- For a shared TV, create a profile for each viewer under **Settings → App → Profiles**. Each profile keeps its own library and watch progress. See [local backups](LOCAL_BACKUPS.md) before moving to another device.

## Support and development

[Report a bug](https://github.com/dintalframe/Syclop/issues/new?template=bug_report.yml) with your device model, Android version, Syclop version, and steps to reproduce it. Remove tokens, account details, private server addresses, and playback URLs from logs and screenshots.

[Set up JDK 17 and the Android SDK](SYCLOP_BUILD.md#standalone-clone) before building locally. The following commands run selected tests and build a debug APK.

```sh
git clone --branch syclop https://github.com/dintalframe/Syclop.git
cd Syclop
./build-syclop.sh --test
```

Read the [contributing guide](CONTRIBUTING.md) before opening a pull request. For integration work, see [service registration](SYCLOP_APP_REGISTRATION.md), [source discovery and sync](SYCLOP_SOURCE_SYNC.md), the [Android TV discovery benchmark](tools/SOURCE_DISCOVERY.md), and the [project audit](SYCLOP_FEATURE_AUDIT.md).

## Credits and licensing

Syclop is an independent fork of [NuvioTV](https://github.com/NuvioMedia/NuvioTV). The app code is licensed under [GNU GPLv3](LICENSE). Upstream copyright notices and third-party licenses are preserved.

[Native sources](SYCLOP_NATIVE_SOURCES.md) · [Bundled libraries](SYCLOP_BUILD.md#bundled-native-binaries-and-source-limits) · [Decoder notice](ffmpeg-decoder-downmix/NOTICE.md) · [Artwork credits](SYCLOP_ARTWORK.md)
