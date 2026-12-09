# Release guide

## Prepare

Update `versionName` and increment `versionCode` in [app/build.gradle.kts](app/build.gradle.kts). Add a dated entry to the [changelog](CHANGELOG.md) and commit both changes.

## Build and sign

Run the commands from the repository root with JDK 17 and Android SDK Platform 36 installed. Add the SDK Build Tools and Platform Tools directories to your `PATH`. Reuse the original `~/.android/debug.keystore` for every release and keep a secure backup. If you restore it to another path, set `RELEASE_KEYSTORE` to that path.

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

## Verify and publish

1. Check that `Signer #1 certificate SHA-256 digest` matches `be32279038b0d5dfe5599a7b519c2f2ec2168287523b10246a6b02195b2d370e`.
2. In the same terminal, run `adb install -r "$apk"` on a connected device or emulator. For an upgrade, confirm the existing queue survives. Import a track, start playback and set the timer to one minute. Confirm playback pauses at expiry.
3. Push the tested commit to `main`. After CI passes for that commit, tag it with `v` followed by the APK version and push the tag.
4. Create a GitHub Release for that tag. Attach `app/build/outputs/apk/release/AudioPlayer-<version>.apk` and use the matching changelog entry as the release notes.
