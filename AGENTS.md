# Audio Player development

Use English for app text and repository documentation.

## Where to make changes

- `MainActivity.kt` and `app/src/main/res/` define the single-screen UI. The activity sends playback actions to the service through a Media3 controller.
- `PlaybackService.kt` owns playback, queue changes and the sleep timer. `Library.kt` handles file imports and local storage. `MetadataPlayer.kt` supplies the track details shared by the card and system media controls.

## Verify changes

From the repository root, use JDK 17 and Android SDK Platform 36 to run the same checks as CI:

```sh
./gradlew --no-daemon :app:assembleDebug :app:lintDebug
```

For queue UI changes, check the empty queue, add a track, then remove the last track. For playback or timer changes, check pause, resume and expiry. Pausing audio keeps the countdown running.

See [product requirements](requirements.md) for expected behavior and the [release guide](RELEASE.md) for publishing.
