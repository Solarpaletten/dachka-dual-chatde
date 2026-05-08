package com.solar.dashka.presentation.translator

import com.solar.dashka.data.speech.SpeechRecognitionResult

/**
 * Sprint 2A intents — extended Sprint 1's set with voice input events.
 * TTS / Voice picker intents land in Sprint 3.
 */
sealed interface TranslatorIntent {
    /* ------ Sprint 1 (text translation) ------ */
    data class InputChanged(val text: String) : TranslatorIntent
    data object Translate : TranslatorIntent
    data object ToggleDirection : TranslatorIntent
    data object Clear : TranslatorIntent
    data object DismissError : TranslatorIntent

    /* ------ Sprint 2A (voice input) ------ */

    /** User tapped the mic. ViewModel checks permission state and starts STT. */
    data object MicTapped : TranslatorIntent

    /**
     * User granted RECORD_AUDIO via system dialog. ViewModel proceeds to start STT.
     * Sent from the screen after the permission launcher result.
     */
    data class PermissionResult(val granted: Boolean) : TranslatorIntent

    /** Forwarded from the SpeechRecognitionRepository's Flow. */
    data class SpeechEvent(val event: SpeechRecognitionResult) : TranslatorIntent
}
