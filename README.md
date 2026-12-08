<img src="docs/launcher.png" alt="MyMedia Android launcher icon" width="104" height="104">

# MyMedia

Keep a gym playlist and a few episodes on your phone, then stream the rest of your Jellyfin library at home. MyMedia plays local files, Jellyfin music and video, podcasts, and audiobooks from Audiobookshelf. Download the originals you want for a trip, play them in airplane mode, and remove the phone copies when you need the space.

Runs on GrapheneOS and Android 11 or newer. Download the signed APK from [GitHub Releases](https://github.com/CallMeBakugo/MyMedia/releases/latest), or paste `https://github.com/CallMeBakugo/MyMedia` into **Add App** in Obtainium to receive updates.

**On phone** shows what you can play locally. **Offline** also pauses downloads and limits playback to available files. Before you leave, open **Settings → Playback and travel → Ready for travel** to check music, movies, subtitles, podcast episodes and audiobooks.

## First launch

1. Choose **Music** or another local folder for downloads in Android's folder picker. You can change the destination later under **Settings → Jellyfin libraries → Save music to**. Existing downloads stay where you put them.
2. Open **Music → On phone** or **Videos → Phone** and choose the folders to browse. Use **Folders** to add or remove a source. MyMedia reads subfolders through Android’s folder picker. Existing installations keep their accessible MediaStore library until you select folders. The download destinations are configured separately.
3. Under **Settings → Jellyfin**, enter your Jellyfin HTTPS address, including any base path, and sign in. Your account needs music library access and download permission to save originals.

## Settings and download sizes

Open **Settings** to see the account and server for Jellyfin, Audiobookshelf and Nextcloud GPodderSync. Tap a service to connect or manage it. **On this phone** controls local folders and media permissions. The Jellyfin, Podcasts and Audiobooks sections contain the controls for each library.

Manual downloads show a storage estimate before you choose **Download** or **Cancel**. MyMedia totals the selected songs, video files, selected subtitles or remaining audiobook parts. For podcasts it uses the enclosure size from the feed or asks the audio host for the file headers. If a size is unavailable, the prompt shows the known minimum or says the size is unavailable. A subscription set to automatic downloads continues to fetch new episodes in the background.

## Listening

Tap an album to browse its songs. Use the **Albums** menu to switch to artists, songs, or Jellyfin favorites. Tap a song to play the current list from that point. The song menu offers **Play next** and **Add to queue**. The mini player shows elapsed time to the left of the scrubber and total runtime to the right. Drag to preview a position and release to seek, or tap the title for the full player. In Android Files, tap an audio or video file and select MyMedia. Choose **Always** if Android offers it for that file type. Audio continues with the screen off.

Tap **−10** or **+10** beside the scrubber to move ten seconds backward or forward in music, podcasts, audiobooks and videos. Taps can be repeated. Audiobook skips continue across file boundaries within the same book. The full video controller uses the same interval.

Under **Settings → Playback and travel → ReplayGain**, choose **Track** for mixed playlists or **Album** to preserve differences in loudness within an album. Album mode falls back to track gain. The default is **Off**. MyMedia reads gain and peak values exposed by the media extractor, including FLAC/Vorbis comments, Opus R128, MP3 TXXX and iTunes-style M4A tags. Some M4A files using QuickTime metadata keys play at their original level, as does untagged music. Gain affects playback only. With ReplayGain off, MyMedia allows Android to offload audio when the active output supports gapless playback.

Use the song menu to download one song. Inside an album, choose **Actions → Download these songs**. **Actions → Download random mix** picks up to 10, 20, or 30 new Jellyfin songs from the current view. The confirmation shows the total size when Jellyfin supplies it.

MyMedia checks for a readable download when it opens a queued track. **Offline** limits browsing and playback to available phone files and pauses download jobs. **On phone** filters the library while keeping the server connection available. **Remove download** deletes the selected file from the phone.

**Music → Downloads** lists saved Jellyfin music. In the Jellyfin music, Movies and Shows views, use the download-status filter to see downloaded titles or titles still available to download.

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

Music and video playback run in Android foreground media services with media controls. Leaving the app or locking the screen during playback keeps the audio playing. Active streams request the appropriate CPU and Wi-Fi wake mode. Use **Library** or Back to keep the video in the library’s mini player. Drag its progress bar to seek, tap its title to return to the picture, or use **×** to stop. System audio focus, unplugging headphones, explicit pause, and force-stop retain their normal behavior.

## Audiobooks

Open **Books → Connect Audiobookshelf**. Enter the HTTPS address you use to reach your server, including its base path if it has one, and sign in with your Audiobookshelf username and password. A Docker installation works through the same address. The certificate must be trusted by Android. Each account sees the audiobooks in the libraries it can access.

Select a title to **Listen** or **Resume**. The mini player shows your place across the whole book, including books split across files. Tap the title for chapter navigation and skip controls. **In progress** lists unfinished books you have started. Finishing playback marks a book finished. The book details also let you mark it finished or unplayed yourself.

Choose **Download book** and select a folder on the phone. Your Audiobookshelf account needs download permission. Under **Books → ⋯ → Choose download folder** you can change where future downloads go. **Downloads** shows saved books and pending transfers. Playback prefers the local copy. Use **Offline** to restrict playback to files on the phone. **Remove download** frees the space and preserves the book and its bookmark.

MyMedia records your position locally when you pause or seek and during playback. Pending progress syncs when the phone is online and Android allows the network job. Opening Books checks your library. **Books → ⋯ → Refresh and sync** checks again for changes from another device. When the phone and server both have edits, the newer bookmark wins.

## Podcasts and travel

Open **Podcasts → +** to subscribe to an HTTPS RSS or Atom audio feed. For Patreon creators who offer private RSS, copy the personal link from the creator’s membership page. Feeds using HTTP Basic authentication have optional username and password fields. Subscription refresh runs roughly every four hours when Android permits it. **Podcasts → ⋯ → Refresh now** checks immediately while online. **Shows** displays each feed’s last check or error.

A subscription initially puts its three newest episodes in **Inbox**. Earlier episodes are available under **Shows**. A show can use inbox-only delivery or automatically download new inbox episodes on an unmetered connection, keeping up to three copies for that show. Manual downloads may use the current network. Episodes open their downloaded copy first. Finishing an episode marks it played and removes its file. Removing a download manually preserves progress. Podcast downloads live in MyMedia’s private storage. Music and podcasts have independent queues. Open the relevant queue from the Music actions or Podcasts menu to switch back.

Open **Shows → select a show → Show settings → Archive show** to move a finished podcast out of Shows and stop updates. Browse it under **Podcasts → ⋯ → Archived**. You can read its episodes, keep your downloads and history, or choose **Restore to Shows** to resume updates with its previous settings.

In **Podcasts → Inbox**, swipe an episode left to dismiss it. Swipe right or tap **Download episode** in its menu to review the download. Confirming removes that episode from Inbox immediately, even when offline. Canceling leaves it in Inbox. A right swipe on an episode already downloaded or queued manually also clears its inbox entry.

Inbox and Downloads show each episode’s full runtime beside the show name when available. MyMedia can read runtimes from the feed or the downloaded audio. Completed podcast downloads join the queue automatically. Open **Podcasts → Downloads**, drag the handles, then tap the episode where you want to start. Playback advances through the downloaded files in that order. The row menu opens show notes and download controls. **Podcasts → ⋯ → Podcast queue** also includes episodes you explicitly queued for streaming. Feed refresh shows the number of subscriptions checked.

Open **Podcasts → Downloads → Pending downloads** to see the reason for a failed transfer. Select an episode to retry its download. **Clear pending** cancels the outstanding podcast transfers and removes failure entries. Downloaded episodes, listening progress and subscription settings are preserved.

Tap **Show notes** in the podcast player or in any episode’s menu. Notes are saved when the feed refreshes and can be read offline. Links and **Episode website** open in your preferred app.

**Settings → Playback and travel → Ready for travel** checks accessible local music and video, Jellyfin copies and their selected subtitle files, downloaded podcast episodes and complete audiobooks. It lists incomplete jobs and missing copies. The check works in airplane mode.

Use **Podcasts → ⋯ → Clear inbox** to dismiss all current inbox entries. To stop following a show, open **Podcasts → Shows**, select it, and tap **Unsubscribe**. Existing files, queue entries and listening history remain available. Add the feed again to resume updates.

## Statistics, migration and backup

**Settings → History and backup → Playback statistics** shows active playback time, with month and year selectors, playback history, and current and longest daily streaks. Seeking, pausing and buffering do not add listening time. Jellyfin movies and TV episodes have separate totals. Unclassified phone videos have a local video total. New playback time is recorded by local calendar day and checkpointed during playback.

Use **Podcasts → ⋯ → Import database** with the SQLite database from AntennaPod’s database export to carry over compatible feed subscriptions, episode positions, played flags and recorded listening durations. Repeat imports preserve totals without double counting. AntennaPod attributes an episode’s recorded duration to its last-played month, so imported monthly figures use that convention. Daily streaks use activity recorded by MyMedia. Choose **Import OPML** for a subscription list.

Enable **GPodderSync** on your Nextcloud server and generate an app password under Nextcloud’s personal security settings. In **MyMedia → Settings → Nextcloud GPodderSync**, enter the HTTPS base address (including any Nextcloud installation subpath), username and app password. MyMedia exchanges subscriptions, played status and resume positions on connection, on **Sync now**, and roughly hourly when Android allows network jobs. Private feed URLs are included. Audio downloads, queue order and listening-time statistics are device-local. Reconnect the account when moving phones. [GPodderSync API](https://github.com/thrillfall/nextcloud-gpodder#api)

**Settings → History and backup → Back up MyMedia** exports a passphrase-encrypted file through Android’s document picker. It includes settings, queues, cached Jellyfin and Audiobookshelf metadata, audiobook bookmarks, watch and listening history, daily streaks, subscriptions, and private podcast feed access. Keep the file and passphrase for **Restore MyMedia** on another install. Restore merges library history and reinstates saved preferences and queues. On a new phone reconnect your servers, grant media access, choose folders and download desired copies again. Media files and Android folder permissions stay on their original device.

## Build

Open the project in Android Studio or use the included Gradle wrapper with Android SDK platform 37 and a JDK supported by Gradle 9.9. Run `./gradlew :app:assembleDebug` for a development APK or `./gradlew :app:assembleRelease` for an unsigned release APK.

The app uses AndroidX Media3 for playback, Android's document picker for the shared download folder, and authenticated Jellyfin REST requests. This version direct-plays original audio and video. The release APK includes the audio fallback for arm64-v8a, armeabi-v7a, x86 and x86_64. The Jellyfin certificate must be trusted by Android.

The native decoder binaries are included for ordinary Gradle builds. To rebuild them on Linux, install Android NDK r28c, set `ANDROID_NDK_HOME` to its directory, and run `third_party/media3-ffmpeg/build-audio.sh`. The script verifies the FFmpeg 6.1.7 source archive before compiling. It also accepts an absolute `FFMPEG_ARCHIVE` path for offline builds. AndroidX bridge sources are from the [Media3 1.8.0 FFmpeg module](https://github.com/androidx/media/tree/1.8.0/libraries/decoder_ffmpeg). The release includes FFmpeg’s source archive. The APK contains the Apache and LGPL license texts under assets/licenses. To run the codec and ReplayGain instrumentation checks on a connected test device, use `./gradlew :app:connectedDebugAndroidTest`.
