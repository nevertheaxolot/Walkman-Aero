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
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.*
import android.widget.Toast
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.BorderStroke
import kotlinx.coroutines.*

data class Song(val uri: String, val title: String, val artist: String, val album: String, val added: Long, val ms: Long) {
    fun item() = MediaItem.Builder().setMediaId(uri).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album).build()).build()
}

fun loadSongs(c: Context): List<Song> = runCatching {
    val m = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val cols = arrayOf("_id", "title", "artist", "album", "date_added", "duration")
    val list = mutableListOf<Song>()
    c.contentResolver.query(m, cols, "mime_type=?", arrayOf("audio/mpeg"), "title COLLATE NOCASE")?.use {
        while (it.moveToNext()) list += Song(ContentUris.withAppendedId(m, it.getLong(0)).toString(),
            it.getString(1) ?: "Sin título", it.getString(2) ?: "Artista desconocido",
            it.getString(3) ?: "", it.getLong(4), it.getLong(5))
    }
    list
}.getOrDefault(emptyList())

data class State(val queue: List<String> = emptyList(), val index: Int = 0, val playing: Boolean = false,
    val pos: Long = 0, val dur: Long = 0, val shuffle: Boolean = false, val repeat: Int = 0)

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.also {
            it.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        setContent { App() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).run {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }
}


fun toast(c: Context, t: String) { Notice.text = t; Notice.count++ }
fun time(ms: Long) = "%02d:%02d".format(ms / 60000, ms / 1000 % 60)
val palette = listOf(0xFF0A86A8, 0xFF7A06A0, 0xFF1F5E9C, 0xFF8A7A00, 0xFF231C68, 0xFF8A4450).map { Color(it) }

@Composable
fun App() {
    val ctx = LocalContext.current
    var songs by remember { mutableStateOf(emptyList<Song>()) }
    var player by remember { mutableStateOf<MediaController?>(null) }
    var s by remember { mutableStateOf(State()) }
    val ui = remember { ctx.getSharedPreferences("ui", 0) }
    var tab by remember { mutableIntStateOf(ui.getInt("tab", 0)) }
    var queueOpen by remember { mutableStateOf(ui.getBoolean("queue", false)) }
    LaunchedEffect(tab, queueOpen) { ui.edit().putInt("tab", tab).putBoolean("queue", queueOpen).apply() }
    var menu by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf<String?>(null) }
    var granted by remember { mutableIntStateOf(0) }
    val prefs = remember { ctx.getSharedPreferences("walk", 0) }
    var favs by remember { mutableStateOf(prefs.getStringSet("fav", emptySet())!!.toSet()) }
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
    LaunchedEffect(player, songs) {
        val p = player ?: return@LaunchedEffect
        if (p.mediaItemCount == 0 && songs.isNotEmpty()) { p.setMediaItems(songs.map { it.item() }); p.prepare() }
    }
    LaunchedEffect(player) {
        val p = player ?: return@LaunchedEffect
        p.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) = toast(ctx, "Error: " + e.errorCodeName)
        })
        while (true) {
            val same = s.queue.size == p.mediaItemCount && (s.queue.isEmpty() ||
                s.queue.indices.all { s.queue[it] == p.getMediaItemAt(it).mediaId })
            s = State(if (same) s.queue else List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId },
                p.currentMediaItemIndex, p.isPlaying, p.currentPosition, p.duration.coerceAtLeast(0),
                p.shuffleModeEnabled, p.repeatMode)
            delay(500)
        }
    }

    val byUri = remember(songs) { songs.associateBy { it.uri } }
    val queue = remember(s.queue, byUri) { s.queue.mapNotNull { byUri[it] } }
    val current = byUri[s.queue.getOrNull(s.index)]
    fun play(list: List<Song>, i: Int) {
        player?.run { setMediaItems(list.map { it.item() }, i, 0L); prepare(); play() }
        tab = 0; queueOpen = false; search = null
    }
    fun reorder(list: List<Song>, msg: String) {
        val p = player ?: return
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.uri == current?.uri }
        p.shuffleModeEnabled = false
        p.setMediaItems(list.map { it.item() }, i.coerceAtLeast(0), if (i < 0) 0L else p.currentPosition)
        toast(ctx, msg)
    }
    var visual by remember { mutableStateOf(false) }
    var effects by remember { mutableStateOf(false) }
    var classic by remember { mutableStateOf(prefs.getBoolean("classic", false)) }
    val artColor by produceState(Color(0xFF5A6670), current?.uri) {
        value = withContext(Dispatchers.IO) { coverColor(art(ctx, current?.uri, 120)) }
    }
    val tint by animateColorAsState(artColor, tween(900), label = "c")

    val pattern = ImageBitmap.imageResource(R.drawable.w_pattern)
    val stripes = remember(pattern) { ShaderBrush(ImageShader(pattern, TileMode.Repeated, TileMode.Repeated)) }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
        0f to Color.Black, 0.25f to lerp(Color.Black, tint, 0.2f), 1f to tint)).background(stripes)) {
        if (!visual && !classic) WaveLayer()
        Column(Modifier.fillMaxSize().then(if (visual) Modifier else Modifier.systemBarsPadding().displayCutoutPadding())) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            if (visual) {
                Box { VisualizerScreen(current, s, player, tint) { visual = false } }
                return@CompositionLocalProvider
            }
            Row(Modifier.fillMaxWidth().background(Color.Black).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("Reproduciendo", "Mi música").forEachIndexed { i, name ->
                    Column(Modifier.clickable { tab = i; queueOpen = false }.padding(horizontal = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(name, fontSize = 17.sp, maxLines = 1)
                        Box(Modifier.padding(top = 6.dp).size(100.dp, 3.dp).background(Brush.horizontalGradient(
                            listOf(Color.Transparent, if (tab == i) Color.White else Color.Transparent, Color.Transparent))))
                    }
                }
                Spacer(Modifier.weight(1f))
                Ico("search", 38.dp) { search = if (search == null) "" else null; tab = 1; queueOpen = false }
                Ico(if (queueOpen) "close" else "queue", 38.dp) { queueOpen = !queueOpen; tab = 0 }
                Box {
                    Ico("menu", 32.dp) { menu = true }
                    DropdownMenu(menu, { menu = false },
                        Modifier.background(Brush.verticalGradient(listOf(Color(0x66FFFFFF), Color(0x11FFFFFF), Color.Transparent), 0f, 140f)),
                        shape = RectangleShape, containerColor = Color(0xD0000000), border = BorderStroke(1.dp, Color(0x55FFFFFF))) {
                        DropdownMenuItem({ Text("Efectos (ecualizador)", color = Color.White) }, { menu = false; effects = true })
                        DropdownMenuItem({ Text(if (classic) "Fondo: clásico" else "Fondo: ondas", color = Color.White) }, {
                            menu = false; classic = !classic; prefs.edit().putBoolean("classic", classic).apply() })
                        DropdownMenuItem({ Text("Más de este artista", color = Color.White) }, {
                            menu = false
                            current?.let { c -> reorder(songs.filter { it.artist == c.artist }, "Más de " + c.artist) } })
                        DropdownMenuItem({ Text("Descargas: más nuevas primero", color = Color.White) }, {
                            menu = false; reorder(queue.sortedByDescending { it.added }, "Más nuevas primero") })
                        DropdownMenuItem({ Text("Favoritos", color = Color.White) }, {
                            menu = false
                            val f = songs.filter { it.uri in favs }
                            if (f.isEmpty()) toast(ctx, "No hay favoritos") else play(f, 0) })
                    }
                }
            }
            val controls: @Composable () -> Unit = {
                Transport(s, player)
            }
            val extras: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), Arrangement.SpaceBetween) {
                    val fav = current != null && current.uri in favs
                    Ico(if (fav) "starOn" else "star", 44.dp) {
                        current?.let {
                            favs = if (fav) favs - it.uri else favs + it.uri
                            prefs.edit().putStringSet("fav", favs).apply()
                            toast(ctx, if (fav) "Eliminado de favoritos" else "Agregado a favoritos")
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Ico("shuffle", 44.dp, if (s.shuffle) 1f else 0.4f) {
                        player?.shuffleModeEnabled = !s.shuffle
                        toast(ctx, if (s.shuffle) "Aleatorio apagado" else "Aleatorio encendido")
                    }
                    Spacer(Modifier.width(24.dp))
                    Ico(if (s.repeat == 1) "repeat1" else "repeat", 44.dp, if (s.repeat == 0) 0.4f else 1f) {
                        player?.repeatMode = (s.repeat + 2) % 3
                    }
                }
            }
            val info: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Info(current) }
                    Ico("infinite", 56.dp) { visual = true }
                }
            }
            val wide = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
            Column(Modifier.weight(1f).fillMaxWidth().refocus(tab to queueOpen)) {
                if (tab == 1) {
                    Library(songs, favs, current, search, { search = it }, Modifier.weight(1f).fillMaxWidth().background(Color(0xCC101010))) { l, i -> play(l, i) }
                } else if (queueOpen) {
                    val list: @Composable (Modifier) -> Unit = { m ->
                        Column(m) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = if (wide) 6.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Image(painterResource(R.drawable.w_t_new), null, Modifier.size(if (wide) 40.dp else 56.dp))
                                Column(Modifier.padding(start = 12.dp)) {
                                    Text("Reproduciendo", fontSize = 13.sp)
                                    Text("Cola de reproducción", fontSize = if (wide) 24.sp else 34.sp, fontWeight = FontWeight.Light, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            SongList(queue, current, Modifier.weight(1f)) { player?.seekTo(it, 0L); player?.play() }
                        }
                    }
                    if (wide) Row(Modifier.weight(1f)) {
                        list(Modifier.weight(1.1f).fillMaxHeight())
                        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.Center) {
                            info(); controls(); extras()
                        }
                    } else {
                        list(Modifier.weight(1f))
                        controls()
                    }
                } else if (wide) {
                    Row(Modifier.weight(1f)) {
                        Flow(queue, s, player, Modifier.weight(1f).fillMaxHeight())
                        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.Center) { info(); controls(); extras() }
                    }
                } else {
                    info()
                    Flow(queue, s, player, Modifier.weight(1f).fillMaxWidth())
                    controls(); extras()
                }
            }
        }
    }
        if (effects) EqualizerScreen { effects = false }
        DeleteHost { gone ->
            player?.let { p -> for (i in p.mediaItemCount - 1 downTo 0) if (p.getMediaItemAt(i).mediaId == gone.uri) p.removeMediaItem(i) }
            granted++
        }
        NoticeBox(Modifier.align(Alignment.BottomCenter).padding(bottom = 90.dp))
    }
}

@Composable
fun Ico(kind: String, size: Dp, alpha: Float = 1f, onClick: () -> Unit) {
    val res = when (kind) {
        "search" -> R.drawable.w_search; "queue" -> R.drawable.w_queue; "close" -> R.drawable.w_close
        "star" -> R.drawable.w_star; "starOn" -> R.drawable.w_star_on; "infinite" -> R.drawable.w_infinite
        "shuffle" -> if (alpha < 1f) R.drawable.w_shuffle_off else R.drawable.w_shuffle_on
        "repeat" -> if (alpha < 1f) R.drawable.w_rep_off else R.drawable.w_rep_all
        "repeat1" -> R.drawable.w_rep_one
        else -> 0
    }
    Box(Modifier.size(size).clip(CircleShape).clickable(onClick = onClick).padding(size * 0.18f)) {
        if (res != 0) Image(painterResource(res), kind, Modifier.fillMaxSize())
        else Canvas(Modifier.fillMaxSize()) { glyph(kind, SolidColor(Color.White), this.size.width / 100f) }
    }
}

fun DrawScope.glyph(kind: String, c: Brush, u: Float) {
    val line = Stroke(10 * u, cap = StrokeCap.Round)
    fun l(x: Int, y: Int, a: Int, b: Int) = drawLine(c, Offset(x * u, y * u), Offset(a * u, b * u), 10 * u, StrokeCap.Round)
    fun path(vararg v: Int, fill: Boolean = false) {
        val p = Path().apply { moveTo(v[0] * u, v[1] * u); for (i in 2 until v.size step 2) lineTo(v[i] * u, v[i + 1] * u) }
        drawPath(p, c, style = if (fill) Fill else line)
    }
    when (kind) {
        "search" -> { drawCircle(c, 28 * u, Offset(40 * u, 40 * u), style = line); l(62, 62, 90, 90) }
        "queue", "close" -> {
            for (y in listOf(20, 50, 80)) l(45, y, 92, y)
            if (kind == "queue") path(5, 5, 30, 20, 5, 35, fill = true) else { l(5, 8, 28, 32); l(28, 8, 5, 32) }
        }
        "menu" -> for (y in listOf(18, 50, 82)) drawCircle(c, 9 * u, Offset(50 * u, y * u))
        "star", "starOn" -> path(50, 5, 62, 37, 96, 38, 69, 59, 79, 93, 50, 73, 21, 93, 31, 59, 4, 38, 38, 37, 50, 5, fill = kind == "starOn")
        "shuffle" -> { path(5, 75, 30, 75, 65, 25, 92, 25); path(5, 25, 30, 25, 65, 75, 92, 75); path(80, 13, 93, 25, 80, 37); path(80, 63, 93, 75, 80, 87) }
        "repeat", "repeat1" -> {
            path(85, 20, 25, 20, 10, 35, 10, 60, 25, 75, 80, 75); path(68, 60, 88, 75, 68, 90)
            if (kind == "repeat1") path(52, 35, 62, 30, 62, 65)
        }
        "back" -> path(65, 15, 30, 50, 65, 85)
        "infinite" -> {
            val p = Path().apply {
                moveTo(90 * u, 28 * u); cubicTo(62 * u, 15 * u, 42 * u, 85 * u, 20 * u, 75 * u)
                cubicTo(0f, 65 * u, 0f, 35 * u, 20 * u, 25 * u); cubicTo(42 * u, 15 * u, 62 * u, 85 * u, 90 * u, 72 * u)
            }
            drawPath(p, c, style = Stroke(12 * u, cap = StrokeCap.Round))
        }
    }
}

val playFrames = intArrayOf(R.drawable.w_pp01, R.drawable.w_pp02, R.drawable.w_pp03, R.drawable.w_pp04, R.drawable.w_pp05, R.drawable.w_pp06, R.drawable.w_pp07, R.drawable.w_pp08, R.drawable.w_pp09, R.drawable.w_pp10, R.drawable.w_pp11, R.drawable.w_pp12, R.drawable.w_pp13, R.drawable.w_pp14, R.drawable.w_pp15, R.drawable.w_pp16, R.drawable.w_pp17, R.drawable.w_pp18, R.drawable.w_pp19)

@Composable
fun Round(kind: String, size: Dp, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    val frame by animateIntAsState(if (kind == "pause") 18 else 0, tween(300), label = "pp")
    val res = when (kind) {
        "prev" -> if (down) R.drawable.w_prev_p else R.drawable.w_prev
        "next" -> if (down) R.drawable.w_next_p else R.drawable.w_next
        "pause" -> if (down) R.drawable.w_pause_p else playFrames[frame]
        else -> if (down) R.drawable.w_play_p else playFrames[frame]
    }
    Image(painterResource(res), kind, Modifier.size(size).clickable(source, null, onClick = onClick))
}

@Composable
fun Tile(kind: String, m: Modifier) {
    val base = when (kind) {
        "albums" -> Color(0xFF2E6B3A); "artists" -> Color(0xFF9C1F6A); "new" -> Color(0xFFB88A12)
        "fav" -> Color(0xFFA8321E); "songs" -> Color(0xFF12548C); else -> Color(0xFF555B63)
    }
    Canvas(m.clip(RoundedCornerShape(6.dp))) {
        val u = size.width / 100f
        fun at(x: Int, y: Int) = Offset(x * u, y * u)
        val metal = Brush.linearGradient(listOf(Color.White, Color(0xFF777F88), Color(0xFFDDE2E6)))
        drawRect(Brush.verticalGradient(listOf(base, Color.Black)))
        when (kind) {
            "songs" -> listOf(35, 60, 45, 75, 55).forEachIndexed { i, h ->
                drawRoundRect(metal, at(14 + i * 15, 82 - h), androidx.compose.ui.geometry.Size(11 * u, h * u))
            }
            "artists" -> {
                drawLine(metal, at(50, 55), at(50, 92), 9 * u)
                drawRoundRect(metal, at(33, 12), androidx.compose.ui.geometry.Size(34 * u, 52 * u), CornerRadius(17 * u))
                for (y in 22..52 step 8) drawLine(Color(0x88000000), at(35, y), at(65, y), 2 * u)
            }
            "fav" -> glyph("starOn", metal, u)
            else -> {
                drawCircle(Color(0xFF0C0C0C), 40 * u, at(50, 50))
                for (r in 20..36 step 4) drawCircle(Color(0x33FFFFFF), r * u, at(50, 50), style = Stroke(u))
                drawCircle(base, 14 * u, at(50, 50)); drawCircle(metal, 4 * u, at(50, 50))
                if (kind == "new") { drawLine(metal, at(92, 8), at(68, 52), 5 * u, StrokeCap.Round) }
            }
        }
        drawRect(Brush.verticalGradient(listOf(Color(0x55FFFFFF), Color.Transparent), 0f, 48 * u),
            size = androidx.compose.ui.geometry.Size(100 * u, 48 * u))
    }
}

@Composable
fun Library(songs: List<Song>, favs: Set<String>, current: Song?, search: String?, onSearch: (String) -> Unit,
            modifier: Modifier, play: (List<Song>, Int) -> Unit) {
    val ctx = LocalContext.current
    val ui = remember { ctx.getSharedPreferences("ui", 0) }
    var section by remember { mutableStateOf(ui.getString("section", "")!!) }
    var group by remember { mutableStateOf(ui.getString("group", null)) }
    LaunchedEffect(section, group) { ui.edit().putString("section", section).putString("group", group).apply() }
    fun back() { if (group != null) group = null else section = "" }
    BackHandler(section != "") { back() }
    val tiles = listOf("songs" to "Canciones", "albums" to "Álbumes", "artists" to "Artistas",
        "new" to "Añadidas recientemente", "fav" to "Favoritos")
    fun key(s: Song) = if (section == "albums") s.album.ifBlank { "Sin álbum" } else s.artist
    Column(modifier.refocus(section + group)) {
        if (search != null) {
            BasicTextField(search, onSearch, Modifier.fillMaxWidth().padding(16.dp).border(1.dp, Color.Gray).padding(10.dp),
                textStyle = TextStyle(Color.White, 18.sp), cursorBrush = SolidColor(Color.White), singleLine = true)
            val found = songs.filter { (it.title + " " + it.artist).contains(search, true) }
            SongList(found, current, Modifier.weight(1f)) { play(found, it) }
        } else if (section == "") {
            Box(Modifier.fillMaxWidth().height(if (LocalConfiguration.current.screenWidthDp > 600) 90.dp else 170.dp)) {
                Image(painterResource(R.drawable.w_header), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Text("Mi música", Modifier.align(Alignment.BottomStart).padding(16.dp), fontSize = 32.sp)
            }
            val photos = listOf(R.drawable.w_t_songs, R.drawable.w_t_albums, R.drawable.w_t_artists, R.drawable.w_t_new, R.drawable.w_t_fav)
            val counts = remember(songs, favs) { listOf(songs.size, songs.map { it.album }.distinct().size, songs.map { it.artist }.distinct().size,
                songs.size, songs.count { it.uri in favs }) }
            LazyVerticalGrid(GridCells.Fixed(if (LocalConfiguration.current.screenWidthDp > 600) 5 else 3), contentPadding = PaddingValues(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(tiles.size) { i ->
                    Box(Modifier.aspectRatio(1f).border(1.dp, Color(0x55FFFFFF)).clickable { section = tiles[i].first }) {
                        Image(painterResource(photos[i]), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0x99000000)).padding(5.dp)) {
                            Text(if (tiles[i].first == "new") "Recientes" else tiles[i].second, fontSize = 13.sp, maxLines = 1)
                            Text("${counts[i]}", fontSize = 12.sp, color = Color.LightGray)
                        }
                    }
                }
            }
        } else {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Ico("back", 48.dp) { back() }
                Column {
                    Text("MI MÚSICA", fontSize = 12.sp)
                    Text(group ?: tiles.first { it.first == section }.second, fontSize = 22.sp, maxLines = 1)
                }
            }
            val grouped = section == "albums" || section == "artists"
            if (grouped && group == null) {
                val names = remember(songs, section) { songs.groupingBy { key(it) }.eachCount().toSortedMap(String.CASE_INSENSITIVE_ORDER).toList() }
                LazyColumn(Modifier.weight(1f)) {
                    itemsIndexed(names) { _, n ->
                        Column(Modifier.fillMaxWidth().clickable { group = n.first }.padding(16.dp, 8.dp)) {
                            Text(n.first, fontSize = 19.sp, maxLines = 1)
                            Text("Canciones: ${n.second}", fontSize = 14.sp)
                        }
                    }
                }
            } else {
                val list = when (section) {
                    "new" -> songs.sortedByDescending { it.added }
                    "fav" -> songs.filter { it.uri in favs }
                    "songs" -> songs
                    else -> songs.filter { key(it) == group }
                }
                SongList(list, current, Modifier.weight(1f)) { play(list, it) }
            }
        }
    }
}

@Composable
fun Transport(s: State, p: MediaController?) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Round("prev", 72.dp) { p?.seekToPrevious() }
            Round(if (s.playing) "pause" else "play", 94.dp) { p?.run { if (s.playing) pause() else play() } }
            Round("next", 72.dp) { p?.seekToNext() }
        }
        val f = if (s.dur > 0) (s.pos.toFloat() / s.dur).coerceIn(0f, 1f) else 0f
        Canvas(Modifier.fillMaxWidth().height(36.dp).pointerInput(p, s.dur) {
            detectTapGestures { p?.seekTo((it.x / size.width * s.dur).toLong()) }
        }.pointerInput(p, s.dur) {
            detectHorizontalDragGestures { ch, _ -> p?.seekTo((ch.position.x / size.width * s.dur).toLong().coerceIn(0, s.dur)) }
        }) {
            val y = size.height / 2
            val x = 10.dp.toPx() + f * (size.width - 20.dp.toPx())
            val h = 5.dp.toPx()
            drawLine(Color(0x99000000), Offset(0f, y + 2.dp.toPx()), Offset(size.width, y + 2.dp.toPx()), h)
            drawLine(Color(0x66FFFFFF), Offset(0f, y), Offset(size.width, y), h)
            drawLine(Brush.verticalGradient(listOf(Color.White, Color(0xFFB8BEC4)), y - h / 2, y + h / 2), Offset(0f, y), Offset(x, y), h)
            drawCircle(Color(0x665FA8B8), 14.dp.toPx(), Offset(x, y))
            drawCircle(Color(0xAA9FD0DC), 14.dp.toPx(), Offset(x, y), style = Stroke(2.dp.toPx()))
            drawCircle(Color.White, 5.dp.toPx(), Offset(x, y))
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text(time(s.pos)); Text(time(s.dur)) }
    }
}

@Composable
fun Info(song: Song?) {
    Row(Modifier.padding(12.dp).height(IntrinsicSize.Min)) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(Color(0xFFC030FF)))
        Column(Modifier.padding(start = 10.dp)) {
            Text(song?.title ?: "", fontSize = 34.sp, fontWeight = FontWeight.Light, maxLines = 1, modifier = Modifier.basicMarquee())
            Text(song?.artist ?: "", fontSize = 25.sp, fontWeight = FontWeight.Light, maxLines = 1)
            Text(song?.album ?: "", fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val artCache = object : android.util.LruCache<String, Bitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

fun art(c: Context, uri: String?, px: Int): Bitmap {
    val key = "$uri@$px"
    artCache.get(key)?.let { return it }
    val b = runCatching { c.contentResolver.loadThumbnail(Uri.parse(uri!!), Size(px, px), null) }.getOrNull()
        ?: Bitmap.createScaledBitmap(BitmapFactory.decodeResource(c.resources, R.drawable.w_unknown), px, px, true)
    artCache.put(key, b)
    return b
}

fun blur(src: Bitmap): Bitmap {
    val n = 120
    var a = IntArray(n * n)
    var o = IntArray(n * n)
    Bitmap.createScaledBitmap(src, n, n, true).getPixels(a, 0, n, 0, 0, n, n)
    repeat(6) {
        for (y in 0 until n) for (x in 0 until n) {
            var r = 0; var g = 0; var b = 0
            for (k in -4..4) {
                val c = a[y * n + (x + k).coerceIn(0, n - 1)]
                r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255
            }
            o[x * n + y] = android.graphics.Color.rgb(r / 9, g / 9, b / 9)
        }
        a = o.also { o = a }
    }
    return Bitmap.createBitmap(a, n, n, Bitmap.Config.ARGB_8888)
}

@Composable
fun Cover(song: Song?, m: Modifier, px: Int = 600) {
    val ctx = LocalContext.current
    val img by produceState<ImageBitmap?>(null, song?.uri) {
        value = withContext(Dispatchers.IO) { art(ctx, song?.uri, px).asImageBitmap() }
    }
    img?.let { Image(it, null, m, contentScale = ContentScale.Crop) } ?: Box(m)
}

@Composable
fun Reflection(song: Song?, m: Modifier) {
    Cover(song, m.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(Brush.verticalGradient(0f to Color(0x80000000), 0.2f to Color(0x40000000), 0.42f to Color.Transparent), blendMode = BlendMode.DstIn)
        }
        .graphicsLayer { scaleY = -1f })
}

@Composable
fun Flow(list: List<Song>, s: State, p: MediaController?, modifier: Modifier) {
    val pager = rememberPagerState { list.size }
    val dragged by pager.interactionSource.collectIsDraggedAsState()
    var byUser by remember { mutableStateOf(false) }
    if (dragged) byUser = true
    LaunchedEffect(s.index, list.size) { if (s.index < list.size && pager.currentPage != s.index) pager.animateScrollToPage(s.index) }
    LaunchedEffect(pager.settledPage) { if (byUser) { byUser = false; p?.seekTo(pager.settledPage, 0L) } }
    BoxWithConstraints(modifier.clipToBounds()) {
        val side = minOf(maxWidth * 0.78f, maxHeight * 0.76f)
        HorizontalPager(pager, pageSize = PageSize.Fixed(side), contentPadding = PaddingValues(start = 18.dp, end = maxWidth - side - 18.dp),
            pageSpacing = 0.dp) { i ->
            Column(Modifier.graphicsLayer {
                val o = ((i - pager.currentPage) - pager.currentPageOffsetFraction).coerceIn(-1f, 1f)
                val d = kotlin.math.abs(o)
                cameraDistance = 9f * density
                rotationY = if (o > 0) -52f * o else 65f * d
                scaleX = 1f - 0.28f * d; scaleY = scaleX
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (o > 0) 0f else 0.5f, 0.45f)
                alpha = if (o < 0) 1f - 0.65f * d else 1f
            }) {
                Cover(list.getOrNull(i), Modifier.size(side))
                Spacer(Modifier.height(6.dp))
                Reflection(list.getOrNull(i), Modifier.size(side))
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SongList(list: List<Song>, current: Song?, modifier: Modifier, onClick: (Int) -> Unit) {
    val state = rememberLazyListState(maxOf(list.indexOf(current) - 1, 0))
    LazyColumn(modifier.fillMaxWidth(), state) {
        itemsIndexed(list) { i, song ->
            Row(Modifier.fillMaxWidth().combinedClickable(onClick = { onClick(i) }, onLongClick = { DeleteAsk.song = song }).padding(12.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.w_grip), null, Modifier.size(16.dp, 30.dp), alpha = 0.5f)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Row {
                        if (song.uri == current?.uri) Text("▶ ", color = Color(0xFF66E020), fontSize = 14.sp)
                        Text(song.title, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(song.artist, fontSize = 14.sp, maxLines = 1)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Cover(song, Modifier.size(38.dp), 112)
                    Text(time(song.ms), fontSize = 14.sp)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x22FFFFFF)))
        }
    }
}
