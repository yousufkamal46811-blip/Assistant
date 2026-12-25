package com.example

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

class StubRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        listener?.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
    }

    override fun onCancel(listener: Callback?) {
        listener?.endOfSpeech()
    }

    override fun onStopListening(listener: Callback?) {
        listener?.endOfSpeech()
    }
}
