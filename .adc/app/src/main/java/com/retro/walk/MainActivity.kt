package com.retro.walk

import android.Manifest
import android.content.*
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import androidx.media3.common.*
import androidx.media3.session.*
import kotlinx.coroutines.*

data class Song(val uri: String, val title: String, val artist: String, val album: String, val added: Long) {
    fun item() = MediaItem.Builder().setMediaId(uri).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album).build()).build()
}

fun loadSongs(c: Context): List<Song> = runCatching {
    val m = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val cols = arrayOf("_id", "title", "artist", "album", "date_added")
    val list = mutableListOf<Song>()
    c.contentResolver.query(m, cols, "mime_type=?", arrayOf("audio/mpeg"), "title COLLATE NOCASE")?.use {
        while (it.moveToNext()) list += Song(ContentUris.withAppendedId(m, it.getLong(0)).toString(),
            it.getString(1) ?: "Sin título", it.getString(2) ?: "Artista desconocido",
            it.getString(3) ?: "", it.getLong(4))
    }
    list
}.getOrDefault(emptyList())

data class State(val queue: List<String> = emptyList(), val index: Int = 0, val playing: Boolean = false,
    val pos: Long = 0, val dur: Long = 0, val shuffle: Boolean = false, val repeat: Int = 0)

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContent { App() }
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current
    var songs by remember { mutableStateOf(emptyList<Song>()) }
    var player by remember { mutableStateOf<MediaController?>(null) }
    var s by remember { mutableStateOf(State()) }
    var tab by remember { mutableIntStateOf(1) }
    var granted by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted++ }

    LaunchedEffect(Unit) {
        ask.launch(if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE))
    }
    LaunchedEffect(granted) { songs = withContext(Dispatchers.IO) { loadSongs(ctx) } }
    DisposableEffect(Unit) {
        val f = MediaController.Builder(ctx, SessionToken(ctx, ComponentName(ctx, PlayerService::class.java))).buildAsync()
        f.addListener({ if (!f.isCancelled) player = f.get() }, ContextCompat.getMainExecutor(ctx))
        onDispose { MediaController.releaseFuture(f) }
    }
    LaunchedEffect(player) {
        val p = player ?: return@LaunchedEffect
        while (true) {
            s = State(List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId }, p.currentMediaItemIndex,
                p.isPlaying, p.currentPosition, p.duration.coerceAtLeast(0), p.shuffleModeEnabled, p.repeatMode)
            delay(400)
        }
    }

    val byUri = remember(songs) { songs.associateBy { it.uri } }
    val current = byUri[s.queue.getOrNull(s.index)]
    fun play(list: List<Song>, i: Int) {
        player?.run { setMediaItems(list.map { it.item() }, i, 0); prepare(); play(); tab = 0 }
    }
    fun newestFirst() {
        val p = player ?: return
        val sorted = s.queue.mapNotNull { byUri[it] }.sortedByDescending { it.added }
        if (sorted.isEmpty()) return
        val i = sorted.indexOfFirst { it.uri == current?.uri }.coerceAtLeast(0)
        p.shuffleModeEnabled = false
        p.setMediaItems(sorted.map { it.item() }, i, p.currentPosition)
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Color.White)) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.fillMaxSize().background(Brush.verticalGradient(
                0f to Color.Black, 0.3f to Color(0xFF00202C), 1f to Color(0xFF0086B5))).systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().background(Color.Black), verticalAlignment = Alignment.CenterVertically) {
                    listOf("Reproduciendo", "Mi música").forEachIndexed { i, name ->
                        Column(Modifier.clickable { tab = i }.padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(name, fontSize = 18.sp, maxLines = 1)
                            Box(Modifier.size(90.dp, 2.dp).background(Brush.horizontalGradient(
                                listOf(Color.Transparent, if (tab == i) Color.White else Color.Transparent, Color.Transparent))))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text("☰", Modifier.clickable { tab = 2 }.padding(14.dp), fontSize = 22.sp)
                }
                when (tab) {
                    0 -> NowPlaying(current, s, player)
                    1 -> if (songs.isEmpty()) Text("No hay MP3 o falta el permiso de música", Modifier.padding(24.dp))
                         else SongList(songs, current) { play(songs, it) }
                    else -> {
                        TextButton(onClick = { newestFirst() }) { Text("Ordenar: descargas más nuevas primero") }
                        val q = s.queue.mapNotNull { byUri[it] }
                        SongList(q, current) { player?.seekTo(it, 0); player?.play() }
                    }
                }
            }
        }
    }
}

@Composable
fun SongList(list: List<Song>, current: Song?, onClick: (Int) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        itemsIndexed(list) { i, song ->
            Column(Modifier.fillMaxWidth().clickable { onClick(i) }.padding(16.dp, 8.dp)) {
                Text(song.title, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (song.uri == current?.uri) Color(0xFFD060FF) else Color.White)
                Text(song.artist, fontSize = 13.sp, color = Color.LightGray, maxLines = 1)
            }
        }
    }
}

@Composable
fun NowPlaying(song: Song?, s: State, p: MediaController?) {
    if (LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp)
        Row(Modifier.fillMaxSize()) {
            Art(song, p, Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                Info(song); Controls(s, p)
            }
        }
    else Column(Modifier.fillMaxSize()) {
        Info(song)
        Art(song, p, Modifier.weight(1f).fillMaxWidth())
        Controls(s, p)
    }
}

@Composable
fun Info(song: Song?) {
    Row(Modifier.padding(12.dp).height(IntrinsicSize.Min)) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(Color(0xFFC030FF)))
        Column(Modifier.padding(start = 10.dp)) {
            Text(song?.title ?: "Sin canción", fontSize = 30.sp, fontWeight = FontWeight.Light, maxLines = 1,
                modifier = Modifier.basicMarquee())
            Text(song?.artist ?: "", fontSize = 22.sp, fontWeight = FontWeight.Light, maxLines = 1)
            Text(song?.album ?: "", fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun Art(song: Song?, p: MediaController?, modifier: Modifier) {
    val ctx = LocalContext.current
    val img by produceState<ImageBitmap?>(null, song?.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { ctx.contentResolver.loadThumbnail(Uri.parse(song!!.uri), Size(800, 800), null).asImageBitmap() }.getOrNull()
        }
    }
    var drag by remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(modifier.clipToBounds().pointerInput(p) {
        detectHorizontalDragGestures(onDragEnd = {
            if (drag < -150) p?.seekToNext() else if (drag > 150) p?.seekToPrevious()
            drag = 0f
        }) { _, d -> drag += d }
    }, contentAlignment = Alignment.TopCenter) {
        val side = minOf(maxWidth * 0.82f, maxHeight * 0.78f)
        Column(Modifier.graphicsLayer { translationX = drag }) {
            @Composable fun Cover(m: Modifier) {
                val b = img
                if (b != null) Image(b, null, m.size(side), contentScale = ContentScale.Crop)
                else Box(m.size(side).background(Color(0xFFDDDDD5)), Alignment.Center) { Text("♪", color = Color.Gray, fontSize = 64.sp) }
            }
            Cover(Modifier)
            Spacer(Modifier.height(6.dp))
            Cover(Modifier.graphicsLayer { scaleY = -1f; alpha = 0.22f })
        }
    }
}

@Composable
fun Round(label: String, size: Dp, onClick: () -> Unit) {
    Box(Modifier.size(size).border(2.dp, Color(0xCCFFFFFF), CircleShape).clip(CircleShape).clickable(onClick = onClick),
        Alignment.Center) { Text(label, fontSize = (size.value / 3).sp) }
}

@Composable
fun Controls(s: State, p: MediaController?) {
    fun time(ms: Long) = "%02d:%02d".format(ms / 60000, ms / 1000 % 60)
    Column(Modifier.padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Round("⏮\uFE0E", 66.dp) { p?.seekToPrevious() }
            Round(if (s.playing) "⏸\uFE0E" else "▶\uFE0E", 82.dp) { p?.run { if (s.playing) pause() else play() } }
            Round("⏭\uFE0E", 66.dp) { p?.seekToNext() }
        }
        Slider(value = s.pos.toFloat(), valueRange = 0f..maxOf(s.dur, 1L).toFloat(),
            onValueChange = { p?.seekTo(it.toLong()) })
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text(time(s.pos)); Text(time(s.dur)) }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            TextButton(onClick = { p?.shuffleModeEnabled = !s.shuffle }) { Text(if (s.shuffle) "Aleatorio: sí" else "Aleatorio: no") }
            TextButton(onClick = { p?.repeatMode = (s.repeat + 1) % 3 }) {
                Text("Repetir: " + listOf("no", "una", "todas")[s.repeat])
            }
        }
    }
}
