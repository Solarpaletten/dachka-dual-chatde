package com.solar.dashka.data.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.solar.dashka.domain.model.LangCode
import com.solar.dashka.domain.repository.SpeechRecognitionRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Wraps Android's SpeechRecognizer in a Flow-friendly API.
 *
 * Implementation notes:
 *   1. SpeechRecognizer must be created and used on the main thread. We use
 *      Handler(Looper.getMainLooper()) for any cross-thread invocations.
 *
 *   2. We create a fresh SpeechRecognizer per session. Reusing instances across
 *      languages or after errors leads to flaky behavior in practice (Android API
 *      is not great here). Cost is small — recognizer init is fast.
 *
 *   3. We register the RecognitionListener BEFORE calling startListening, as the
 *      official docs warn that listeners registered after dispatch are silently
 *      ignored.
 *
 *   4. callbackFlow handles the cancel-by-collector path: when the ViewModel
 *      stops collecting (e.g. user navigates away), awaitClose runs and we
 *      destroy the recognizer.
 *
 *   5. We always destroy() the recognizer on flow termination — failing to do so
 *      leaks the system service binding and causes "RECOGNIZER_BUSY" on next
 *      start.
 */
@Singleton
class SpeechRecognitionRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : SpeechRecognitionRepository {

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * The active SpeechRecognizer — guarded by the main thread invariant.
     * Null between sessions.
     */
    private var recognizer: SpeechRecognizer? = null

    override fun isAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(context)

    override fun startListening(language: LangCode): Flow<SpeechRecognitionResult> =
        callbackFlow {
            // Build the recognition intent up-front; not main-thread sensitive.
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.speechLocale)
                // Force partial results — without this we only get the final string.
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                // Request a hint preference for app to want results when end of speech is reached.
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }

            val listener = object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    trySend(SpeechRecognitionResult.ReadyForSpeech)
                }

                override fun onBeginningOfSpeech() {
                    trySend(SpeechRecognitionResult.BeginningOfSpeech)
                }

                override fun onRmsChanged(rmsdB: Float) {
                    // Could expose audio level for UI animation. Skipping in Sprint 2A.
                }

                override fun onBufferReceived(buffer: ByteArray?) {
                    // Not used for our flow — partial results are richer.
                }

                override fun onEndOfSpeech() {
                    trySend(SpeechRecognitionResult.EndOfSpeech)
                }

                override fun onError(error: Int) {
                    trySend(
                        SpeechRecognitionResult.Error(
                            code = mapErrorCode(error),
                            rawCode = error,
                        )
                    )
                    // Recognizer is dead after an error — close the flow so the
                    // ViewModel knows to transition out of Listening.
                    close()
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION
                    )
                    val confidences = results?.getFloatArray(
                        SpeechRecognizer.CONFIDENCE_SCORES
                    )
                    val text = matches?.firstOrNull().orEmpty()
                    val confidence = confidences?.firstOrNull() ?: -1f
                    trySend(SpeechRecognitionResult.Final(text, confidence))
                    close()
                }

                override fun onPartialResults(partial: Bundle?) {
                    val matches = partial?.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION
                    )
                    val text = matches?.firstOrNull().orEmpty()
                    if (text.isNotEmpty()) {
                        trySend(SpeechRecognitionResult.Partial(text))
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {
                    // Reserved for future Android versions — no documented use yet.
                }
            }

            // Initialize on main thread (API requirement).
            mainHandler.post {
                if (recognizer != null) {
                    recognizer?.destroy()
                    recognizer = null
                }
                if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                    trySend(
                        SpeechRecognitionResult.Error(
                            code = SpeechErrorCode.UNKNOWN,
                            rawCode = -1,
                        )
                    )
                    close()
                    return@post
                }
                recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(listener)
                    startListening(intent)
                }
            }

            // When the collector stops or close() is called, tear down the recognizer.
            awaitClose {
                mainHandler.post {
                    recognizer?.destroy()
                    recognizer = null
                }
            }
        }.flowOn(Dispatchers.Main.immediate)

    override fun stopListening() {
        mainHandler.post {
            recognizer?.stopListening()
            // Note: don't destroy here — wait for onResults/onError to fire,
            // then awaitClose handles cleanup.
        }
    }

    override fun cancel() {
        mainHandler.post {
            recognizer?.cancel()
            recognizer?.destroy()
            recognizer = null
        }
    }

    private fun mapErrorCode(error: Int): SpeechErrorCode = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> SpeechErrorCode.AUDIO
        SpeechRecognizer.ERROR_CLIENT -> SpeechErrorCode.CLIENT
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            SpeechErrorCode.INSUFFICIENT_PERMISSIONS
        SpeechRecognizer.ERROR_NETWORK -> SpeechErrorCode.NETWORK
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> SpeechErrorCode.NETWORK_TIMEOUT
        SpeechRecognizer.ERROR_NO_MATCH -> SpeechErrorCode.NO_MATCH
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> SpeechErrorCode.RECOGNIZER_BUSY
        SpeechRecognizer.ERROR_SERVER -> SpeechErrorCode.SERVER
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SpeechErrorCode.SPEECH_TIMEOUT
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ->
            SpeechErrorCode.LANGUAGE_NOT_SUPPORTED
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
            SpeechErrorCode.LANGUAGE_UNAVAILABLE
        else -> SpeechErrorCode.UNKNOWN
    }
}
