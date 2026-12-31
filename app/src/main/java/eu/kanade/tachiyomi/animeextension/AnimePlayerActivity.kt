package eu.kanade.tachiyomi.animeextension

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Posisi tonton per episode. Nilai dalam milidetik; 0 belum ditonton, -1 sudah selesai. */
object WatchProgress {
    // Dibaca di Compose supaya daftar episode ikut diperbarui
    private var version by mutableIntStateOf(0)

    private fun preferences(context: Context) =
        context.getSharedPreferences("anime_progress", Context.MODE_PRIVATE)

    fun read(context: Context, key: String): Long {
        version
        return preferences(context).getLong(key, 0L)
    }

    fun save(context: Context, key: String, position: Long, duration: Long) {
        if (duration <= 0 || position <= 0) return
        val value = if (position >= duration * 9 / 10) -1L else position
        preferences(context).edit().putLong(key, value).apply()
        version++
    }
}

private class PlayerRequest(
    val video: Video,
    val headers: Map<String, String>,
    val client: OkHttpClient,
    val title: String,
    val key: String,
)

private fun subtitleMime(url: String) = when (url.substringBefore('?').substringAfterLast('.').lowercase()) {
    "srt" -> MimeTypes.APPLICATION_SUBRIP
    "ass", "ssa" -> MimeTypes.TEXT_SSA
    else -> MimeTypes.TEXT_VTT
}

class AnimePlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private var key: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val current = request ?: return finish()
        key = current.key

        val http = OkHttpDataSource.Factory(current.client).setDefaultRequestProperties(current.headers)
        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        player = exo

        val view = PlayerView(this)
        view.player = exo
        view.keepScreenOn = true
        view.setShowSubtitleButton(true)
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
        setContentView(view)
        WindowCompat.getInsetsController(window, view).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        val url = current.video.videoUrl
        val item = MediaItem.Builder()
            .setUri(url)
            .setSubtitleConfigurations(
                current.video.subtitleTracks.map {
                    MediaItem.SubtitleConfiguration.Builder(it.url.toUri())
                        .setMimeType(subtitleMime(it.url))
                        .setLabel(it.lang)
                        .build()
                },
            )
        if (url.contains(".m3u8")) item.setMimeType(MimeTypes.APPLICATION_M3U8)
        if (url.contains(".mpd")) item.setMimeType(MimeTypes.APPLICATION_MPD)

        exo.addListener(
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    val text = "Gagal memutar: ${error.errorCodeName}"
                    Toast.makeText(this@AnimePlayerActivity, text, Toast.LENGTH_LONG).show()
                }
            },
        )
        exo.setMediaItem(item.build(), WatchProgress.read(this, current.key).coerceAtLeast(0L))
        exo.prepare()
        exo.playWhenReady = true
        Toast.makeText(this, current.title, Toast.LENGTH_SHORT).show()
    }

    override fun onPause() {
        val exo = player
        val current = key
        if (exo != null && current != null) {
            WatchProgress.save(this, current, exo.currentPosition, exo.duration)
            exo.pause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }

    companion object {
        private var request: PlayerRequest? = null

        fun start(context: Context, source: AnimeSource, video: Video, title: String, key: String) {
            check(!video.usesHttpServer()) { "Video ini butuh server lokal, belum didukung" }
            val http = source as? AnimeHttpSource
            // Tanpa batas waktu total, agar video panjang tidak terputus
            val client = (http?.client ?: OkHttpClient()).newBuilder()
                .callTimeout(0, TimeUnit.SECONDS)
                .build()
            val headers = (video.headers ?: http?.headers)?.toMap().orEmpty()
            request = PlayerRequest(video, headers, client, title, key)
            context.startActivity(Intent(context, AnimePlayerActivity::class.java))
        }
    }
}
