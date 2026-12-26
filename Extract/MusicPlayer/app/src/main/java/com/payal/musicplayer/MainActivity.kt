package com.payal.musicplayer

import android.Manifest
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class Song(val id: Long, val title: String, val artist: String) {
    fun toMediaItem(): MediaItem {
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        return MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).build())
            .build()
    }
}

fun loadSongs(context: Context): List<Song> {
    val songs = mutableListOf<Song>()
    val columns = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST
    )
    context.contentResolver.query(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns,
        "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 30000",
        null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE"
    )?.use { c ->
        while (c.moveToNext()) {
            songs += Song(c.getLong(0), c.getString(1) ?: "Unknown", c.getString(2) ?: "Unknown")
        }
    }
    return songs
}

fun time(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

class MainActivity : ComponentActivity() {
    private lateinit var future: ListenableFuture<MediaController>
    private var controller by mutableStateOf<MediaController?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        future = MediaController.Builder(this, token).buildAsync()
        future.addListener({ controller = future.get() }, ContextCompat.getMainExecutor(this))
        setContent {
            MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { PlayerScreen(controller) }
            }
        }
    }

    override fun onDestroy() {
        MediaController.releaseFuture(future)
        super.onDestroy()
    }
}

@Composable
fun PlayerScreen(player: MediaController?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    var songs by remember { mutableStateOf(emptyList<Song>()) }
    var search by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { if (!granted) ask.launch(permission) }
    LaunchedEffect(granted) {
        if (granted) songs = withContext(Dispatchers.IO) { loadSongs(context) }
    }
    LaunchedEffect(Unit) { while (true) { delay(500); tick++ } }

    Column(Modifier.safeDrawingPadding().padding(12.dp)) {
        if (!granted) {
            Text("Allow access to your music to continue. If no prompt appears, enable it in Settings.")
            Button(onClick = { ask.launch(permission) }) { Text("Allow") }
            return@Column
        }
        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(),
            label = { Text("Search songs or artists") }, singleLine = true)
        val shown = songs.filter {
            it.title.contains(search, true) || it.artist.contains(search, true)
        }
        if (songs.isEmpty()) Text("No songs found", Modifier.padding(top = 12.dp))
        LazyColumn(Modifier.weight(1f)) {
            items(shown, key = { it.id }) { song ->
                ListItem(
                    headlineContent = { Text(song.title, maxLines = 1) },
                    supportingContent = { Text(song.artist, maxLines = 1) },
                    modifier = Modifier.clickable {
                        player?.run {
                            setMediaItems(shown.map { it.toMediaItem() }, shown.indexOf(song), 0L)
                            prepare()
                            play()
                        }
                    }
                )
            }
        }
        if (player != null) Controls(player, tick)
    }
}

@Composable
fun Controls(player: MediaController, tick: Int) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val duration = player.duration.coerceAtLeast(0)
    val position = drag?.toLong() ?: player.currentPosition
    val speed = player.playbackParameters.speed

    Text(player.mediaMetadata.title?.toString() ?: "Nothing playing", maxLines = 1,
        style = MaterialTheme.typography.titleMedium)
    Slider(
        value = position.toFloat().coerceIn(0f, duration.toFloat()),
        onValueChange = { drag = it },
        onValueChangeFinished = { drag?.let { player.seekTo(it.toLong()) }; drag = null },
        valueRange = 0f..duration.toFloat().coerceAtLeast(1f)
    )
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(time(position))
        Text(time(duration))
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
        TextButton(onClick = { player.seekToPrevious() }) { Text("Prev") }
        Button(onClick = { if (player.isPlaying) player.pause() else player.play() }) {
            Text(if (player.isPlaying) "Pause" else "Play")
        }
        TextButton(onClick = { player.seekToNext() }) { Text("Next") }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
        TextButton(onClick = { player.shuffleModeEnabled = !player.shuffleModeEnabled }) {
            Text(if (player.shuffleModeEnabled) "Shuffle on" else "Shuffle off")
        }
        TextButton(onClick = { player.repeatMode = (player.repeatMode + 1) % 3 }) {
            Text(when (player.repeatMode) {
                Player.REPEAT_MODE_ONE -> "Repeat one"
                Player.REPEAT_MODE_ALL -> "Repeat all"
                else -> "Repeat off"
            })
        }
        TextButton(onClick = { player.setPlaybackSpeed(if (speed >= 2f) 0.5f else speed + 0.25f) }) {
            Text("${speed}x")
        }
    }
}
