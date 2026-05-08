package com.solar.dashka.presentation.translator

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.solar.dashka.BuildConfig
import com.solar.dashka.data.api.DashkaResult
import com.solar.dashka.data.speech.SpeechErrorCode
import com.solar.dashka.data.speech.SpeechRecognitionResult
import com.solar.dashka.domain.model.Direction
import com.solar.dashka.domain.model.LangCode
import com.solar.dashka.domain.model.MicState
import com.solar.dashka.domain.model.PaneState
import com.solar.dashka.domain.usecase.StartRecognitionUseCase
import com.solar.dashka.domain.usecase.StopRecognitionUseCase
import com.solar.dashka.domain.usecase.TranslateUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Sprint 2A ViewModel.
 *
 * New responsibilities vs Sprint 1:
 *   - Voice input: drives the SpeechRecognitionRepository Flow, accumulates
 *     partial transcripts in inputText, and on Final auto-translates.
 *   - Permission gating: emits a PermissionRequest event so the UI launcher
 *     can show the system dialog.
 *
 * Out of scope (Sprint 3+): TTS playback, voice picker, conversation mode.
 */
@HiltViewModel
class TranslatorViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val translateUseCase: TranslateUseCase,
    private val startRecognitionUseCase: StartRecognitionUseCase,
    private val stopRecognitionUseCase: StopRecognitionUseCase,
) : ViewModel() {

    /**
     * Partner language is fixed at build time (Decision 2: PL only in Sprint 1).
     */
    private val partnerLang: LangCode = LangCode.fromCode(BuildConfig.PARTNER_LANG)
        ?: LangCode.PL

    private val _uiState = MutableStateFlow(
        PaneState(direction = Direction.RU_TO_PARTNER)
    )
    val uiState: StateFlow<PaneState> = _uiState.asStateFlow()

    /**
     * One-shot UI events the screen reacts to (e.g. show permission dialog).
     * Replay 0 = events not consumed are dropped (we don't want to re-show
     * a permission dialog on every recomposition).
     */
    private val _events = MutableSharedFlow<TranslatorEvent>(replay = 0)
    val events: SharedFlow<TranslatorEvent> = _events.asSharedFlow()

    /** In-flight translation — cancelling stale one prevents clobbering. */
    private var translateJob: Job? = null

    /** In-flight STT collection job — owns the cold flow lifecycle. */
    private var sttJob: Job? = null

    fun onIntent(intent: TranslatorIntent) {
        when (intent) {
            is TranslatorIntent.InputChanged -> updateInput(intent.text)
            TranslatorIntent.Translate -> performTranslation()
            TranslatorIntent.ToggleDirection -> toggleDirection()
            TranslatorIntent.Clear -> clear()
            TranslatorIntent.DismissError -> _uiState.update { it.copy(errorMessage = null) }

            TranslatorIntent.MicTapped -> handleMicTap()
            is TranslatorIntent.PermissionResult -> handlePermissionResult(intent.granted)
            is TranslatorIntent.SpeechEvent -> handleSpeechEvent(intent.event)
        }
    }

    /* ─────────── Text translation (Sprint 1) ─────────── */

    private fun updateInput(text: String) {
        _uiState.update { it.copy(inputText = text) }
    }

    private fun toggleDirection() {
        // Cancel any active recognition before switching language.
        if (_uiState.value.micState != MicState.Idle) {
            sttJob?.cancel()
            sttJob = null
        }
        _uiState.update {
            it.copy(
                direction = it.direction.toggled(),
                inputText = "",
                translatedText = "",
                errorMessage = null,
                micState = MicState.Idle,
            )
        }
    }

    private fun clear() {
        _uiState.update {
            it.copy(inputText = "", translatedText = "", errorMessage = null)
        }
    }

    private fun performTranslation() {
        val current = _uiState.value
        if (current.inputText.isBlank()) return

        translateJob?.cancel()
        translateJob = viewModelScope.launch {
            _uiState.update { it.copy(isTranslating = true, errorMessage = null) }

            val (source, target) = when (current.direction) {
                Direction.RU_TO_PARTNER -> LangCode.RU to partnerLang
                Direction.PARTNER_TO_RU -> partnerLang to LangCode.RU
            }

            when (val result = translateUseCase(current.inputText, source, target)) {
                is DashkaResult.Success -> {
                    _uiState.update {
                        it.copy(
                            translatedText = result.data.translatedText,
                            isTranslating = false,
                        )
                    }
                }
                is DashkaResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isTranslating = false,
                            errorMessage = result.toUserMessage(),
                        )
                    }
                }
            }
        }
    }

    /* ─────────── Voice input (Sprint 2A) ─────────── */

    private fun handleMicTap() {
        val state = _uiState.value
        when (state.micState) {
            MicState.Idle, is MicState.Error -> startRecognitionFlow()
            MicState.Listening, MicState.Processing -> stopRecognitionUseCase()
            MicState.RequestingPermission -> Unit  // already in flight
        }
    }

    private fun startRecognitionFlow() {
        // 1. Sanity check — recognizer service installed?
        if (!startRecognitionUseCase.isAvailable()) {
            _uiState.update {
                it.copy(
                    micState = MicState.Error("Распознавание речи недоступно на этом устройстве"),
                )
            }
            return
        }

        // 2. Permission check.
        val granted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        if (!granted) {
            _uiState.update { it.copy(micState = MicState.RequestingPermission) }
            viewModelScope.launch {
                _events.emit(TranslatorEvent.RequestRecordAudioPermission)
            }
            return
        }

        startListeningForReal()
    }

    private fun startListeningForReal() {
        sttJob?.cancel()
        // Source language depends on direction.
        val sourceLang = when (_uiState.value.direction) {
            Direction.RU_TO_PARTNER -> LangCode.RU
            Direction.PARTNER_TO_RU -> partnerLang
        }
        // Clear previous transcript to avoid confusion.
        _uiState.update {
            it.copy(
                inputText = "",
                translatedText = "",
                micState = MicState.Listening,
                errorMessage = null,
            )
        }
        sttJob = viewModelScope.launch {
            startRecognitionUseCase(sourceLang).collect { event ->
                onIntent(TranslatorIntent.SpeechEvent(event))
            }
        }
    }

    private fun handlePermissionResult(granted: Boolean) {
        if (granted) {
            startListeningForReal()
        } else {
            _uiState.update {
                it.copy(
                    micState = MicState.Error("Нужно разрешение на запись звука"),
                )
            }
        }
    }

    private fun handleSpeechEvent(event: SpeechRecognitionResult) {
        when (event) {
            SpeechRecognitionResult.ReadyForSpeech,
            SpeechRecognitionResult.BeginningOfSpeech -> {
                _uiState.update { it.copy(micState = MicState.Listening) }
            }
            is SpeechRecognitionResult.Partial -> {
                // Live transcript streams into input field.
                _uiState.update {
                    it.copy(
                        inputText = event.text,
                        micState = MicState.Listening,
                    )
                }
            }
            SpeechRecognitionResult.EndOfSpeech -> {
                _uiState.update { it.copy(micState = MicState.Processing) }
            }
            is SpeechRecognitionResult.Final -> {
                _uiState.update {
                    it.copy(
                        inputText = event.text,
                        micState = MicState.Idle,
                    )
                }
                // Decision E: auto-translate after final recognition.
                if (event.text.isNotBlank()) {
                    performTranslation()
                }
            }
            is SpeechRecognitionResult.Error -> {
                _uiState.update {
                    it.copy(
                        micState = MicState.Error(event.code.toUserMessage()),
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        sttJob?.cancel()
        translateJob?.cancel()
    }
}

/* ─────────── Helpers ─────────── */

/**
 * One-shot events the screen needs to act on (vs. state to render).
 * Sprint 2A only has the permission request; Sprint 3 will add e.g. ShareTranslation.
 */
sealed interface TranslatorEvent {
    data object RequestRecordAudioPermission : TranslatorEvent
}

private fun DashkaResult.Error.toUserMessage(): String = when (this) {
    DashkaResult.Error.Unauthorized ->
        "Неверный токен доступа. Проверьте DASHKA_API_TOKEN."
    DashkaResult.Error.NetworkError ->
        "Нет подключения к интернету."
    DashkaResult.Error.Timeout ->
        "Сервер не ответил вовремя."
    is DashkaResult.Error.Server ->
        message
    is DashkaResult.Error.Unknown ->
        throwable.message ?: "Неизвестная ошибка"
}

private fun SpeechErrorCode.toUserMessage(): String = when (this) {
    SpeechErrorCode.AUDIO ->
        "Ошибка записи звука."
    SpeechErrorCode.CLIENT ->
        "Ошибка распознавания. Попробуйте снова."
    SpeechErrorCode.INSUFFICIENT_PERMISSIONS ->
        "Нужно разрешение на запись звука."
    SpeechErrorCode.NETWORK ->
        "Распознавание требует интернета."
    SpeechErrorCode.NETWORK_TIMEOUT ->
        "Распознавание не успело за таймаут."
    SpeechErrorCode.NO_MATCH ->
        "Не удалось распознать речь. Скажите ещё раз."
    SpeechErrorCode.RECOGNIZER_BUSY ->
        "Распознаватель занят. Попробуйте через секунду."
    SpeechErrorCode.SERVER ->
        "Сервер распознавания недоступен."
    SpeechErrorCode.SPEECH_TIMEOUT ->
        "Не услышал речь."
    SpeechErrorCode.LANGUAGE_NOT_SUPPORTED ->
        "Язык не поддерживается на этом устройстве."
    SpeechErrorCode.LANGUAGE_UNAVAILABLE ->
        "Языковой пакет не установлен. Проверьте Settings → Voice."
    SpeechErrorCode.UNKNOWN ->
        "Не удалось распознать речь."
}
