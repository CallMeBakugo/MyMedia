<img src="docs/launcher.png" alt="MyMedia Android launcher icon" width="104" height="104">

# MyMedia

Keep a gym playlist and a few episodes on your phone, then stream the rest of your Jellyfin library at home. MyMedia plays local files, Jellyfin music and video, and podcasts. Download the originals you want for a trip, play them in airplane mode, and remove the phone copies when you need the space.

Runs on GrapheneOS and Android 11 or newer. Download the signed APK from [GitHub Releases](https://github.com/CallMeBakugo/MyMedia/releases/latest), or paste `https://github.com/CallMeBakugo/MyMedia` into **Add App** in Obtainium to receive updates.

**On phone** shows what you can play locally. **Offline** also pauses downloads and limits playback to available files. Before you leave, open **Settings → Ready for travel** to check music, movies, subtitles and podcast episodes.

## First launch

1. Choose **Music** or another local folder for downloads in Android's folder picker. You can change the destination later under **Settings → Save music to**. Existing downloads stay where you put them.
2. Allow music access to include audio already on the phone. Video access is requested separately. The folder button in **Videos → Phone** also works with a single file you choose.
3. Under **Settings → Connect server**, enter your Jellyfin HTTPS address, including any base path, and sign in. Your account needs music library access and download permission to save originals.

## Listening

Tap an album to browse its songs. Use the **Albums** menu to switch to artists, songs, or Jellyfin favorites. Tap a song to play the current list from that point. The song menu offers **Play next** and **Add to queue**. Tap the mini player for seeking and queue controls. Audio continues with the screen off.

Under **Settings → ReplayGain**, choose **Track** for mixed playlists or **Album** to preserve differences in loudness within an album. Album mode falls back to track gain. The default is **Off**. MyMedia reads gain and peak values exposed by the media extractor, including FLAC/Vorbis comments, Opus R128, MP3 TXXX and iTunes-style M4A tags. Some M4A files using QuickTime metadata keys play at their original level, as does untagged music. Gain affects playback only. With ReplayGain off, MyMedia allows Android to offload audio when the active output supports gapless playback.

Use the song menu to download one song. Inside an album, choose **Actions → Download these songs**. **Actions → Download random mix** picks up to 10, 20, or 30 new Jellyfin songs from the current view. The confirmation shows the total size when Jellyfin supplies it.

MyMedia checks for a readable download when it opens a queued track. **Offline** limits browsing and playback to available phone files and pauses download jobs. **On phone** filters the library while keeping the server connection available. **Remove download** deletes the selected file from the phone.

Downloads are stored as original audio files. MyMedia keeps the association with the Jellyfin track and suppresses the second entry when Android indexes the same file. Unrelated local recordings with similar tags stay separate. Cached album and track information is available after restart.

## Video

Open a folder under **Videos** or use the folder button. Tap for controls, double-tap either side to seek ten seconds, and use the player's settings for available tracks. **Open subtitles** accepts an external subtitle file. Leaving the player saves the playback position.

### Audio compatibility

Music and video prefer Android's decoders. For AC-3, E-AC-3, DTS, TrueHD, ALAC, FLAC, A-law and µ-law audio, MyMedia includes an FFmpeg audio fallback that also works in airplane mode. A platform audio decoder that fails on a supported track gets one software retry at the current position. The next item can use the platform decoder again. Movie picture decoding stays with Android. Support for a particular container, codec profile, channel layout and output can vary by device.

### Movies and shows

Under **Videos → Movies → Libraries**, select the Jellyfin libraries to browse. The default selection is empty. Use **Refresh** to fetch the latest titles and watch state. Tap a movie or episode to play it. The player opens an available phone copy first and can stream the original video over HTTPS.

Use a title’s **⋯ → Download** to save it. The first video download opens a separate folder picker. The confirmation shows file sizes reported by the server, temporary space needed for the largest file, and available external text subtitles. Embedded audio and subtitle tracks travel with the original file. Inside a show, **Download next 3** finds the next three unwatched episodes in season and episode order.

**Videos → Downloads** works after a cold start in airplane mode. Use **⋯ → Preview offline copy** to check the downloaded video, select an audio track in the player settings, and see your saved subtitles. Preview leaves the title’s watch history alone. Regular playback saves your position on the phone and autoplays the next available unwatched, downloaded episode of the same show. Watch updates are queued per account and retried when offline mode is off and the server is reachable. A newer server watch timestamp takes precedence.

### Background playback

Music and video playback run in Android foreground media services with media controls. Leaving the app or locking the screen during playback keeps the audio playing. Active streams request the appropriate CPU and Wi-Fi wake mode. Use **Library** or Back in the video player to stop and save your place. System audio focus, unplugging headphones, explicit pause, and force-stop retain their normal behavior.

## Podcasts and travel

Open **Podcasts → +** to subscribe to an HTTPS RSS or Atom audio feed. For Patreon creators who offer private RSS, copy the personal link from the creator’s membership page. Feeds using HTTP Basic authentication have optional username and password fields. Subscription refresh runs roughly every four hours when Android permits it. **Podcasts → ⋯ → Refresh now** checks immediately while online. **Shows** displays each feed’s last check or error.

A subscription initially puts its three newest episodes in **Inbox**. Earlier episodes are available under **Shows**. A show can use inbox-only delivery or automatically download new inbox episodes on an unmetered connection, keeping up to three copies for that show. Manual downloads may use the current network. Episodes open their downloaded copy first. Finishing an episode marks it played and removes its file. Removing a download manually preserves progress. Podcast downloads live in MyMedia’s private storage. Music and podcasts have independent queues. Open the relevant queue from the Music actions or Podcasts menu to switch back.

Open **Shows → select a show → Show settings → Archive show** to move a finished podcast out of Shows and stop updates. Browse it under **Podcasts → ⋯ → Archived**. You can read its episodes, keep your downloads and history, or choose **Restore to Shows** to resume updates with its previous settings.

Open **Podcasts → ⋯ → Podcast queue**, or **Queue** in the podcast player. Drag an episode by its handle to change the playback order. Tap an episode title to play it.

Tap **Show notes** in the podcast player or in any episode’s menu. Notes are saved when the feed refreshes and can be read offline. Links and **Episode website** open in your preferred app.

**Settings → Ready for travel** checks accessible local music and video, Jellyfin copies and their selected subtitle files, and downloaded podcast episodes. It lists incomplete jobs and missing copies. The check works in airplane mode.

Use **Podcasts → ⋯ → Clear inbox** to dismiss all current inbox entries. To stop following a show, open **Podcasts → Shows**, select it, and tap **Unsubscribe**. Existing files, queue entries and listening history remain available. Add the feed again to resume updates.

## Statistics, migration and backup

**Settings → Playback statistics** shows active playback time, with month and year selectors, playback history, and current and longest daily streaks. Seeking, pausing and buffering do not add listening time. Jellyfin movies and TV episodes have separate totals. Unclassified phone videos have a local video total. New playback time is recorded by local calendar day and checkpointed during playback.

Use **Podcasts → ⋯ → Import database** with the SQLite database from AntennaPod’s database export to carry over compatible feed subscriptions, episode positions, played flags and recorded listening durations. Repeat imports preserve totals without double counting. AntennaPod attributes an episode’s recorded duration to its last-played month, so imported monthly figures use that convention. Daily streaks use activity recorded by MyMedia. Choose **Import OPML** for a subscription list.

**Settings → Back up MyMedia** exports a passphrase-encrypted file through Android’s document picker. It includes settings, queues, cached Jellyfin metadata, watch and listening history, daily streaks, subscriptions, and private podcast feed access. Keep the file and passphrase for **Restore MyMedia** on another install. Restore merges library history and reinstates saved preferences and queues. On a new phone sign in to Jellyfin, grant media access, choose folders and download desired copies again. Media files and Android folder permissions stay on their original device.

## Build

Open the project in Android Studio or use the included Gradle wrapper with Android SDK platform 37 and a JDK supported by Gradle 9.9. Run `./gradlew :app:assembleDebug` for a development APK or `./gradlew :app:assembleRelease` for an unsigned release APK.

The app uses AndroidX Media3 for playback, Android's document picker for the shared download folder, and authenticated Jellyfin REST requests. This version direct-plays original audio and video. The release APK includes the audio fallback for arm64-v8a, armeabi-v7a, x86 and x86_64. The Jellyfin certificate must be trusted by Android.

The native decoder binaries are included for ordinary Gradle builds. To rebuild them on Linux, install Android NDK r28c, set `ANDROID_NDK_HOME` to its directory, and run `third_party/media3-ffmpeg/build-audio.sh`. The script verifies the FFmpeg 6.1.7 source archive before compiling. It also accepts an absolute `FFMPEG_ARCHIVE` path for offline builds. AndroidX bridge sources are from the [Media3 1.8.0 FFmpeg module](https://github.com/androidx/media/tree/1.8.0/libraries/decoder_ffmpeg). The release includes FFmpeg’s source archive. The APK contains the Apache and LGPL license texts under assets/licenses. To run the codec and ReplayGain instrumentation checks on a connected test device, use `./gradlew :app:connectedDebugAndroidTest`.
