package eu.kanade.tachiyomi.animeextension

import kotlinx.coroutines.flow.firstOrNull
import android.widget.ArrayAdapter
import mihon.app.di.appGraph
import android.content.Context
import androidx.media3.datasource.cache.CacheDataSource
import android.media.AudioManager
import android.view.GestureDetector
import android.view.MotionEvent
import androidx.media3.session.MediaSession
import kotlin.math.abs
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import android.widget.LinearLayout
import android.util.Rational
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.app.PictureInPictureParams
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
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
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.PlayerView
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegateImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import logcat.LogPriority
import okhttp3.OkHttpClient
import tachiyomi.core.common.util.system.logcat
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

    fun mark(context: Context, keys: List<String>, watched: Boolean) {
        val editor = preferences(context).edit()
        keys.forEach { if (watched) editor.putLong(it, -1L) else editor.remove(it) }
        editor.apply()
        version++
    }

    fun copy(context: Context, from: String, to: String) {
        val value = preferences(context).getLong(from, 0L)
        if (value == 0L) return
        preferences(context).edit().putLong(to, value).apply()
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

// Lama tombol "Lewati intro" muncul sendiri
private const val PROMPT_MS = 5_000L

// Pengganti dari server (iklan, kartun, "file tidak ada") jauh lebih pendek daripada satu episode
private const val FAKE_BELOW_MS = 180_000L

private val VideoOption.attemptKey get() = "$label|${video.videoUrl}"

// Tanpa data intro, tombolnya ditawarkan di awal episode dan tetap ada di kontrol selama menit-menit pertama
private const val GUESS_PROMPT_BEFORE_MS = 15_000L
private val guessedIntro = TimeStamp(0.0, 300.0, "Intro", ChapterType.Opening)

@Serializable
internal class SavedEpisode(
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

internal fun SEpisode.toSaved() = SavedEpisode(url, name, episode_number, date_upload, scanlator, memo)

/** Cukup untuk menyusun ulang pemutar; link videonya dicari lagi karena bisa kedaluwarsa. */
@Serializable
private class PlayerState(val anime: SavedAnime, val episodes: List<SavedEpisode>, val label: String, val index: Int = 0)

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
    private var mediaSources: DefaultMediaSourceFactory? = null
    private var queue: PlayQueue? = null
    private var playerView: PlayerView? = null
    private var prefetch: Job? = null
    // null selama waktu intro masih dicari, kosong kalau tidak ada datanya
    private var intros: List<TimeStamp>? = null
    private var introSearch: Job? = null
    private var promptedIntro: TimeStamp? = null
    private var promptedFrom = 0L
    private var controlsShown = false
    private var skipButton: TextView? = null
    private var previousButton: TextView? = null
    private var nextButton: TextView? = null
    private var label = ""
    private var switching = false
    // Video belum diputar maupun dicatat selama durasinya belum diperiksa
    private var verified = false
    private var currentVideo: Video? = null
    private var autoPlayWhenVerified = false
    private var startAt = 0L
    private var allowShort = false
    private val rejected = mutableSetOf<String>()
    private var fakeSearch: Job? = null
    private var subtitleSearch: Job? = null
    private var session: MediaSession? = null
    private val settings get() = getSharedPreferences("anime_player", MODE_PRIVATE)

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
            val restored = PlayQueue(source, state.anime, state.episodes.map { it.toSEpisode() }, state.index)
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
        // Unduhan HLS/DASH dibaca dari cache; pemutar tidak menulis ke sana
        val data = CacheDataSource.Factory()
            .setCache(AnimeDownloads.cache(this))
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(this, factory))
            .setCacheWriteDataSinkFactory(null)
        val sources = DefaultMediaSourceFactory(data)
        mediaSources = sources
        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(sources)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            // Berbagi fokus audio dengan aplikasi lain, dan jeda saat headset dicabut
            .setAudioAttributes(movieAudio, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        exo.trackSelectionParameters = exo.trackSelectionParameters
            .buildUpon()
            .setPreferredTextLanguages("id", "en")
            .build()
        player = exo
        // Tombol headset dan kontrol Picture-in-Picture. ID unik karena pemutar lama bisa belum ditutup
        session = MediaSession.Builder(this, exo).setId("anime-${System.nanoTime()}").build()

        val view = PlayerView(this)
        view.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                controlsShown = visibility == View.VISIBLE
                updateSkipButton()
            },
        )
        addEpisodeButtons(view)
        view.player = exo
        playerView = view
        running = this
        view.keepScreenOn = true
        view.setShowSubtitleButton(true)
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
        addGestures(view)

        val root = FrameLayout(this)
        root.addView(view)
        addSkipButton(root)
        setContentView(root)
        WindowCompat.getInsetsController(window, root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        exo.addListener(
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    forgetCurrent()
                    queue?.let { showError(error.errorCodeName, it.index) }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    // Durasi video baru diketahui setelah siap. Posisi yang melewati akhir langsung ENDED.
                    val loaded = playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED
                    if (loaded && !verified) verify(exo)
                    if (playbackState == Player.STATE_ENDED && verified) countdown()
                }
            },
        )

        lifecycleScope.launch {
            while (true) {
                delay(500)
                updateSkipButton()
            }
        }

        // Disimpan berkala juga, supaya posisi tidak hilang kalau aplikasi crash saat memutar
        lifecycleScope.launch {
            while (true) {
                delay(5_000)
                if (exo.isPlaying) saveProgress()
            }
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun textButton(caption: String, fill: Int, border: Int = Color.TRANSPARENT) = TextView(this).apply {
        text = caption
        textSize = 13f
        setTextColor(Color.WHITE)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        setPadding(dp(14), 0, dp(14), 0)
        val shape = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(fill)
            setStroke(dp(1), border)
        }
        val mask = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(Color.WHITE)
        }
        background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape, mask)
        isFocusable = true
    }

    // Menumpang di bilah bawah pemutar, di sebelah tombol subtitle, dan ikut tersembunyi bersamanya
    private fun addEpisodeButtons(view: PlayerView) {
        val row = LinearLayout(this)
        fun button(caption: String, action: () -> Unit) = textButton(caption, Color.TRANSPARENT).also {
            it.setOnClickListener {
                action()
                view.showController() // hitungan sembunyi otomatis diulang
            }
            row.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)))
        }
        previousButton = button("Sebelumnya") { queue?.previousIndex()?.let { load(it) } }
        button("Server") { chooseServer() }
        nextButton = button("Berikutnya") { queue?.nextIndex()?.let { load(it) } }
        fun autoText() = if (settings.getBoolean("autoplay", true)) "Otomatis: ya" else "Otomatis: tidak"
        lateinit var auto: TextView
        auto = button(autoText()) {
            settings.edit().putBoolean("autoplay", !settings.getBoolean("autoplay", true)).apply()
            auto.text = autoText()
        }
        view.findViewById<LinearLayout>(androidx.media3.ui.R.id.exo_basic_controls).addView(row, 0)
    }

    private fun showEpisodeButtons() {
        previousButton?.isVisible = queue?.previousIndex() != null
        nextButton?.isVisible = queue?.nextIndex() != null
    }

    private fun addSkipButton(root: FrameLayout) {
        val button = textButton("Lewati intro", fill = 0x99000000.toInt(), border = 0x66FFFFFF)
        button.setOnClickListener { skipIntro() }
        button.isVisible = false
        val corner = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            dp(40),
            Gravity.BOTTOM or Gravity.END,
        )
        corner.setMargins(0, 0, dp(24), dp(32))
        root.addView(button, corner)
        skipButton = button
    }

    private fun updateSkipButton() {
        val exo = player ?: return
        val button = skipButton ?: return
        val position = exo.currentPosition
        val found = intros
        val intro = when {
            found == null -> null
            found.isEmpty() -> guessedIntro.takeIf { position in it }
            else -> found.firstOrNull { position in it }
        }
        if (intro != promptedIntro) {
            promptedIntro = intro
            promptedFrom = position
        }
        // Tebakan tidak muncul sendiri saat lanjut tonton di tengah episode
        val prompting = position - promptedFrom < PROMPT_MS &&
            (intro !== guessedIntro || promptedFrom < GUESS_PROMPT_BEFORE_MS)
        val playable = exo.playbackState == Player.STATE_BUFFERING || exo.playbackState == Player.STATE_READY
        button.isVisible = intro != null && (prompting || controlsShown) && playable && !isInPictureInPictureMode
        // Naik di atas bilah waktu selagi kontrol tampil
        button.translationY = if (controlsShown) -dp(76).toFloat() else 0f
    }

    private fun findIntro() {
        if (intros != null || introSearch != null) return
        val exo = player ?: return
        val current = queue ?: return
        val preferences = appGraph.basePreferences
        val episode = current.episode.wholeNumber()
        val duration = exo.duration
        val lookupOff = preferences.incognitoMode.get() || preferences.downloadedOnly.get()
        if (lookupOff || episode == null || duration <= 0) {
            intros = emptyList()
            return
        }
        introSearch = lifecycleScope.launch {
            intros = try {
                // Kalau lambat, tombol tebakan lebih berguna daripada menunggu
                withTimeoutOrNull(5_000) {
                    communityIntro(appGraph.networkHelper.client, current.anime.title, episode, duration)
                }.orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Gagal mencari waktu intro" }
                emptyList()
            }
        }
    }

    // Geser tegak: kiri kecerahan, kanan volume. Ketuk dua kali: lompat 10 detik. Tahan: 2x
    private fun addGestures(view: PlayerView) {
        val audio = getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        var dragging = false
        var left = false
        var start = 0f
        var speedBeforeHold: Float? = null
        val hint = android.widget.TextView(this).apply {
            setTextColor(android.graphics.Color.WHITE)
            textSize = 18f
            setShadowLayer(8f, 0f, 0f, android.graphics.Color.BLACK)
            visibility = View.GONE
        }
        val top = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.CENTER_HORIZONTAL,
        ).apply { topMargin = dp(48) }
        view.overlayFrameLayout?.addView(hint, top)
        val hideHint = Runnable { hint.visibility = View.GONE }
        fun showHint(text: String) {
            hint.removeCallbacks(hideHint)
            hint.text = text
            hint.visibility = View.VISIBLE
        }
        val detector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean {
                    dragging = false
                    left = e.x < view.width / 2
                    start = if (left) {
                        window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
                    } else {
                        audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
                    }
                    return true
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    view.performClick()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    val exo = player ?: return false
                    if (e.x < view.width / 2) {
                        exo.seekBack()
                        showHint("−10 detik")
                    } else {
                        exo.seekForward()
                        showHint("+10 detik")
                    }
                    hint.postDelayed(hideHint, 700)
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    val exo = player ?: return
                    if (!exo.isPlaying) return
                    speedBeforeHold = exo.playbackParameters.speed
                    exo.setPlaybackSpeed(2f)
                    showHint("2x")
                }

                override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                    val down = e1 ?: return false
                    // Tepi atas dan bawah disisakan untuk gestur sistem
                    if (down.y < view.height / 10 || down.y > view.height * 9 / 10) return false
                    if (!dragging && abs(e2.y - down.y) < abs(e2.x - down.x)) return false
                    dragging = true
                    val value = (start + (down.y - e2.y) / view.height).coerceIn(0f, 1f)
                    if (left) {
                        window.attributes = window.attributes.apply { screenBrightness = value.coerceAtLeast(0.01f) }
                    } else {
                        val volume = (value * max + 0.5f).toInt()
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, AudioManager.FLAG_SHOW_UI)
                    }
                    return true
                }
            },
        )
        view.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                speedBeforeHold?.let {
                    player?.setPlaybackSpeed(it)
                    speedBeforeHold = null
                    hint.visibility = View.GONE
                }
            }
            // Ketukan diurus detektor, agar ketuk dua kali tidak ikut memunculkan kontrol
            true
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun play(video: Video, videoLabel: String, autoPlay: Boolean, start: Long? = null) {
        val exo = player ?: return
        val current = queue ?: return
        label = videoLabel
        fakeSearch?.cancel()
        subtitleSearch?.cancel()
        prefetch?.cancel()
        introSearch?.cancel()
        introSearch = null
        intros = video.timestamps.filter { it.isIntro() }.ifEmpty { null }
        promptedIntro = null
        showEpisodeButtons()
        val headers = video.headers ?: (current.source as? AnimeHttpSource)?.headers
        http?.setDefaultRequestProperties(headers?.toMap().orEmpty())

        verified = false
        currentVideo = video
        autoPlayWhenVerified = autoPlay
        startAt = start ?: WatchProgress.read(this, current.progressKey).coerceAtLeast(0L)
        // Baru diputar setelah durasinya diperiksa di verify()
        exo.playWhenReady = false
        setVideo(exo, video, startAt)
        exo.prepare()
        toast(current.title)
    }

    private fun mediaItem(video: Video): MediaItem {
        val enabled = video.subtitleTracks.defaultSubtitle()
        return MediaItem.Builder()
            .setUri(video.videoUrl)
            .setMimeType(streamMime(video.videoUrl))
            .setSubtitleConfigurations(
                video.subtitleTracks.map {
                    MediaItem.SubtitleConfiguration.Builder(it.url.toUri())
                        .setMimeType(subtitleMime(it.url))
                        .setLabel(it.lang)
                        .setLanguage(subtitleLanguage(it.lang))
                        .setSelectionFlags(if (it === enabled) C.SELECTION_FLAG_DEFAULT else 0)
                        .build()
                },
            )
            .build()
    }

    // Sebagian server memisahkan audio dari videonya; tanpa digabung videonya bisu
    private fun setVideo(exo: ExoPlayer, video: Video, position: Long) {
        val factory = mediaSources ?: return
        val picture = factory.createMediaSource(mediaItem(video))
        val sounds = video.audioTracks.map {
            val item = MediaItem.Builder().setUri(it.url).setMimeType(streamMime(it.url)).build()
            factory.createMediaSource(item)
        }
        val source = if (sounds.isEmpty()) picture else MergingMediaSource(true, picture, *sounds.toTypedArray())
        exo.setMediaSource(source, position)
    }

    private fun verify(exo: ExoPlayer) {
        val video = currentVideo ?: return
        val duration = exo.duration
        val tooShort = !exo.isCurrentMediaItemLive && duration != C.TIME_UNSET && duration < FAKE_BELOW_MS
        if (tooShort && !allowShort) return skipFake(video, duration)

        val current = queue ?: return
        verified = true
        val started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        exo.playWhenReady = exo.playWhenReady || (autoPlayWhenVerified && started)
        WatchHistory.add(this, current.historyEntry)
        findIntro()
        prefetchNext(exo, current)
        addLateSubtitles(video)
    }

    private fun skipFake(video: Video, duration: Long) {
        val exo = player ?: return
        val current = queue ?: return
        // Dihentikan, supaya tombol putar pun membuatnya diperiksa lagi
        exo.stop()
        rejected += video.videoUrl
        if (fakeSearch?.isActive == true) return
        val episode = current.episode
        fakeSearch = lifecycleScope.launch {
            toast("Video palsu terdeteksi, mencari server lain…")
            val found = try {
                otherServer(current.source, episode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Gagal mencari server lain" }
                null
            }
            if (found == null) {
                showFake(duration)
            } else {
                play(found.first, found.second, autoPlayWhenVerified, startAt)
            }
        }
    }

    /** Server yang belum dicoba untuk episode ini; null kalau sudah habis. */
    private suspend fun otherServer(source: AnimeSource?, episode: SEpisode): Pair<Video, String>? {
        if (source == null || appGraph.basePreferences.downloadedOnly.get()) return null
        fun untried(option: VideoOption) = option.attemptKey !in rejected && option.video.videoUrl !in rejected
        while (true) {
            val option = watchVideos(source, episode)
                .firstOrNull { list -> list.any(::untried) }
                ?.first(::untried)
                ?: return null
            rejected += option.attemptKey
            val video = try {
                resolveVideo(source, option.video)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                continue
            }
            if (video.videoUrl !in rejected && !video.usesHttpServer()) return video to option.label
        }
    }

    private fun showFake(duration: Long) {
        if (isFinishing) return
        val length = DateUtils.formatElapsedTime(duration / 1000)
        dialog().setTitle("Video mencurigakan")
            .setMessage("Videonya hanya $length, kemungkinan palsu. Tidak diputar dan tidak ditandai ditonton.")
            .setPositiveButton("Coba lagi") { _, _ ->
                forgetCurrent()
                queue?.let { load(it.index) }
            }
            .setNeutralButton("Tetap putar") { _, _ ->
                allowShort = true
                autoPlayWhenVerified = true
                player?.prepare()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun addLateSubtitles(video: Video) {
        val current = queue ?: return
        val source = current.source ?: return
        if (video.videoTitle == LOCAL_VIDEO_TITLE || appGraph.basePreferences.downloadedOnly.get()) return
        val episode = current.episode
        subtitleSearch = lifecycleScope.launch {
            val complete = completeSubtitles(source, episode, video, label)
            val exo = player ?: return@launch
            val stopped = exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED
            if (complete === video || stopped) return@launch
            currentVideo = complete
            // Subtitle hanya bisa ditambah dengan memuat ulang di posisi yang sama
            setVideo(exo, complete, exo.currentPosition)
        }
    }

    // Video episode berikutnya dicari 3 menit sebelum habis, agar pindahnya cepat
    private fun prefetchNext(exo: Player, current: PlayQueue) {
        prefetch?.cancel()
        val source = current.source ?: return
        val next = current.nextIndex()?.let { current.episodes[it] } ?: return
        if (appGraph.basePreferences.downloadedOnly.get()) return
        prefetch = lifecycleScope.launch {
            while (exo.duration <= 0 || exo.duration - exo.currentPosition > 180_000) delay(5_000)
            runCatching { loadVideos(source, next) }
        }
    }

    private fun forgetCurrent(index: Int? = null) {
        val current = queue ?: return
        val source = current.source ?: return
        val episode = current.episodes[index ?: current.index]
        lifecycleScope.launch { forgetVideos(source, episode) }
    }

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun load(index: Int, option: VideoOption? = null) {
        val current = queue ?: return
        if (switching) return
        switching = true
        fakeSearch?.cancel()
        rejected.clear()
        lifecycleScope.launch {
            try {
                val episode = current.episodes[index]
                val key = current.anime.episodeKey(episode)
                val local = if (option == null) AnimeDownloads.localVideo(this@AnimePlayerActivity, key) else null
                // Label server tetap dipakai setelah memutar file, untuk episode daring berikutnya
                val (video, videoLabel) = if (local != null) local to label else stream(current.source, episode, option)
                // Episode yang sama (coba lagi atau ganti server) dilanjutkan dari posisi sekarang.
                // Dibaca setelah server baru siap, karena video lama terus berjalan selama dicari.
                val position = if (verified) player?.currentPosition else startAt
                val start = if (index == current.index) position else null
                saveProgress()
                val old = current.progressKey
                current.index = index
                play(video, videoLabel, lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED), start)
                if (old != current.progressKey) AnimeDownloads.removeIfWatched(this@AnimePlayerActivity, old)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                forgetCurrent(index)
                showError(e.message ?: e.javaClass.simpleName, index)
            }
            switching = false
        }
    }

    private suspend fun stream(source: AnimeSource?, episode: SEpisode, option: VideoOption? = null): Pair<Video, String> {
        check(!appGraph.basePreferences.downloadedOnly.get()) {
            "Mode hanya unduhan aktif dan episode ini belum diunduh"
        }
        checkNotNull(source) { "Ekstensi tidak terpasang" }
        toast("Memuat video…")
        // Server yang sama ditunggu paling lama 3 detik, selain itu pakai yang paling dulu menjawab
        val chosen = option
            ?: withTimeoutOrNull(3_000) {
                watchVideos(source, episode).firstOrNull { list -> list.any { it.label == label } }
            }?.first { it.label == label }
            ?: watchVideos(source, episode).firstOrNull()?.firstOrNull()
            ?: error("Tidak ada video")
        val video = try {
            resolveVideo(source, chosen.video).also {
                check(!it.usesHttpServer()) { "Video ini butuh server lokal, belum didukung" }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (option != null) throw e
            // Server tercepat gagal, coba yang lain
            return fastVideo(source, episode) { !it.usesHttpServer() } ?: throw e
        }
        return video to chosen.label
    }

    private fun showError(reason: String, index: Int) {
        dialog().setTitle("Gagal memutar")
            .setMessage(reason)
            .setPositiveButton("Coba lagi") { _, _ -> load(index) }
            .setNeutralButton("Ganti server") { _, _ -> chooseServer() }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun chooseServer() {
        val current = queue ?: return
        val source = current.source ?: return toast("Ekstensi tidak terpasang")
        if (appGraph.basePreferences.downloadedOnly.get()) return toast("Mode hanya unduhan aktif")
        val index = current.index
        toast("Mencari server…")
        lifecycleScope.launch {
            // Daftar langsung tampil, server lain menyusul di bawahnya tanpa menggeser yang sudah ada
            val builder = dialog()
            val names = ArrayAdapter<String>(builder.context, android.R.layout.simple_list_item_1)
            val options = mutableListOf<VideoOption>()
            var shown = false
            try {
                watchVideos(source, current.episode).collect { list ->
                    val fresh = list.filter { new ->
                        options.none { it.label == new.label && it.video.videoUrl == new.video.videoUrl }
                    }
                    options += fresh
                    names.addAll(fresh.map { it.label.ifBlank { "Video" } })
                    if (!shown && index == current.index && !isFinishing) {
                        shown = true
                        builder.setTitle("Server / kualitas")
                            .setAdapter(names) { _, choice -> load(index, options[choice]) }
                            .show()
                    }
                }
                if (options.isEmpty()) toast("Tidak ada video")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toast("Gagal: ${e.message}")
            }
        }
    }

    // Ke akhir intro kalau waktunya diketahui, selain itu maju 85 detik
    private fun skipIntro() {
        val exo = player ?: return
        val now = exo.currentPosition
        val end = intros?.firstOrNull { now in it }?.end
        exo.seekTo(end?.let { (it * 1000).toLong() } ?: (now + 85_000))
        updateSkipButton()
    }

    private fun countdown() {
        saveProgress()
        val next = queue?.nextIndex() ?: return
        if (!settings.getBoolean("autoplay", true)) return
        if (isInPictureInPictureMode) return load(next)
        val box = dialog().setTitle("Episode berikutnya")
            .setMessage("Diputar dalam 5 detik")
            .setPositiveButton("Putar sekarang") { _, _ -> load(next) }
            .setNegativeButton("Batal", null)
            .show()
        val timer = lifecycleScope.launch {
            for (left in 5 downTo 1) {
                box.setMessage("Diputar dalam $left detik")
                delay(1000)
            }
            box.dismiss()
            load(next)
        }
        box.setOnDismissListener { timer.cancel() }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (player?.isPlaying != true) return
        runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) playerView?.hideController()
        playerView?.useController = !isInPictureInPictureMode
        updateSkipButton()
    }

    private fun saveProgress() {
        if (!verified) return
        val exo = player ?: return
        val current = queue ?: return
        WatchProgress.save(this, current.progressKey, exo.currentPosition, exo.duration)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val current = queue ?: return
        // Hanya episode ini dan lanjutannya, karena ukuran Bundle terbatas
        val episodes = current.episodes.drop((current.index - 20).coerceAtLeast(0)).take(100).map { it.toSaved() }
        outState.putString(STATE_KEY, Json.encodeToString(PlayerState(current.anime, episodes, label, current.index.coerceAtMost(20))))
    }

    override fun onPause() {
        saveProgress()
        super.onPause()
    }

    // Jeda di onStop, bukan onPause, agar tetap berjalan di Picture-in-Picture
    override fun onStop() {
        saveProgress()
        player?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        session?.release()
        player?.release()
        player = null
        if (isFinishing) queue?.let { AnimeDownloads.removeIfWatched(applicationContext, it.progressKey) }
        if (running === this) running = null
        super.onDestroy()
    }

    companion object {
        private var request: PlayerRequest? = null
        private var running: AnimePlayerActivity? = null

        fun start(context: Context, queue: PlayQueue, video: Video, label: String) {
            check(!video.usesHttpServer()) { "Video ini butuh server lokal, belum didukung" }
            // Tutup pemutar lama (misalnya yang masih di Picture-in-Picture)
            running?.finish()
            request = PlayerRequest(queue.copy(), video, label)
            context.startActivity(Intent(context, AnimePlayerActivity::class.java))
        }
    }
}
