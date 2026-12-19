package com.macedonga.visor.domain.model.assistant

/** Why the phone cannot hear or speak a phone language. */
enum class PhoneSpeech { OLD_ANDROID, NO_RECOGNITION, NO_RECOGNITION_FOR_LANGUAGE, NO_VOICE }

class PhoneSpeechException(val problem: PhoneSpeech, detail: String) : IllegalStateException(detail)
