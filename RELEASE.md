# Release guide

## Prepare

1. Set `versionName` in [app/build.gradle.kts](app/build.gradle.kts). Use a higher `versionCode` than the previous release. The first release is `0.1.0` with code `1`.
2. Replace `(unreleased)` in the [changelog](CHANGELOG.md) with the release date. Commit the version and release notes together.

## Create the signing key once

Create a private keystore outside the repository using JDK 17. Enter the password when prompted.

```sh
mkdir -p -m 700 "$HOME/.android/keystores"
keytool -genkeypair -storetype PKCS12 \
  -keystore "$HOME/.android/keystores/audio-player.p12" \
  -alias audio-player -keyalg RSA -keysize 3072 -validity 10000
```

Keep an encrypted backup of the keystore and save its password in a password manager. Use the same key for every update.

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
apksigner sign --ks "${RELEASE_KEYSTORE:-$HOME/.android/keystores/audio-player.p12}" --ks-key-alias audio-player \
  --out "$apk" "$out/aligned.apk"
apksigner verify --verbose --print-certs "$apk"
```

Install the signed APK on a device and check file import, playback and timer expiry.

## Publish

Tag the tested commit as `vX.Y.Z` and push the commit and tag. Create a GitHub Release for that tag, copy its notes from the changelog, and attach the signed `AudioPlayer-X.Y.Z.apk`.
