package com.retro.walk

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.*

// 5 bandas y Clear Bass (posición 5), en dB de -10 a +10
object Eq {
    val gains = FloatArray(6)
    @Volatile var version = 0
    fun load(c: Context) {
        val p = c.getSharedPreferences("eq", 0)
        for (i in 0..5) gains[i] = p.getFloat("g$i", 0f)
        version++
    }
    fun save(c: Context) {
        val e = c.getSharedPreferences("eq", 0).edit()
        for (i in 0..5) e.putFloat("g$i", gains[i])
        e.apply()
    }
}

class EqProcessor : BaseAudioProcessor() {
    private var seen = -1
    private var filters = emptyList<FloatArray>()
    private var memory = Array(0) { FloatArray(24) }
    private var volume = 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat) =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    private fun update() {
        seen = Eq.version
        val rate = inputAudioFormat.sampleRate.toFloat()
        val list = mutableListOf<FloatArray>()
        listOf(400f, 1000f, 2500f, 6300f, 16000f).forEachIndexed { i, f ->
            val db = Eq.gains[i]
            if (db != 0f && f < rate * 0.45f) {
                val a = 10f.pow(db / 40f)
                val w = 2f * PI.toFloat() * f / rate
                val alpha = sin(w) / 2f
                val a0 = 1 + alpha / a
                list += floatArrayOf((1 + alpha * a) / a0, -2 * cos(w) / a0, (1 - alpha * a) / a0, -2 * cos(w) / a0, (1 - alpha / a) / a0)
            }
        }
        val bass = Eq.gains[5]
        if (bass != 0f) {
            val a = 10f.pow(bass / 40f)
            val w = 2f * PI.toFloat() * 120f / rate
            val k = 2 * sqrt(a) * sin(w) / 2f * sqrt(2f)
            val c = cos(w)
            val a0 = (a + 1) + (a - 1) * c + k
            list += floatArrayOf(a * ((a + 1) - (a - 1) * c + k) / a0, 2 * a * ((a - 1) - (a + 1) * c) / a0,
                a * ((a + 1) - (a - 1) * c - k) / a0, -2 * ((a - 1) + (a + 1) * c) / a0, ((a + 1) + (a - 1) * c - k) / a0)
        }
        filters = list
        // baja un poco el volumen para que no sature al subir bandas
        volume = 10f.pow(-Eq.gains.max().coerceAtLeast(0f) * 0.6f / 20f)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (seen != Eq.version) update()
        val channels = inputAudioFormat.channelCount
        if (memory.size != channels) memory = Array(channels) { FloatArray(24) }
        val out = replaceOutputBuffer(inputBuffer.remaining())
        var ch = 0
        while (inputBuffer.remaining() >= 2) {
            var x = inputBuffer.short * volume
            val m = memory[ch]
            for (i in filters.indices) {
                val f = filters[i]
                val y = f[0] * x + m[i * 2]
                m[i * 2] = f[1] * x - f[3] * y + m[i * 2 + 1]
                m[i * 2 + 1] = f[2] * x - f[4] * y
                x = y
            }
            out.putShort(x.coerceIn(-32768f, 32767f).toInt().toShort())
            ch = (ch + 1) % channels
        }
        out.flip()
    }

    override fun onFlush() { memory = Array(0) { FloatArray(24) }; seen = -1 }
}

private val presets = listOf(
    "Plano" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f), "Bajos" to floatArrayOf(3f, 0f, 0f, 0f, 0f, 7f),
    "Rock" to floatArrayOf(4f, 1f, -2f, 2f, 4f, 3f), "Pop" to floatArrayOf(-1f, 3f, 4f, 1f, -1f, 1f),
    "Voz" to floatArrayOf(-2f, 3f, 5f, 2f, -1f, -3f))

@Composable
fun EqualizerScreen(close: () -> Unit) {
    val ctx = LocalContext.current
    var g by remember { mutableStateOf(Eq.gains.toList()) }
    fun apply(values: List<Float>) {
        g = values
        values.forEachIndexed { i, v -> Eq.gains[i] = v }
        Eq.version++
        Eq.save(ctx)
    }
    fun set(i: Int, v: Float) = apply(g.toMutableList().also { it[i] = v.roundToInt().coerceIn(-10, 10).toFloat() })
    val preset = presets.indexOfFirst { it.second.toList() == g }
    fun move(d: Int) = apply(presets[((if (preset < 0) 0 else preset + d) + presets.size) % presets.size].second.toList())
    val blue = Color(0xFF3FB4FF)
    BackHandler { close() }
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF34343A), Color(0xFF0C0C0E))))
        .pointerInput(Unit) { detectTapGestures { } }.displayCutoutPadding()) {
        Row(Modifier.fillMaxWidth().glass().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico("back", 36.dp) { close() }
            Text("Ecualizador", fontSize = 19.sp, color = Color.White)
        }
        Row(Modifier.fillMaxWidth().background(Color(0xFF12303A)).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (preset < 0) "Personalizado" else presets[preset].first, Modifier.weight(1f), color = blue, fontSize = 22.sp)
            Text("‹", Modifier.clickable { move(-1) }.padding(14.dp, 4.dp), color = blue, fontSize = 30.sp)
            Text("›", Modifier.clickable { move(1) }.padding(14.dp, 4.dp), color = blue, fontSize = 30.sp)
        }
        Row(Modifier.weight(1f).fillMaxWidth().padding(16.dp, 10.dp)) {
            listOf("0.4", "1.0", "2.5", "6.3", "16 kHz").forEachIndexed { i, label ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text((if (g[i] > 0) "+" else "") + g[i].toInt(), color = blue, fontSize = 13.sp)
                    Canvas(Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
                        detectVerticalDragGestures { ch, _ -> set(i, 10 - 20 * ch.position.y / size.height) }
                    }.pointerInput(Unit) { detectTapGestures { set(i, 10 - 20 * it.y / size.height) } }) {
                        val mid = size.width / 2
                        for (n in 0..10) drawLine(Color(if (n == 5) 0xFFDDDDDD else 0xFF5A5A60),
                            Offset(mid - 22.dp.toPx(), size.height * n / 10), Offset(mid + 22.dp.toPx(), size.height * n / 10), 2f)
                        drawLine(Color.Black, Offset(mid, 0f), Offset(mid, size.height), 8.dp.toPx(), StrokeCap.Round)
                        val y = size.height * (10 - g[i]) / 20
                        val knob = Size(40.dp.toPx(), 24.dp.toPx())
                        val at = Offset(mid - knob.width / 2, y - knob.height / 2)
                        drawRoundRect(Brush.verticalGradient(listOf(Color(0xFF77777E), Color(0xFF222226)), at.y, at.y + knob.height), at, knob, CornerRadius(5f))
                        drawLine(blue, Offset(at.x + 3, y), Offset(at.x + knob.width - 3, y), 3.dp.toPx())
                    }
                    Text(label, color = Color.Gray, fontSize = 12.sp)
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(Color(0xFF242428)).padding(24.dp, 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text((if (g[5] > 0) "+" else "") + g[5].toInt(), Modifier.glass().padding(18.dp, 2.dp), color = blue, fontSize = 22.sp)
            Canvas(Modifier.fillMaxWidth().height(52.dp).pointerInput(Unit) {
                detectHorizontalDragGestures { ch, _ -> set(5, 20 * ch.position.x / size.width - 10) }
            }.pointerInput(Unit) { detectTapGestures { set(5, 20 * it.x / size.width - 10) } }) {
                val y = size.height * 0.4f
                drawLine(Color.Black, Offset(0f, y), Offset(size.width, y), 9.dp.toPx(), StrokeCap.Round)
                for (n in 0..10) drawLine(Color.Gray, Offset(size.width * n / 10, y + 12.dp.toPx()), Offset(size.width * n / 10, size.height), 2f)
                val x = size.width * (g[5] + 10) / 20
                drawCircle(Brush.verticalGradient(listOf(Color.White, Color(0xFF80858C))), 17.dp.toPx(), Offset(x, y))
                drawLine(blue, Offset(x, y - 14.dp.toPx()), Offset(x, y + 14.dp.toPx()), 5.dp.toPx())
            }
            Text("CLEAR BASS", Modifier.align(Alignment.End), color = Color.White, fontSize = 13.sp)
        }
    }
}
