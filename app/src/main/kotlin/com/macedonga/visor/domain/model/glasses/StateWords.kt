package com.macedonga.visor.domain.model.glasses

// svc28's camera, hinge, mount and band orientation, named after DeviceState's enums. [word] is the text the event log,
// the device screen and the kit have always shown: the proto's name, UNKNOWN for a zero named so, UNKNOWN_n for a
// number this build does not know. Any other word is kept as [Other].

/** DeviceState.CameraState. */
sealed interface CameraState {
    val word: String

    data object NoState : CameraState { override val word = "NO_STATE" }
    data object CapturePhotoStarted : CameraState { override val word = "CAPTURE_PHOTO_STARTED" }
    data object CaptureVideoStarted : CameraState { override val word = "CAPTURE_VIDEO_STARTED" }
    data object CaptureCompleted : CameraState { override val word = "CAPTURE_COMPLETED" }
    data object CaptureFailed : CameraState { override val word = "CAPTURE_FAILED" }
    data object CaptureReady : CameraState { override val word = "CAPTURE_READY" }
    data object CameraFailing : CameraState { override val word = "CAMERA_FAILING" }
    data object CapturePreviewStarted : CameraState { override val word = "CAPTURE_PREVIEW_STARTED" }
    data object CapturePreviewPhotoStarted : CameraState { override val word = "CAPTURE_PREVIEW_PHOTO_STARTED" }
    data object CapturePreviewVideoStarted : CameraState { override val word = "CAPTURE_PREVIEW_VIDEO_STARTED" }
    data object CaptureReadyPreviewOn : CameraState { override val word = "CAPTURE_READY_PREVIEW_ON" }
    data class Other(override val word: String) : CameraState

    companion object {
        private val known = listOf(
            NoState, CapturePhotoStarted, CaptureVideoStarted, CaptureCompleted, CaptureFailed, CaptureReady, CameraFailing,
            CapturePreviewStarted, CapturePreviewPhotoStarted, CapturePreviewVideoStarted, CaptureReadyPreviewOn,
        ).associateBy { it.word }

        fun of(word: String): CameraState = known[word] ?: Other(word)
    }
}

/** DeviceState.HingeState. */
sealed interface Hinge {
    val word: String

    data object Unknown : Hinge { override val word = "UNKNOWN" }
    data object Open : Hinge { override val word = "OPEN" }
    data object Closed : Hinge { override val word = "CLOSED" }
    data class Other(override val word: String) : Hinge

    companion object {
        private val known = listOf(Unknown, Open, Closed).associateBy { it.word }

        fun of(word: String): Hinge = known[word] ?: Other(word)
    }
}

/** DeviceState.MountState: whether they are worn. */
sealed interface Mount {
    val word: String

    data object None : Mount { override val word = "NONE" }
    data object Don : Mount { override val word = "DON" }
    data object Doff : Mount { override val word = "DOFF" }
    data class Other(override val word: String) : Mount

    companion object {
        private val known = listOf(None, Don, Doff).associateBy { it.word }

        fun of(word: String): Mount = known[word] ?: Other(word)
    }
}

/** DeviceState.EmgBandOrientationState.BandOrientationState: which way round the Neural Band sits. */
sealed interface BandOrientation {
    val word: String

    data object Unknown : BandOrientation { override val word = "UNKNOWN" }
    data object Inconclusive : BandOrientation { override val word = "INCONCLUSIVE" }
    data object Correct : BandOrientation { override val word = "CORRECT" }
    data object Incorrect : BandOrientation { override val word = "INCORRECT" }
    data class Other(override val word: String) : BandOrientation

    companion object {
        private val known = listOf(Unknown, Inconclusive, Correct, Incorrect).associateBy { it.word }

        fun of(word: String): BandOrientation = known[word] ?: Other(word)
    }
}
