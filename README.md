# MyMedia

MyMedia is an Android 11+ music and local video player. The Music library combines phone audio with songs from Jellyfin music libraries. Videos are browsed by folder on the phone.

## First launch

1. Choose **Music** or another local folder for downloads in Android's folder picker. You can change the destination later under **Settings → Save music to**. Existing downloads stay where you put them.
2. Allow music access to include audio already on the phone. Video access is requested separately. **Videos → Open file** also works with a single file you choose.
3. Under **Settings → Connect server**, enter your Jellyfin HTTPS address, including any base path, and sign in. Your account needs music library access and download permission to save originals.

## Listening

Tap an album to browse its songs. Use the **Albums** menu to switch to artists, songs, or Jellyfin favorites. Tap a song to play the current list from that point. The song menu offers **Play next** and **Add to queue**. Tap the mini player for seeking and queue controls. Audio continues with the screen off.

Use the song menu to download one song. Inside an album, choose **Actions → Download these songs**. **Actions → Download random mix** picks up to 10, 20, or 30 new Jellyfin songs from the current view. The confirmation shows the total size when Jellyfin supplies it.

MyMedia checks for a readable download when it opens a queued track. **Offline** limits browsing and playback to available phone files and pauses download jobs. **On phone** filters the library while keeping the server connection available. **Remove download** deletes the selected file from the phone.

Downloads are stored as original audio files. MyMedia keeps the association with the Jellyfin track and suppresses the second entry when Android indexes the same file. Unrelated local recordings with similar tags stay separate. Cached album and track information is available after restart.

## Video

Open a folder under **Videos** or use **Open file**. Tap for controls, double-tap either side to seek ten seconds, and use the player's settings for available tracks. **Open subtitles** accepts an external subtitle file. Leaving the player saves the playback position.

## Build

Open the project in Android Studio or use the included Gradle wrapper with Android SDK platform 37 and a JDK supported by Gradle 9.9. Run `./gradlew :app:assembleDebug` for a development APK or `./gradlew :app:assembleRelease` for an unsigned release APK.

The app uses AndroidX Media3 for playback, Android's document picker for the shared download folder, and authenticated Jellyfin REST requests. This version direct-plays original audio. Codec support depends on Media3 and the device. The Jellyfin certificate must be trusted by Android.
