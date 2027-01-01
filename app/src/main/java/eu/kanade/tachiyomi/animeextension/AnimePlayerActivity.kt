package eu.kanade.tachiyomi.animeextension

import mihon.app.di.appGraph
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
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
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegateImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Posisi tonton per episode. Nilai dalam milidetik; 0 belum ditonton, -1 sudah selesai. */
object WatchProgress {
    // Dibaca di Compose supaya daftar episode ikut diperbarui
    private var version by mutableIntStateOf(0)

    private fun preferences(context: Context) =
        context.getSharedPreferences("anime_progress", Context.MODE_PRIVATE)

    fun refresh() {
        version++
    }

    fun read(context: Context, key: String): Long {
        version
        return preferences(context).getLong(key, 0L)
    }

    fun save(context: Context, key: String, position: Long, duration: Long) {
        if (duration <= 0 || position <= 0) return
        if (context.appGraph.basePreferences.incognitoMode.get()) return
        val value = if (position >= duration * 9 / 10) -1L else position
        preferences(context).edit().putLong(key, value).apply()
        version++
    }
}

private class PlayerRequest(val queue: PlayQueue, val video: Video, val label: String)

private const val STATE_KEY = "anime_player"

@Serializable
private class SavedEpisode(
    val url: String,
    val name: String,
    val number: Float,
    val date: Long,
    val scanlator: String?,
    val memo: JsonObject,
) {
    fun toSEpisode() = SEpisode.create().also {
        it.url = url
        it.name = name
        it.episode_number = number
        it.date_upload = date
        it.scanlator = scanlator
        it.memo = memo
    }
}

private fun SEpisode.toSaved() = SavedEpisode(url, name, episode_number, date_upload, scanlator, memo)

/** Cukup untuk menyusun ulang pemutar; link videonya dicari lagi karena bisa kedaluwarsa. */
@Serializable
private class PlayerState(val anime: SavedAnime, val episodes: List<SavedEpisode>, val label: String)

private fun subtitleMime(url: String) = when (url.substringBefore('?').substringAfterLast('.').lowercase()) {
    "srt" -> MimeTypes.APPLICATION_SUBRIP
    "ass", "ssa" -> MimeTypes.TEXT_SSA
    else -> MimeTypes.TEXT_VTT
}

class AnimePlayerActivity :
    ComponentActivity(),
    SecureActivityDelegate by SecureActivityDelegateImpl() {

    private var player: ExoPlayer? = null
    private var http: OkHttpDataSource.Factory? = null
    private var queue: PlayQueue? = null
    private var nextButton: Button? = null
    private var label = ""
    private var switching = false

    init {
        // Kunci aplikasi dan layar aman
        registerSecureActivity(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Saat dibuat ulang, request tidak cocok lagi dengan episode terakhir atau hilang bersama prosesnya
        val current = request?.takeIf { savedInstanceState == null }
        if (current != null) {
            queue = current.queue
            showPlayer(current.queue.source)
            play(current.video, current.label, autoPlay = true)
            return
        }
        val saved = savedInstanceState?.getString(STATE_KEY) ?: return finish()
        lifecycleScope.launch { resume(saved) }
    }

    private suspend fun resume(saved: String) {
        try {
            val state = Json.decodeFromString<PlayerState>(saved)
            val source = AnimeExtensionLoader.load(this)
                .flatMap { it.sources }
                .firstOrNull { it.id == state.anime.sourceId }
            val restored = PlayQueue(source, state.anime, state.episodes.map { it.toSEpisode() }, 0)
            queue = restored
            label = state.label
            val local = AnimeDownloads.localVideo(this, restored.progressKey)
            val (video, videoLabel) = if (local != null) local to state.label else stream(source, restored.episode)
            showPlayer(source)
            // Mulai dalam keadaan jeda, supaya tidak tiba-tiba bersuara saat aplikasi dibuka lagi
            play(video, videoLabel, autoPlay = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            toast("Gagal: ${e.message ?: e.javaClass.simpleName}")
            finish()
        }
    }

    private fun showPlayer(source: AnimeSource?) {
        // Tanpa batas waktu total, agar video panjang tidak terputus
        val client = ((source as? AnimeHttpSource)?.client ?: OkHttpClient()).newBuilder()
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
        val factory = OkHttpDataSource.Factory(client)
        http = factory
        val movieAudio = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, factory)))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            // Berbagi fokus audio dengan aplikasi lain, dan jeda saat headset dicabut
            .setAudioAttributes(movieAudio, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player = exo

        val button = Button(this)
        button.text = "Episode berikutnya"
        button.visibility = View.GONE
        button.setOnClickListener { playNext() }
        nextButton = button

        val view = PlayerView(this)
        view.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                button.visibility = if (queue?.nextIndex() == null) View.GONE else visibility
            },
        )
        view.player = exo
        view.keepScreenOn = true
        view.setShowSubtitleButton(true)
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)

        val corner = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END,
        )
        corner.setMargins(0, 48, 48, 0)
        val root = FrameLayout(this)
        root.addView(view)
        root.addView(button, corner)
        setContentView(root)
        WindowCompat.getInsetsController(window, root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        exo.addListener(
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    toast("Gagal memutar: ${error.errorCodeName}")
                    forgetCurrent()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) playNext()
                }
            },
        )

        // Disimpan berkala juga, supaya posisi tidak hilang kalau aplikasi crash saat memutar
        lifecycleScope.launch {
            while (true) {
                delay(5_000)
                if (exo.isPlaying) saveProgress()
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun play(video: Video, videoLabel: String, autoPlay: Boolean) {
        val exo = player ?: return
        val current = queue ?: return
        label = videoLabel
        val headers = video.headers ?: (current.source as? AnimeHttpSource)?.headers
        http?.setDefaultRequestProperties(headers?.toMap().orEmpty())

        val url = video.videoUrl
        val item = MediaItem.Builder()
            .setUri(url)
            .setSubtitleConfigurations(
                video.subtitleTracks.map {
                    MediaItem.SubtitleConfiguration.Builder(it.url.toUri())
                        .setMimeType(subtitleMime(it.url))
                        .setLabel(it.lang)
                        .build()
                },
            )
        if (url.contains(".m3u8")) item.setMimeType(MimeTypes.APPLICATION_M3U8)
        if (url.contains(".mpd")) item.setMimeType(MimeTypes.APPLICATION_MPD)

        exo.setMediaItem(item.build(), WatchProgress.read(this, current.progressKey).coerceAtLeast(0L))
        exo.prepare()
        exo.playWhenReady = autoPlay
        WatchHistory.add(this, current.historyEntry)
        toast(current.title)
    }

    private fun forgetCurrent(index: Int? = null) {
        val current = queue ?: return
        val source = current.source ?: return
        val episode = current.episodes[index ?: current.index]
        lifecycleScope.launch { forgetVideos(source, episode) }
    }

    private fun playNext() {
        val current = queue ?: return
        val index = current.nextIndex() ?: return
        if (switching) return
        switching = true
        lifecycleScope.launch {
            try {
                val episode = current.episodes[index]
                val key = current.anime.episodeKey(episode)
                val local = AnimeDownloads.localVideo(this@AnimePlayerActivity, key)
                // Label server tetap dipakai setelah memutar file, untuk episode daring berikutnya
                val (video, videoLabel) = if (local != null) local to label else stream(current.source, episode)
                saveProgress()
                current.index = index
                nextButton?.visibility = View.GONE
                play(video, videoLabel, lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toast("Gagal: ${e.message ?: e.javaClass.simpleName}")
                forgetCurrent(index)
            }
            switching = false
        }
    }

    private suspend fun stream(source: AnimeSource?, episode: SEpisode): Pair<Video, String> {
        check(!appGraph.basePreferences.downloadedOnly.get()) {
            "Mode hanya unduhan aktif dan episode ini belum diunduh"
        }
        checkNotNull(source) { "Ekstensi tidak terpasang" }
        toast("Memuat episode…")
        val options = loadVideos(source, episode)
        val option = options.firstOrNull { it.label == label }
            ?: options.firstOrNull()
            ?: error("Tidak ada video")
        val video = resolveVideo(source, option.video)
        check(!video.usesHttpServer()) { "Video ini butuh server lokal, belum didukung" }
        return video to option.label
    }

    private fun saveProgress() {
        val exo = player ?: return
        val current = queue ?: return
        WatchProgress.save(this, current.progressKey, exo.currentPosition, exo.duration)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val current = queue ?: return
        // Hanya episode ini dan lanjutannya, karena ukuran Bundle terbatas
        val episodes = current.episodes.drop(current.index).take(100).map { it.toSaved() }
        outState.putString(STATE_KEY, Json.encodeToString(PlayerState(current.anime, episodes, label)))
    }

    override fun onPause() {
        saveProgress()
        player?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }

    companion object {
        private var request: PlayerRequest? = null

        fun start(context: Context, queue: PlayQueue, video: Video, label: String) {
            check(!video.usesHttpServer()) { "Video ini butuh server lokal, belum didukung" }
            request = PlayerRequest(queue.copy(), video, label)
            context.startActivity(Intent(context, AnimePlayerActivity::class.java))
        }
    }
}
