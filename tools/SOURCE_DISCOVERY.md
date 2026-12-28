# Measuring source discovery on Android TV

The [instrumentation test](../app/src/androidTest/java/com/nuvio/tv/SourceDiscoveryBenchmark.kt) runs the app's stream repository, automatic source selection and service resolver, then sends a silent AVC file to Media3. An Android decoder must render a frame to an image surface. [Fixture providers](../app/src/androidTest/java/com/nuvio/tv/SourceDiscoveryFixture.kt) control the response order and count each request. The test uses synthetic service responses and a local byte source.

## What each measurement covers

All times are elapsed milliseconds from the start of collecting the search or retry. `first_selectable_ms` marks the first candidate the selector accepts. `resolution_ms` marks a successful, authorized link. `first_frame_ms` comes from the renderer callback. `search_complete_ms` records when the search flow finishes. A negative value means the event did not occur.

| Case | What the test does | What to check |
| --- | --- | --- |
| Fresh | Starts a new search with four providers. | A candidate can arrive before the final response. |
| Warm | Reopens that completed search and starts a new decoder. | No new provider calls. Inspect resolver reuse separately. |
| Recovery | Two providers returned a source each, one had no matches and one returned HTTP 503. The failed provider now succeeds. | Both original sources remain available throughout selective retry. Only the failed provider receives a second request. |
| Controls | Runs searches with no matches, ineligible results or service errors. | Each case reports its own outcome without launching playback. |

On recovery, an existing candidate can be selectable immediately. Use `first_recovered_ms` to time the return of the failed provider. The resolver and decoder deliberately use that new result. This measures recovery time without asking an actual viewer to change streams.

The harness records one initial selection for each playable search. Recovery adds one selection when the failed provider returns. After that choice, the harness keeps collecting results to check for late errors, missing rows and duplicates without ranking again. Negative controls make no selections.

Movie, episode and anime cases use fixed inputs. Anime exercises an episode request with a synthetic IMDb identifier. The fixture initializes the guest's media server configuration before timing a search. It delays the four stream responses by 60, 180, 120 and 240 ms and delays a new resolver response by 30 ms. Native anime mapping, live provider latency, navigation, visible menu drawing and TV display latency are outside these measurements.

## Android TV comparison for 0.1.13 development

The comparison used the [0.1.12 source](https://github.com/dintalframe/Syclop/tree/v0.1.12) and the development branch on one Android 14 TV emulator (API 34, ARM64, 1280 × 720). Both builds used the same local debug settings, test code and silent clip. The builds ran in the order `ABBA` then `BAAB`, with A for 0.1.12 and B for the candidate. Each run had 2 warmups and 20 measured repetitions per case. Both builds used the same selection counts, with one initial choice per playable search and one additional choice per recovery.

**Retry stream requests fell 75%** in the four-provider scenario. Across 240 recoveries per build, 0.1.12 made 960 stream requests and 240 metadata requests. The candidate made 240 stream requests, all to the failed provider, and no metadata requests. Both earlier sources stayed available in all 240 candidate retries. A separate change skips metadata requests for add-ons that advertise only streams.

Timings show the median / 95th percentile in milliseconds from the start of search or retry. Each row pools 240 movie, episode and anime samples. On retry, 0.1.12 waits for the first provider to respond again. The candidate can select a retained source. In both builds the benchmark waits for the failed provider to return before resolving and playing its source.

| Search | Build | First selectable | Recovered source | Authorized link | First frame | Search complete |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Fresh | 0.1.12 | 101.0 / 127.2 | — | 167.8 / 216.9 | 233.6 / 334.3 | 306.3 / 403.5 |
| Fresh | Candidate | 94.5 / 119.7 | — | 159.5 / 229.0 | 224.9 / 358.0 | 300.5 / 386.1 |
| Warm | 0.1.12 | 34.5 / 55.8 | — | 70.6 / 115.6 | 114.5 / 174.1 | 61.5 / 100.2 |
| Warm | Candidate | 29.1 / 52.5 | — | 64.2 / 139.4 | 108.0 / 204.4 | 55.8 / 113.7 |
| Recovery | 0.1.12 | 102.5 / 124.1 | 284.2 / 325.3 | 361.5 / 436.6 | 407.9 / 524.1 | 319.0 / 387.9 |
| Recovery | Candidate | 28.9 / 47.1 | 292.3 / 310.7 | 375.2 / 442.5 | 419.3 / 529.8 | 332.2 / 376.0 |

During a retry the median time to a usable choice fell from 102.5 to 28.9 ms. The newly recovered source took slightly longer to start, with a median first frame of 419.3 ms compared with 407.9 ms. Fresh and warm searches had lower median first-frame times, but their 95th percentiles rose by 23.7 ms and 30.3 ms respectively. Further playback tuning should examine these slower starts.

All 1,440 searches with a playable source resolved a link and rendered video. None produced duplicate rows. All 480 negative controls reported the expected outcome without attempting playback. Warm searches made no new provider requests in either build. The slowest provider still has a fixed 240 ms delay. The measurements describe this controlled workload only.

## Repeat a run

Use a dedicated account-free ARM64 Android TV emulator with a primary guest profile, the [local build tools](../SYCLOP_BUILD.md) and FFmpeg with libx264. The app and public release share an application ID. Keep this setup on a disposable emulator. Use the same local signing identity for both builds. Leave optional service registrations unset and complete guest onboarding before measuring.

1. Run `./build-syclop.sh --ui-tests` from your checkout. Copy the ARM64 debug APK and test APK from `../dist/development` to a separate folder for each revision. The next build can overwrite that output directory.
2. For the comparison build, use a clean checkout of `v0.1.12`. Copy only `SourceDiscoveryBenchmark.kt` and `SourceDiscoveryFixture.kt` into its matching `app/src/androidTest/java/com/nuvio/tv/` directory. Build the same variant with matching settings. This leaves the baseline's app code untouched.
3. Generate one silent clip and use exactly the same bytes for every run.

```sh
ffmpeg -nostdin -loglevel error -f lavfi -i "testsrc2=size=640x360:rate=24:duration=4" \
  -an -pix_fmt yuv420p -c:v libx264 -threads 1 -preset veryfast -profile:v baseline \
  -level 3.0 -g 24 -crf 23 -movflags +faststart -map_metadata -1 fixture.mp4
```

Set `ANDROID_SERIAL` to the dedicated emulator from `adb devices`. Set `APKS` to the folder with the two matching APKs. Choose a fresh output file for every invocation. Use `revision=baseline` with `retry=full` for 0.1.12. The benchmark verifies the selected build supports the requested mode.

```sh
set -eu
case "${ANDROID_SERIAL:?Choose a dedicated Android TV emulator}" in emulator-*) ;; *) exit 1 ;; esac
export ANDROID_SERIAL
adb shell pm has-feature android.software.leanback_only | grep -q true
[ "$(adb shell getprop ro.product.cpu.abi)" = arm64-v8a ]
[ "$(adb shell getprop ro.kernel.qemu)" = 1 ] || [ "$(adb shell getprop ro.boot.qemu)" = 1 ] || exit 1
adb install -r -t "$APKS/syclop-arm64-debug.apk"
adb install -r -t "$APKS/syclop-ui-tests.apk"
adb shell run-as com.dintal.syclop mkdir -p cache/source-discovery-fixture
adb shell -T 'run-as com.dintal.syclop sh -c "cat > cache/source-discovery-fixture/fixture.mp4"' < fixture.mp4
sha=$(shasum -a 256 fixture.mp4 | cut -d' ' -f1)
revision=candidate
retry=selective
result=/sdcard/Android/data/com.dintal.syclop/files/source-discovery-benchmark/results.jsonl
adb shell rm -f "$result"
adb shell am instrument -w -r \
  -e class com.nuvio.tv.SourceDiscoveryBenchmark \
  -e source_discovery_benchmark 1 \
  -e source_discovery_revision "$revision" -e source_discovery_retry "$retry" \
  -e source_discovery_media_sha256 "$sha" \
  -e source_discovery_warmups 2 -e source_discovery_repeats 20 \
  com.dintal.syclop.test/androidx.test.runner.AndroidJUnitRunner
adb pull "$result" "$revision-1.jsonl"
```

Check that the runner reports one passing test. Alternate builds in the order baseline, candidate, candidate, baseline. Change the output suffix to `-2.jsonl` for the second run of each build. Keep the host idle and use the same emulator, clip, controls and iteration counts. Retain failures alongside successful timings. The report includes fixture labels, timing and counts. To repeat the full eight-run comparison, also run candidate, baseline, baseline, candidate with the suffixes `-3.jsonl` and `-4.jsonl`. Pass all eight paths to the report utility. Avoid posting raw device logs or app data.

## Compare the runs

Use Python 3.9 or newer. Both builds need the same schema 2 test files. Files from the earlier harness include extra selection work and cannot be pooled with this version. The [report utility](source_discovery_report.py) checks completeness, expected provider calls, source retention, decoder output and control outcomes before it calculates timing statistics.

```sh
python3 tools/source_discovery_report.py baseline-1.jsonl candidate-1.jsonl \
  candidate-2.jsonl baseline-2.jsonl > comparison.json
python3 -m unittest tools/test_source_discovery_report.py
```

Inspect `valid` first. Exit code 2 means the input cannot support a comparison. If a measured run failed, `observed_failures_by_input` summarizes recognized failure stages without quoting provider messages. Correct the reported error before drawing conclusions.

- The `groups` array separates movie, episode and anime. `aggregate_across_fixtures` pools observations for each phase.
- Each timing has a sample count, median and nearest-rank 95th percentile. Warmups are excluded.
- Use `selection_calls` to compare the number of first-result and recovered-result selections. Check `calls.streams_by_provider` to confirm which requests the retry avoided.

## Check timeouts and rate limits

The [repository checks](../app/src/androidTest/java/com/nuvio/tv/SourceDiscoveryRetryAndroidTest.kt) run separately from the timed 503 case. Use the candidate APKs on the same guest. These tests need no media.

```sh
adb shell am instrument -w -r \
  -e class com.nuvio.tv.SourceDiscoveryRetryAndroidTest \
  -e source_discovery_recovery_fixture 1 \
  com.dintal.syclop.test/androidx.test.runner.AndroidJUnitRunner
```

Check for two passes and inspect `timeout.json` and `cooldown.json` under `source-discovery-recovery-fixture` in the guest's app-specific external files directory.

- The fourth provider throws a socket timeout. Its retry should receive the only new call. Both earlier sources must remain selectable.
- The fourth provider returns HTTP 429 with a 60-second cooldown. Repeated retries and two full refreshes must send no requests to that provider during the cooldown. Both full refreshes should reach the other three providers.

## Check the remote and the playing video

With the candidate app and its matching test APK installed on the same guest, run the [three source menu fixtures](../app/src/androidTest/java/com/nuvio/tv/ui/screens/stream/SelectiveProviderRetryTvTest.kt).

```sh
adb shell am instrument -w -r \
  -e class com.nuvio.tv.ui.screens.stream.SelectiveProviderRetryTvTest \
  com.dintal.syclop.test/androidx.test.runner.AndroidJUnitRunner
```

Pressing Up from the first row should reach **Retry failed providers** after the search finishes. While the provider is busy, pressing OK again should do nothing. If more sources arrive above the original row, OK should still select that row. Check the fresh `selective-*.png` screenshots in the guest's app-specific external files directory. See the [Android TV bench guide](ANDROID_BENCH.md) for the other D-pad checks.

The separate [playback controller test](../app/src/androidTest/java/com/nuvio/tv/ui/screens/player/OwnedPlaybackControllerAndroidTest.kt) has an opt-in `-e owned_playback_provider_retry 1` mode. It uses the existing pinned 130-second playback fixture, `owned_playback_fixture=1` and the matching `owned_playback_fixture_sha256`. The short silent benchmark clip cannot satisfy that check. Inspect `providerRetryPhase` in `owned-playback-fixture/result.json`. The same player, media item and progress record should remain active while audio and video advance. A second source should appear without another resolution, stream switch or position discontinuity.
