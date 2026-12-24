package com.retro.walk

import android.content.Context
import android.opengl.GLES20 as GL
import android.opengl.GLSurfaceView
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

// Panel de vidrio negro con brillo arriba, igual que el menú de 3 puntos
fun Modifier.glass() = this.background(Color(0xD0000000))
    .background(Brush.verticalGradient(listOf(Color(0x66FFFFFF), Color(0x11FFFFFF), Color.Transparent), 0f, 140f))
    .border(1.dp, Color(0x55FFFFFF))

object Notice {
    var text by mutableStateOf("")
    var count by mutableIntStateOf(0)
}

@Composable
fun NoticeBox(modifier: Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Notice.count) {
        if (Notice.count > 0) { visible = true; delay(1800); visible = false }
    }
    AnimatedVisibility(visible, modifier, enter = fadeIn(tween(280)), exit = fadeOut(tween(450))) {
        Text(Notice.text, Modifier.padding(24.dp).glass().padding(22.dp, 14.dp), color = Color.White)
    }
}

// Las ondas van en su propia capa (30 cuadros por segundo) para no redibujar toda la app
@Composable
fun WaveLayer() {
    val t = produceState(0f) { while (true) { delay(33); value += 0.033f } }
    Canvas(Modifier.fillMaxSize().graphicsLayer { }) { waves(t.value) }
}

fun DrawScope.pspBars(levels: FloatArray) {
    val columns = levels.size
    val rows = 9
    val cw = size.width / columns
    val rh = size.height * 0.6f / rows
    for (i in 0 until columns) for (r in 0 until rows) {
        val on = r < (levels[i] * rows).toInt().coerceAtLeast(1)
        val c = if (r >= 8) Color(0xFFFF4A3D) else if (r >= 5) Color(0xFFFFA726) else Color(0xFF6FE6FF)
        val side = minOf(cw * 0.66f, rh * 0.78f)
        val at = Offset(i * cw + (cw - side) / 2, size.height * 0.8f - (r + 1) * rh)
        if (on) {
            for (g in 3 downTo 1) {
                val grow = side * 0.12f * g
                drawRect(c.copy(alpha = 0.3f / g), at - Offset(grow, grow), Size(side + grow * 2, side + grow * 2))
            }
            drawRect(Brush.verticalGradient(listOf(Color.White, c, c), at.y, at.y + side), at, Size(side, side))
            drawRect(Color.White.copy(alpha = 0.55f), at + Offset(side * 0.15f, side * 0.1f), Size(side * 0.7f, side * 0.3f))
        } else drawRect(c.copy(alpha = 0.12f), at, Size(side, side))
    }
}

// Cinta de PS Vita: usa el vertex shader original (assets/twist.vert)
class RibbonView(context: Context, @Volatile var tint: Color) : GLSurfaceView(context), GLSurfaceView.Renderer {
    private val nx = 120
    private val ny = 48
    private val points = ByteBuffer.allocateDirect(nx * ny * 6 * 2 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var program = 0
    private var time = 0f
    private var width_ = 1
    private var height_ = 1

    init {
        for (x in 0 until nx) for (y in 0 until ny) {
            for ((a, b) in listOf(0 to 0, 1 to 0, 0 to 1, 0 to 1, 1 to 0, 1 to 1)) {
                points.put((x + a) / nx.toFloat()); points.put((y + b) / ny.toFloat())
            }
        }
        setEGLContextClientVersion(2)
        setRenderer(this)
    }

    private fun shader(type: Int, code: String) = GL.glCreateShader(type).also {
        GL.glShaderSource(it, code); GL.glCompileShader(it)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val vertex = context.assets.open("twist.vert").bufferedReader().readText()
            .replace("precision lowp float;", "precision highp float;")
        val fragment = """
            precision mediump float;
            uniform vec3 tint;
            varying vec3 v_Normal;
            varying float v_Pos;
            varying float v_PosY;
            varying float v_Alpha;
            void main() {
                if (v_Alpha < 0.0) discard;
                float edge = clamp(abs(v_Normal.z * -1.5 + 1.5), 0.0, 1.4);
                float shine = pow(min(edge, 1.0), 4.0);
                float a = (0.38 + shine * 0.6) * v_Pos * min(v_PosY * 5.0, 1.0);
                gl_FragColor = vec4(mix(tint, vec3(0.9, 0.97, 1.0), shine * 0.8), a);
            }
        """
        program = GL.glCreateProgram()
        GL.glAttachShader(program, shader(GL.GL_VERTEX_SHADER, vertex))
        GL.glAttachShader(program, shader(GL.GL_FRAGMENT_SHADER, fragment))
        GL.glLinkProgram(program)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width_ = w; height_ = h; GL.glViewport(0, 0, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        time += 0.016f
        // fondo azul en degradado, dibujado en franjas
        GL.glDisable(GL.GL_SCISSOR_TEST)
        GL.glEnable(GL.GL_SCISSOR_TEST)
        val bands = 96
        for (i in 0 until bands) {
            val f = i / (bands - 1f)
            val y = height_ * i / bands
            GL.glScissor(0, y, width_, height_ * (i + 1) / bands - y)
            val k = 0.08f + 0.6f * f
            GL.glClearColor(tint.red * k, tint.green * k, tint.blue * k, 1f)
            GL.glClear(GL.GL_COLOR_BUFFER_BIT)
        }
        GL.glDisable(GL.GL_SCISSOR_TEST)
        GL.glUseProgram(program)
        fun at(name: String) = GL.glGetUniformLocation(program, name)
        GL.glUniform1f(at("aspect_ratio"), width_ / height_.toFloat())
        GL.glUniform1f(at("brightness"), 0.9f)
        GL.glUniform1f(at("scale"), 1f)
        GL.glUniform2f(at("lrsum"), time * 0.003f, 0f)
        GL.glUniform4f(at("offset"), time * 0.0006f, time * 0.0004f, time * 0.0005f, 0f)
        GL.glUniform3f(at("tint"), tint.red, tint.green, tint.blue)
        GL.glEnable(GL.GL_BLEND); GL.glBlendFunc(GL.GL_SRC_ALPHA, GL.GL_ONE)
        val line = GL.glGetAttribLocation(program, "linedata")
        if (line < 0) return
        points.position(0)
        GL.glEnableVertexAttribArray(line)
        GL.glVertexAttribPointer(line, 2, GL.GL_FLOAT, false, 0, points)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, nx * ny * 6)
    }
}
