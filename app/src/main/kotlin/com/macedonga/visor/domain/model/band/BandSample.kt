package com.macedonga.visor.domain.model.band

/** One reading of the band's IMU: [values] x, y, z, and w for the orientation, in SI units. */
class BandMotion(val type: Int, val seq: Int, val timestamp: Long, val values: FloatArray)

/**
 * A gesture, `EmgImu$GestureEvent`, sent as stream type 13 or a granular type from 60 to 200: {1 seq, 3 finger, 4 action,
 * 5 derived action}. Fingers: THUMB 1, INDEX 2, MIDDLE 3. Actions: PRESS 1, RELEASE 2, TAP 3, DOUBLETAP 4, CLICK 5, UP 6,
 * DOWN 7, LEFT 8, RIGHT 9. Derived: SINGLE_TAP 1, DOUBLE_TAP 2, BUTTON_HOLD 3, BUTTON_RELEASE 4, the four directions 5-8.
 */
class BandGesture(val type: Int, val seq: Int, val finger: Int, val action: Int, val derived: Int)
