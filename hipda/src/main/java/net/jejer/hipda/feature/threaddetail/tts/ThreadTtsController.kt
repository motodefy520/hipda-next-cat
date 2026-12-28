package net.jejer.hipda.feature.threaddetail.tts

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.ArrayDeque
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import net.jejer.hipda.R
import net.jejer.hipda.parser.threaddetail.ContentBlock
import net.jejer.hipda.parser.threaddetail.InlineSpan
import net.jejer.hipda.parser.threaddetail.PostFloor

/** 单条 TTS 发音的最大字符数，超长楼层按句/词边界切片，规避各厂商引擎的 utterance 长度上限。 */
private const val SPEECH_CHUNK_LIMIT = 1500
private const val MAX_VOICES = 80
private const val MAX_CONSECUTIVE_ERRORS = 5

data class ThreadTtsVoice(
    val name: String,
    val locale: Locale,
) {
    val isChinese: Boolean get() = locale.language.equals("zh", ignoreCase = true)
    val displayName: String get() = "$name (${locale.language})"
}

data class ThreadTtsUiState(
    val active: Boolean = false,
    val preparing: Boolean = false,
    val playing: Boolean = false,
    val finished: Boolean = false,
    val currentFloor: Int = 0,
    val totalFloors: Int = 0,
    val voices: List<ThreadTtsVoice> = emptyList(),
    val selectedVoiceName: String? = null,
    val speechRate: Float = 1f,
)

private data class SpeechUnit(val floorNumber: Int, val text: String)

/**
 * 将单楼层转换为朗读文本：先楼层号与作者，再按块顺序读取文字内容。
 * 引用块与跳楼回复块不朗读原文，只读「引用/回复 几楼 作者 发言」。
 */
fun buildFloorSpeechText(floor: PostFloor, floorNumberByPostId: Map<String, Int>): String {
    val parts = mutableListOf<String>()
    for (block in floor.blocks) {
        when (block) {
            is ContentBlock.Text -> {
                val text = buildString {
                    for (span in block.spans) {
                        when (span) {
                            is InlineSpan.Plain -> append(span.text)
                            is InlineSpan.Link -> append(span.label)
                            is InlineSpan.Email -> append(span.email)
                            is InlineSpan.Emoji -> Unit
                            is InlineSpan.SmallImage -> Unit
                            InlineSpan.LineBreak -> append(' ')
                        }
                    }
                }.trim()
                if (text.isNotEmpty()) parts.add(text)
            }

            is ContentBlock.GoToFloor -> {
                if (block.floor > 0 && block.author.isNotBlank()) {
                    parts.add("回复 ${block.floor}楼 ${block.author} 发言")
                }
            }

            is ContentBlock.Quote -> {
                val author = block.author
                val targetFloor = block.targetPid?.let { floorNumberByPostId[it] }
                when {
                    targetFloor != null && author != null -> parts.add("引用 ${targetFloor}楼 $author 发言")
                    targetFloor != null -> parts.add("引用 ${targetFloor}楼发言")
                    author != null -> parts.add("引用 $author 发言")
                }
            }

            is ContentBlock.Attachment, is ContentBlock.Image, is ContentBlock.Notice -> Unit
        }
    }
    val prefix = "${floor.floor}楼 ${floor.author} 说"
    val content = parts.joinToString(" ").trim()
    return if (content.isEmpty()) prefix else "$prefix $content"
}

internal fun splitSpeechChunks(text: String, limit: Int = SPEECH_CHUNK_LIMIT): List<String> {
    if (text.length <= limit) return listOf(text)
    val result = mutableListOf<String>()
    var remaining = text
    while (remaining.length > limit) {
        val window = remaining.take(limit)
        val boundary = maxOf(
            window.lastIndexOfAny(charArrayOf('\n', '。', '！', '？', '；', '.', '!', '?', ';')),
            window.lastIndexOf(' '),
        )
        val cut = if (boundary >= limit * 2 / 3) boundary + 1 else limit
        result.add(remaining.take(cut).trim().ifEmpty { window.trim() })
        remaining = remaining.substring(cut).trimStart()
    }
    if (remaining.isNotEmpty()) result.add(remaining)
    return result
}

/** 朗读开场标题文案。 */
internal fun buildThreadTitleSpeechText(title: String): String =
    if (title.isBlank()) "" else "本贴标题是${title.trim()}"

/** 系统 TextToSpeech 封装：先读标题，再顺序朗读当前帖子全部楼层，支持暂停/继续、语音与语速切换、返回停止。 */
class ThreadTtsController(
    private val context: Context,
    private val onMessage: (String) -> Unit = {},
) {
    private val _uiState = MutableStateFlow(ThreadTtsUiState())
    val uiState: StateFlow<ThreadTtsUiState> = _uiState.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<SpeechUnit>()
    private var tts: TextToSpeech? = null
    private var engineReady = false
    private var pendingStart = false
    private var activeUtteranceId = -1L
    private var utteranceSeq = 0L
    private var consecutiveErrors = 0
    private var voicesByName: Map<String, Voice> = emptyMap()
    private var lastFloors: List<PostFloor> = emptyList()

    private val utteranceListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            mainHandler.post { onUtteranceFinished(utteranceId, isError = false) }
        }

        @Deprecated("Deprecated in Java", ReplaceWith("onError(utteranceId, errorCode)"))
        override fun onError(utteranceId: String?) {
            mainHandler.post { onUtteranceFinished(utteranceId, isError = true) }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            mainHandler.post { onUtteranceFinished(utteranceId, isError = true) }
        }

    }

    /** 发起朗读前先展示「加载全部楼层」状态，随后由调用方补页并调用 [startWithFloors]。 */
    fun beginPreparing() {
        _uiState.update {
            it.copy(active = true, preparing = true, playing = false, finished = false, currentFloor = 0, totalFloors = 0)
        }
    }

    fun startWithFloors(floors: List<PostFloor>, threadTitle: String = "") {
        val state = _uiState.value
        if (!state.active) return
        val sorted = floors.distinctBy { it.postId }.sortedBy { it.floor }
        lastFloors = sorted
        if (sorted.isEmpty()) {
            stop()
            onMessage(context.getString(R.string.thread_detail_tts_empty))
            return
        }
        val floorNumberByPostId = sorted.associate { it.postId to it.floor }
        queue.clear()
        val titleSpeech = buildThreadTitleSpeechText(threadTitle)
        if (titleSpeech.isNotEmpty()) {
            for (chunk in splitSpeechChunks(titleSpeech)) {
                queue.addLast(SpeechUnit(0, chunk))
            }
        }
        for (floor in sorted) {
            val speech = buildFloorSpeechText(floor, floorNumberByPostId)
            for (chunk in splitSpeechChunks(speech)) {
                queue.addLast(SpeechUnit(floor.floor, chunk))
            }
        }
        consecutiveErrors = 0
        _uiState.update {
            it.copy(
                active = true,
                preparing = false,
                playing = true,
                finished = false,
                currentFloor = 0,
                totalFloors = sorted.size,
            )
        }
        if (engineReady) {
            pendingStart = false
            speakNext()
        } else {
            pendingStart = true
            ensureEngine()
        }
    }

    fun togglePause() {
        val state = _uiState.value
        if (!state.active || state.preparing) return
        if (state.finished) {
            replay()
            return
        }
        if (state.playing) {
            activeUtteranceId = -1L
            _uiState.update { it.copy(playing = false) }
            runCatching { tts?.stop() }
        } else {
            _uiState.update { it.copy(playing = true, finished = false) }
            speakNext()
        }
    }

    fun setSpeechRate(rate: Float) {
        _uiState.update { it.copy(speechRate = rate) }
        runCatching { tts?.setSpeechRate(rate) }
    }

    fun selectVoice(name: String) {
        val voice = voicesByName[name] ?: return
        _uiState.update { it.copy(selectedVoiceName = name) }
        runCatching { tts?.voice = voice }
    }

    fun stop() {
        pendingStart = false
        activeUtteranceId = -1L
        consecutiveErrors = 0
        queue.clear()
        runCatching { tts?.stop() }
        _uiState.value = _uiState.value.copy(
            active = false,
            preparing = false,
            playing = false,
            finished = false,
            currentFloor = 0,
            totalFloors = 0,
        )
    }

    fun release() {
        stop()
        engineReady = false
        lastFloors = emptyList()
        voicesByName = emptyMap()
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun replay() {
        val base = lastFloors
        if (base.isEmpty()) {
            stop()
            return
        }
        startWithFloors(base)
    }

    private fun ensureEngine() {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            mainHandler.post {
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts ?: return@post
                    val preferred = Locale.SIMPLIFIED_CHINESE
                    val language = if (engine.isLanguageAvailable(preferred) >= TextToSpeech.LANG_AVAILABLE) {
                        preferred
                    } else {
                        Locale.getDefault()
                    }
                    runCatching { engine.language = language }
                    val attrs = AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .build()
                    runCatching { engine.setAudioAttributes(attrs) }
                    engine.setOnUtteranceProgressListener(utteranceListener)
                    runCatching { engine.setSpeechRate(_uiState.value.speechRate) }
                    refreshVoices()
                    engineReady = true
                    if (pendingStart && _uiState.value.active && !_uiState.value.preparing) {
                        pendingStart = false
                        speakNext()
                    }
                } else {
                    pendingStart = false
                    stop()
                    runCatching { tts?.shutdown() }
                    tts = null
                    engineReady = false
                    onMessage(context.getString(R.string.thread_detail_tts_error))
                }
            }
        }
    }

    private fun refreshVoices() {
        val engine = tts ?: return
        val voices = runCatching { engine.voices.orEmpty() }.getOrDefault(emptySet())
        voicesByName = voices.associateBy { it.name }
        val sorted = voices
            .map { ThreadTtsVoice(it.name, it.locale ?: Locale.getDefault()) }
            .sortedWith(compareByDescending<ThreadTtsVoice> { it.isChinese }.thenBy { it.displayName })
            .take(MAX_VOICES)
        _uiState.update { state ->
            state.copy(
                voices = sorted,
                selectedVoiceName = state.selectedVoiceName?.takeIf { name -> voicesByName.containsKey(name) },
            )
        }
    }

    private fun onUtteranceFinished(utteranceId: String?, isError: Boolean) {
        val state = _uiState.value
        if (!state.active || !state.playing || state.preparing) return
        if (utteranceId?.toLongOrNull() != activeUtteranceId) return
        activeUtteranceId = -1L
        queue.pollFirst()
        if (isError) {
            consecutiveErrors++
            if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                stop()
                onMessage(context.getString(R.string.thread_detail_tts_error_interrupted))
                return
            }
        } else {
            consecutiveErrors = 0
        }
        speakNext()
    }

    private fun speakNext() {
        val engine = tts
        val state = _uiState.value
        if (engine == null || !engineReady || !state.active || state.preparing || !state.playing) return
        val unit = queue.peekFirst()
        if (unit == null) {
            activeUtteranceId = -1L
            _uiState.update { it.copy(playing = false, finished = true) }
            return
        }
        val id = ++utteranceSeq
        activeUtteranceId = id
        _uiState.update { it.copy(currentFloor = unit.floorNumber) }
        val params = Bundle()
        engine.speak(unit.text, TextToSpeech.QUEUE_FLUSH, params, id.toString())
    }
}
