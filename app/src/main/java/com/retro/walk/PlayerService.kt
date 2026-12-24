package com.retro.walk

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import org.json.JSONArray
import android.content.Context
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import com.google.common.util.concurrent.Futures

class PlayerService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val audio = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val player = ExoPlayer.Builder(this, object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf<AudioProcessor>(EqProcessor(), TeeAudioProcessor(Meter()))).build()
        }).setAudioAttributes(audio, true)
            .setHandleAudioBecomingNoisy(true).build()
        Eq.load(this)
        restore(player)
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(t: Timeline, reason: Int) = saveQueue(player)
            override fun onEvents(pl: Player, e: Player.Events) = savePosition(player)
        })
        ticker = object : Runnable {
            override fun run() {
                if (player.isPlaying) savePosition(player)
                handler.postDelayed(this, 3000)
            }
        }.also { handler.postDelayed(it, 3000) }
        session = MediaSession.Builder(this, player).setBitmapLoader(ArtLoader(this))
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>) =
                Futures.immediateFuture(items.map { it.buildUpon().setUri(it.mediaId).setMediaMetadata(withArt(it.mediaMetadata, it.mediaId)).build() }.toMutableList())
        }).build()
    }

    private val handler = Handler(Looper.getMainLooper())
    private var ticker: Runnable? = null
    private val store by lazy { getSharedPreferences("state", 0) }

    private fun saveQueue(p: Player) {
        if (p.mediaItemCount == 0) return
        val all = JSONArray()
        for (i in 0 until p.mediaItemCount) p.getMediaItemAt(i).let {
            val d = it.mediaMetadata
            all.put(JSONArray().put(it.mediaId).put("${d.title ?: ""}").put("${d.artist ?: ""}").put("${d.albumTitle ?: ""}"))
        }
        store.edit().putString("queue", all.toString()).apply()
    }

    private fun savePosition(p: Player) {
        if (p.mediaItemCount == 0) return
        store.edit().putInt("index", p.currentMediaItemIndex).putLong("pos", p.currentPosition)
            .putBoolean("shuffle", p.shuffleModeEnabled).putInt("repeat", p.repeatMode).apply()
    }

    private fun restore(p: Player) {
        runCatching {
            val all = JSONArray(store.getString("queue", "[]"))
            val items = (0 until all.length()).map {
                val x = all.getJSONArray(it)
                MediaItem.Builder().setMediaId(x.getString(0)).setUri(x.getString(0)).setMediaMetadata(
                    MediaMetadata.Builder().setTitle(x.getString(1)).setArtist(x.getString(2)).setAlbumTitle(x.getString(3)).build()).build()
            }
            if (items.isEmpty()) return
            p.shuffleModeEnabled = store.getBoolean("shuffle", false)
            p.repeatMode = store.getInt("repeat", Player.REPEAT_MODE_OFF)
            p.setMediaItems(items.map { it.buildUpon().setMediaMetadata(withArt(it.mediaMetadata, it.mediaId)).build() }, store.getInt("index", 0).coerceIn(0, items.size - 1), store.getLong("pos", 0))
            p.prepare()
        }
    }

    override fun onGetSession(info: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        ticker?.let { handler.removeCallbacks(it) }
        session?.run { savePosition(player); player.release(); release() }
        session = null
        super.onDestroy()
    }
}

// Mide el volumen de graves, medios y agudos para el visualizador, sin usar el micrófono
class Meter : TeeAudioProcessor.AudioBufferSink {
    private var low = 0f
    private var last = 0f
    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {}
    override fun handleBuffer(buffer: ByteBuffer) {
        val data = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val n = data.remaining()
        if (n == 0) return
        var b = 0f; var m = 0f; var h = 0f
        for (i in 0 until n) {
            val v = data.get(i) / 32768f
            low += (v - low) * 0.03f
            b += abs(low); m += abs(v - low); h += abs(v - last)
            last = v
        }
        Levels.bass = (b / n * 5f).coerceAtMost(1f)
        Levels.mid = (m / n * 5f).coerceAtMost(1f)
        Levels.high = (h / n * 6f).coerceAtMost(1f)
    }
}

private fun withArt(m: MediaMetadata, id: String) = m.buildUpon().setArtworkUri(Uri.parse(id)).build()

// Entrega la carátula de cada canción a la notificación
class ArtLoader(private val context: Context) : BitmapLoader {
    private val worker = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    override fun supportsMimeType(mimeType: String) = true
    override fun decodeBitmap(data: ByteArray) = worker.submit(Callable<Bitmap> { BitmapFactory.decodeByteArray(data, 0, data.size) })
    override fun loadBitmap(uri: Uri) = worker.submit(Callable<Bitmap> { art(context, uri.toString(), 600) })
}
