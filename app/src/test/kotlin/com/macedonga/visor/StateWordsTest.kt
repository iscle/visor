package com.macedonga.visor

import com.macedonga.visor.domain.model.glasses.BandOrientation
import com.macedonga.visor.domain.model.glasses.CameraState
import com.macedonga.visor.domain.model.glasses.Hinge
import com.macedonga.visor.domain.model.glasses.Mount
import org.junit.Assert.assertEquals
import org.junit.Test

/** svc28's typed words: each the variant of its name, and its word again. */
class StateWordsTest {
    @Test fun `each state word comes back as itself, and an unknown one is kept`() {
        val words = listOf("NO_STATE", "CAPTURE_PHOTO_STARTED", "CAPTURE_VIDEO_STARTED", "CAPTURE_READY_PREVIEW_ON", "UNKNOWN_99", "")
        for (w in words) {
            assertEquals(w, CameraState.of(w).word)
            assertEquals(w, Hinge.of(w).word)
            assertEquals(w, Mount.of(w).word)
            assertEquals(w, BandOrientation.of(w).word)
        }
        assertEquals(CameraState.CaptureVideoStarted, CameraState.of("CAPTURE_VIDEO_STARTED"))
        assertEquals(CameraState.Other("UNKNOWN_99"), CameraState.of("UNKNOWN_99"))
        assertEquals(listOf(Hinge.Unknown, Hinge.Open, Hinge.Closed, Hinge.Other("AJAR")), listOf("UNKNOWN", "OPEN", "CLOSED", "AJAR").map(Hinge::of))
        assertEquals(listOf(Mount.None, Mount.Don, Mount.Doff, Mount.Other("UNKNOWN_3")), listOf("NONE", "DON", "DOFF", "UNKNOWN_3").map(Mount::of))
        assertEquals(
            listOf(BandOrientation.Unknown, BandOrientation.Inconclusive, BandOrientation.Correct, BandOrientation.Incorrect, BandOrientation.Other("UNKNOWN_9")),
            listOf("UNKNOWN", "INCONCLUSIVE", "CORRECT", "INCORRECT", "UNKNOWN_9").map(BandOrientation::of),
        )
    }
}
