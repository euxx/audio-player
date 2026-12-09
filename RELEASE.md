# Release guide

## Prepare

1. Set `versionName` in [app/build.gradle.kts](app/build.gradle.kts). Use a higher `versionCode` than the previous release. The first release is `0.1.0` with code `1`.
2. Replace `(unreleased)` in the [changelog](CHANGELOG.md) with the release date. Commit the version and release notes together.

## Signing key

Debug and release builds use the same local key. Back up the original `~/.android/debug.keystore` securely and reuse it for every update. A regenerated debug keystore has a different certificate.

Expected signer SHA-256: `BE:32:27:90:38:B0:D5:DF:E5:59:9A:7B:51:9C:2F:2E:C2:16:82:87:52:3B:10:24:6A:6B:02:19:5B:2D:37:0E`.

## Build and sign

Run these commands from the repository root with JDK 17, Android SDK Platform 36 and Android SDK Build Tools on your `PATH`. The output filename uses the version embedded in the APK.

```sh
set -eu
./gradlew :app:lintDebug :app:assembleRelease

out=app/build/outputs/apk/release
unsigned="$out/app-release-unsigned.apk"
version=$(aapt dump badging "$unsigned" | sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p")
: "${version:?Missing versionName in release APK}"
apk="$out/AudioPlayer-$version.apk"
zipalign -f 4 "$unsigned" "$out/aligned.apk"
apksigner sign --ks "${RELEASE_KEYSTORE:-$HOME/.android/debug.keystore}" --ks-key-alias androiddebugkey \
  --out "$apk" "$out/aligned.apk"
apksigner verify --verbose --print-certs "$apk"
```

Install the signed APK on a device and check file import, playback and timer expiry.

## Publish

Tag the tested commit as `vX.Y.Z` and push the commit and tag. Create a GitHub Release for that tag, copy its notes from the changelog, and attach the signed `AudioPlayer-X.Y.Z.apk`.
