package net.jejer.hipda.feature.threaddetail.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class VideoPlayerState(
    /** 正在占用播放器的卡片键；`null` 表示空闲。 */
    val key: String? = null,
    val playing: Boolean = false,
    val preparing: Boolean = false,
    val failed: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
)

/**
 * 全局单例原生 MediaPlayer（对应星槎 `m20`），供帖子内所有视频卡片共用。
 *
 * 绑定顺序与星槎一致：卡片先创建 TextureView 并通过 [attachSurface] 登记 Surface；
 * [play] 在 `setDataSource` 之后、`prepareAsync` 之前绑定 Surface，`onPrepared` 时再绑定一次后 `start()`。
 */
internal object VideoPlayerController {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var currentKey: String? = null
    @Volatile private var inlineSurface: Surface? = null
    @Volatile private var fullscreenSurface: Surface? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var prepareTimeout: Runnable? = null
    private var progressTick: Runnable? = null

    private val _state = MutableStateFlow(VideoPlayerState())
    val state: StateFlow<VideoPlayerState> = _state.asStateFlow()

    /** 是否有卡片处于播放态（含解析/准备中）；用于暂停液态玻璃离屏采样，保证视频画面可见。 */
    var active: Boolean by mutableStateOf(false)
        private set

    private fun activeSurface(): Surface? = fullscreenSurface ?: inlineSurface

    /** 登记 TextureView 的 Surface；允许在 [play] 之前调用以便提前绑定。 */
    fun attachSurface(key: String, target: Surface?, fullscreen: Boolean = false) {
        if (fullscreen) fullscreenSurface = target else inlineSurface = target
        if (key != currentKey) return
        if (target != null) runCatching { player?.setSurface(activeSurface()) }
    }

    fun detachSurface(key: String, target: Surface?, fullscreen: Boolean = false) {
        if (key != currentKey) return
        if (fullscreen) {
            if (fullscreenSurface === target) fullscreenSurface = null
        } else if (inlineSurface === target) {
            inlineSurface = null
        }
        runCatching { player?.setSurface(activeSurface()) }
    }

    /** 卡片被点击即占用播放键（对应星槎 `vs7.b`），界面随即切换为播放态；同一键重复调用用于失败后重试。 */
    fun claim(key: String) {
        clearTimers()
        releasePlayer()
        currentKey = key
        inlineSurface = null
        fullscreenSurface = null
        active = true
        _state.value = VideoPlayerState(key = key, preparing = true)
    }

    fun fail(key: String) {
        if (currentKey != key) return
        clearTimers()
        releasePlayer()
        _state.update { it.copy(preparing = false, playing = false, failed = true) }
    }

    fun play(context: Context, key: String, playUrl: String) {
        if (currentKey != key) {
            clearTimers()
            releasePlayer()
            currentKey = key
            inlineSurface = null
            fullscreenSurface = null
        }
        releasePlayer()
        clearTimers()
        active = true
        _state.value = VideoPlayerState(key = key, preparing = true)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
        focusRequest?.let { req -> audioManager?.let { runCatching { it.abandonAudioFocusRequest(req) } } }
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { _ -> }
            .build()
            .also { req -> runCatching { audioManager?.requestAudioFocus(req) } }

        val mp = MediaPlayer()
        player = mp
        mp.setAudioAttributes(attributes)
        val timeout = Runnable {
            if (_state.value.preparing && currentKey == key) fail(key)
        }
        prepareTimeout = timeout
        mainHandler.postDelayed(timeout, PREPARE_TIMEOUT_MS)

        mp.setOnPreparedListener {
            clearPrepareTimeout()
            if (currentKey != key || player !== mp) {
                runCatching { mp.release() }
                return@setOnPreparedListener
            }
            activeSurface()?.let { runCatching { mp.setSurface(it) } }
            runCatching { mp.start() }
            _state.update {
                it.copy(
                    preparing = false,
                    playing = true,
                    failed = false,
                    durationMs = runCatching { mp.duration.toLong() }.getOrDefault(0L).coerceAtLeast(0L),
                    videoWidth = runCatching { mp.videoWidth }.getOrDefault(0).coerceAtLeast(0),
                    videoHeight = runCatching { mp.videoHeight }.getOrDefault(0).coerceAtLeast(0),
                )
            }
            startProgressTicker(key)
        }
        mp.setOnErrorListener { _, _, _ ->
            if (currentKey == key) fail(key)
            true
        }
        mp.setOnCompletionListener {
            if (currentKey == key) _state.update { it.copy(playing = false, positionMs = it.durationMs) }
        }
        try {
            mp.setDataSource(
                context.applicationContext,
                Uri.parse(playUrl),
                mapOf("Referer" to BILI_REFERER, "User-Agent" to BILI_API_UA),
            )
            // 与星槎 m20.d() 相同：prepareAsync 之前先绑定 Surface。
            activeSurface()?.let { runCatching { mp.setSurface(it) } }
            mp.prepareAsync()
        } catch (_: Exception) {
            fail(key)
        }
    }

    fun togglePlayPause() {
        val mp = player ?: return
        runCatching {
            if (mp.isPlaying) {
                mp.pause()
                _state.update { it.copy(playing = false) }
            } else {
                mp.start()
                _state.update { it.copy(playing = true) }
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val mp = player ?: return
        runCatching {
            val duration = mp.duration.toLong().coerceAtLeast(0L)
            mp.seekTo(positionMs.coerceIn(0L, duration).toInt())
            _state.update { it.copy(positionMs = positionMs) }
        }
    }

    /** 收起视频 / 卡片离开组合时调用（对应星槎 `m20.f`）。 */
    fun stop(key: String? = null) {
        if (key != null && key != currentKey) return
        clearTimers()
        releasePlayer()
        currentKey = null
        inlineSurface = null
        fullscreenSurface = null
        active = false
        _state.value = VideoPlayerState()
    }

    private fun releasePlayer() {
        player?.let { mp ->
            runCatching { mp.setSurface(null) }
            runCatching { mp.stop() }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        player = null
        focusRequest?.let { req -> audioManager?.let { runCatching { it.abandonAudioFocusRequest(req) } } }
        focusRequest = null
    }

    private fun clearTimers() {
        clearPrepareTimeout()
        progressTick?.let { mainHandler.removeCallbacks(it) }
        progressTick = null
    }

    private fun clearPrepareTimeout() {
        prepareTimeout?.let { mainHandler.removeCallbacks(it) }
        prepareTimeout = null
    }

    private fun startProgressTicker(key: String) {
        val tick = object : Runnable {
            override fun run() {
                if (currentKey != key) return
                val mp = player ?: return
                runCatching {
                    _state.update {
                        it.copy(
                            positionMs = mp.currentPosition.toLong().coerceAtLeast(0L),
                            durationMs = mp.duration.toLong().coerceAtLeast(0L),
                        )
                    }
                }
                mainHandler.postDelayed(this, 500L)
            }
        }
        progressTick = tick
        mainHandler.postDelayed(tick, 500L)
    }

    private const val PREPARE_TIMEOUT_MS = 12_000L
}
