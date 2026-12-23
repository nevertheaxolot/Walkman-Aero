package com.retro.walk

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.media3.session.MediaController
import kotlinx.coroutines.*
import java.nio.charset.Charset
import kotlin.math.*

object Levels {
    @Volatile var bass = 0f
    @Volatile var mid = 0f
    @Volatile var high = 0f
}

// Se oscurece y el contenido aparece rápido al cambiar de apartado
fun Modifier.refocus(key: Any?): Modifier = composed {
    val a = remember { Animatable(0f) }
    LaunchedEffect(key) { a.snapTo(0f); delay(60); a.animateTo(1f, tween(220)) }
    this.graphicsLayer { alpha = a.value }
}

// Ondas al estilo del fondo clásico de PSP: capas claras mezcladas en modo Overlay
fun DrawScope.waves(t: Float, boost: Float = 0f) {
    val w = size.width; val h = size.height
    for (k in 0..2) {
        val path = Path()
        for (i in 0..48) {
            val x = w * i / 48
            val y = h * (0.52f + k * 0.07f) + sin(i * 0.085f + t * (0.45f + k * 0.17f) + k * 2.1f) * h * (0.07f + boost * 0.1f) +
                sin(i * 0.19f - t * 0.3f + k) * h * 0.025f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val crest = Path().apply { addPath(path) }
        path.lineTo(w, h); path.lineTo(0f, h); path.close()
        drawPath(path, Brush.verticalGradient(listOf(Color(0x99FFFFFF), Color(0x11FFFFFF)), h * 0.42f, h * 0.85f), blendMode = BlendMode.Overlay)
        drawPath(crest, Color(0x66FFFFFF), style = Stroke(2f), blendMode = BlendMode.Overlay)
    }
}

fun Modifier.psWave(): Modifier = composed {
    val t = produceState(0f) { while (true) withFrameNanos { value = (it % 1_000_000_000_000L) / 1e9f } }
    this.drawBehind { waves(t.value) }
}

fun coverColor(b: Bitmap): Color {
    val small = Bitmap.createScaledBitmap(b.copy(Bitmap.Config.ARGB_8888, false), 32, 32, true)
    val weight = FloatArray(24); val hue = FloatArray(24); val sat = FloatArray(24)
    val hsv = FloatArray(3)
    for (x in 0 until 32) for (y in 0 until 32) {
        android.graphics.Color.colorToHSV(small.getPixel(x, y), hsv)
        if (hsv[1] < 0.2f || hsv[2] < 0.2f) continue
        val i = (hsv[0] / 15).toInt().coerceIn(0, 23)
        val w = hsv[1] * hsv[2]
        weight[i] += w; hue[i] += hsv[0] * w; sat[i] += hsv[1] * w
    }
    val i = weight.indices.maxByOrNull { weight[it] }!!
    if (weight[i] < 4f) return Color(0xFF5A6670)
    return Color(android.graphics.Color.HSVToColor(floatArrayOf(hue[i] / weight[i], (sat[i] / weight[i]).coerceIn(0.6f, 0.95f), 0.6f)))
}

// Letra incrustada en el MP3 (etiqueta ID3 USLT)
fun embeddedLyrics(c: Context, uri: String): String = runCatching {
    c.contentResolver.openInputStream(Uri.parse(uri))!!.use { stream ->
        val input = java.io.DataInputStream(stream)
        val h = ByteArray(10); input.readFully(h)
        if (String(h, 0, 3) != "ID3") return ""
        fun safe(a: ByteArray, o: Int) = (0..3).fold(0) { n, k -> (n shl 7) or (a[o + k].toInt() and 127) }
        fun plain(a: ByteArray, o: Int) = (0..3).fold(0) { n, k -> (n shl 8) or (a[o + k].toInt() and 255) }
        val tag = ByteArray(safe(h, 6).coerceAtMost(8_000_000)); input.readFully(tag)
        var p = 0
        while (p + 10 < tag.size && tag[p].toInt() != 0) {
            val size = if (h[3].toInt() == 4) safe(tag, p + 4) else plain(tag, p + 4)
            if (size <= 0 || p + 10 + size > tag.size) break
            if (String(tag, p, 4) == "USLT") {
                val body = tag.copyOfRange(p + 10, p + 10 + size)
                val enc = body[0].toInt()
                val step = if (enc == 1 || enc == 2) 2 else 1
                var q = 4
                while (q + step <= body.size && !(body[q].toInt() == 0 && (step == 1 || body[q + 1].toInt() == 0))) q += step
                val from = (q + step).coerceAtMost(body.size)
                val cs = listOf("ISO-8859-1", "UTF-16", "UTF-16BE", "UTF-8")[enc]
                return String(body, from, body.size - from, Charset.forName(cs)).trim('\u0000', ' ', '\n')
            }
            p += 10 + size
        }
        ""
    }
}.getOrDefault("")

fun parseLrc(text: String): List<Pair<Long, String>> {
    val stamp = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)]")
    return text.lines().flatMap { line ->
        val words = stamp.replace(line, "").trim()
        stamp.findAll(line).map {
            (it.groupValues[1].toLong() * 60000 + (it.groupValues[2].toDouble() * 1000).toLong()) to words
        }.toList()
    }.sortedBy { it.first }
}

@Composable
fun VisualizerScreen(song: Song?, s: State, p: MediaController?, close: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val store = remember { ctx.getSharedPreferences("visual", 0) }
    var style by remember { mutableIntStateOf(store.getInt("style", 0)) }
    var lyrics by remember { mutableStateOf(store.getBoolean("lyrics", false)) }
    var panel by remember { mutableStateOf(true) }
    var loaded by remember { mutableIntStateOf(0) }
    val text by produceState("", song?.uri, loaded) {
        value = withContext(Dispatchers.IO) {
            val u = song?.uri ?: return@withContext ""
            store.getString(u, null) ?: embeddedLyrics(ctx, u)
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        val u = song?.uri
        if (file != null && u != null) runCatching {
            val t = ctx.contentResolver.openInputStream(file)!!.bufferedReader().use { it.readText() }
            store.edit().putString(u, t.take(100_000)).apply()
            loaded++
        }
    }
    BackHandler { close() }
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    val time by produceState(0f) { while (true) withFrameNanos { value = (it % 1_000_000_000_000L) / 1e9f } }
    val smooth = remember { floatArrayOf(0f, 0f, 0f) }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico("back", 40.dp) { close() }
            Text(listOf("Ondas XMB", "Barras PSP", "Burbujas Vita")[style], Modifier.weight(1f), fontSize = 18.sp)
            Text("Letra", Modifier.clickable { lyrics = !lyrics; store.edit().putBoolean("lyrics", lyrics).apply() }.padding(10.dp),
                color = if (lyrics) Color(0xFF7FE8FF) else Color.Gray)
        }
        Box(Modifier.weight(1f).fillMaxWidth().clickable { style = (style + 1) % 3; store.edit().putInt("style", style).apply() }) {
            Canvas(Modifier.fillMaxSize()) {
                val t = time
                val now = floatArrayOf(Levels.bass, Levels.mid, Levels.high)
                for (i in 0..2) smooth[i] += ((if (s.playing) now[i] else 0f) - smooth[i]) * 0.2f
                val (bass, mid, high) = Triple(smooth[0], smooth[1], smooth[2])
                val w = size.width; val h = size.height
                drawRect(Brush.verticalGradient(listOf(Color.Black, Color(0xFF04324A), Color(0xFF0A7E9E), Color.Black)))
                fun bubble(x: Float, y: Float, r: Float, c: Color) {
                    drawCircle(Brush.radialGradient(listOf(c.copy(alpha = 0.1f), c.copy(alpha = 0.55f)), Offset(x, y), r), r, Offset(x, y))
                    drawCircle(Color.White.copy(alpha = 0.5f), r, Offset(x, y), style = Stroke(2f))
                    drawOval(Color.White.copy(alpha = 0.65f), Offset(x - r * .55f, y - r * .8f), Size(r * 1.1f, r * .5f))
                }
                when (style) {
                    0 -> {
                        waves(t, bass)
                        for (i in 0..50) {
                            val x = (i * 97.3f + t * (10 + i % 7 * 4)) % w
                            val y = h * .55f + sin(i * 12.9f + t * .4f) * h * .3f
                            drawCircle(Color.White.copy(alpha = 0.25f + high * .7f), 2f + i % 3 + high * 5, Offset(x, y))
                        }
                    }
                    1 -> {
                        val n = 20
                        val bw = w / n
                        for (i in 0 until n) {
                            val level = if (i < 6) bass else if (i < 14) mid else high
                            val v = (level * (0.65f + 0.35f * sin(t * 7 + i * 1.7f))).coerceIn(0.02f, 1f)
                            val bh = h * .6f * v
                            val at = Offset(i * bw + 3, h * .7f - bh)
                            drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFE6FFB0), Color(0xFF2ECC40), Color(0xFF0077AA)), at.y, h * .7f),
                                at, Size(bw - 6, bh), androidx.compose.ui.geometry.CornerRadius(6f))
                            drawRect(Color.White.copy(alpha = 0.35f), at, Size((bw - 6) / 2.5f, bh))
                            drawRect(Brush.verticalGradient(listOf(Color(0x6633DDAA), Color.Transparent), h * .71f, h * .71f + bh * .5f),
                                Offset(at.x, h * .71f), Size(bw - 6, bh * .5f))
                        }
                    }
                    else -> {
                        val colors = listOf(Color(0xFF39C6FF), Color(0xFF8CF04A), Color(0xFFFF6FD0), Color(0xFFFFC53D))
                        for (i in 0..17) {
                            val r = w * (.04f + (i % 5) * .015f) * (1f + (if (i % 2 == 0) bass else mid) * .9f)
                            val y = h - ((t * (25 + i % 6 * 9) + i * 173f) % (h + r * 2)) + r
                            val x = (i * .618f % 1f) * w + sin(t * .7f + i) * w * .05f
                            bubble(x, y, r, colors[i % 4])
                        }
                    }
                }
                drawOval(Brush.verticalGradient(listOf(Color(0x55FFFFFF), Color.Transparent), 0f, h * .22f),
                    Offset(-w * .25f, -h * .2f), Size(w * 1.5f, h * .42f))
            }
            if (lyrics) {
                val lines = remember(text) { parseLrc(text) }
                Column(Modifier.fillMaxSize().background(Color(0x66000000)).padding(16.dp),
                    Arrangement.Center, Alignment.CenterHorizontally) {
                    if (lines.isNotEmpty()) {
                        val i = lines.indexOfLast { it.first <= s.pos }
                        for (k in i - 2..i + 2) Text(lines.getOrNull(k)?.second ?: " ", textAlign = TextAlign.Center,
                            fontSize = if (k == i) 24.sp else 16.sp, color = if (k == i) Color.White else Color.LightGray,
                            modifier = Modifier.padding(5.dp))
                    } else if (text.isNotBlank()) {
                        Text(text, Modifier.weight(1f).verticalScroll(rememberScrollState()), textAlign = TextAlign.Center, fontSize = 17.sp)
                    } else Text("Esta canción no trae letra")
                    Text("Cargar archivo .lrc", Modifier.clickable { pick.launch(arrayOf("*/*")) }.padding(12.dp), color = Color(0xFF7FE8FF))
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(Color(0xFF101010))) {
            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(song, Modifier.size(58.dp), 180)
                Box(Modifier.padding(horizontal = 10.dp).size(3.dp, 56.dp).background(Color(0xFFC030FF)))
                Column(Modifier.weight(1f)) {
                    Text(song?.title ?: "", fontSize = 18.sp, maxLines = 1)
                    Text(song?.artist ?: "", fontSize = 14.sp, maxLines = 1)
                    Text(song?.album ?: "", fontSize = 12.sp, maxLines = 1, color = Color.Gray)
                }
                Text(if (panel) "⌄" else "⌃", Modifier.clickable { panel = !panel }.padding(12.dp), fontSize = 26.sp)
            }
            if (panel) Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                Round("prev", 56.dp) { p?.seekToPrevious() }
                Round(if (s.playing) "pause" else "play", 70.dp) { p?.run { if (s.playing) pause() else play() } }
                Round("next", 56.dp) { p?.seekToNext() }
            }
        }
    }
}
