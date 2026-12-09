# Audio Player for Android

A local audio player with background playback and a sleep timer. It supports Android 10+ and targets API 36.

## Resume and playback

| Action | Behavior |
| --- | --- |
| Open from the launcher after closing the task | Resume the saved track and position with a fresh timer. |
| Return to an existing task from the launcher | Preserve playback or pause. If the timer stopped playback, resume with a fresh timer. |
| Return from Recents or the notification | Preserve playback state and the timer deadline. |
| Disconnect active headphones | Pause and save the position. Reconnecting alone leaves playback paused. |

Tap a track to play it from the beginning. Use the center button to pause or resume and drag the progress bar to seek. Playback continues with the screen locked.

## Queue

- Tap **+** beside **Queue** to add a file or folder. Append files in the selected folder in filename order, skipping subfolders. Allow duplicates. Start playing the first import unless paused by a headphone disconnect.
- Cycle through **Repeat all → Repeat one → Shuffle**. Repeat all is the default. Shuffle keeps the queue in display order. On playback errors, skip tracks in playback order. If all fail, stop playback, clear the timer and show a message.
- Swipe left or right and release at 64dp or farther to remove an entry. Drag back below 64dp to cancel. Keep the original file. Removing the current track advances playback selection. An empty queue stops playback and clears the timer.
- Keep keyboard selection visible above the card and offer removal confirmation for keyboard and accessibility users. Queue editing is available only in the app.

## Sleep timer

The default is **30 minutes**. Tap the clock or countdown, enter whole minutes greater than zero and tap **Set**. Restart an active countdown immediately. Otherwise, apply the duration when playback starts. Back or a tap outside cancels the edit.

The countdown continues through pauses, seeking, track changes and device sleep. At expiry, pause at the current position and keep the clock and **00:00** visible. Restore the deadline across process restarts on the same boot. After a reboot, use the saved duration for the next session.

## Interface and storage

With an empty queue, keep the card visible with the waveform cover and **No audio yet**. Center an **Add audio** button in the space between the queue header and card. Dim and disable playback, repeat, and seeking. Keep theme selection and timer setup available, with the countdown at **00:00**.

- Show the number, filename without its audio extension and duration on one row. Use 14sp titles, 12sp secondary text and an ellipsis for overflow. Highlight the current track. During playback, replace its number with three audio bars.
- Float the card over the queue. Prefer the embedded title, artist and cover. Use the filename and waveform cover as fallbacks and hide a missing artist. The card, notification and lock screen share metadata. Scroll long 16sp card titles during playback. Disable scrolling and bar animation when system animations are off.
- Keep play centered and the countdown right-aligned. Move the countdown to a separate line on narrow screens when needed. Cycle themes through **System → Light → Dark**, defaulting to System. [Launcher artwork](design/launcher-icon.svg)
- Persist queue order, file permissions, track, position, pause reason, playback mode, theme and timer settings across launches and same-signature updates. Release unused file permissions.

Physical device checks remain open for headphone disconnection and reconnection, 30-minute locked-screen playback, battery use and cold-start time.
