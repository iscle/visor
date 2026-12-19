package com.macedonga.visor.domain.model.assistant

enum class CameraAction(val tool: String, val title: String, val help: String, val confirmed: String) {
    TAKE_PHOTO(
        "take_photo", "Take photo",
        "Take a normal photo to keep on the glasses, without analyzing the scene. No image is returned. " +
            "Report failure rather than substituting look_at_view. At most one camera request per question.",
        "photo capture started",
    ),
    RECORD_VIDEO(
        "record_video", "Record video",
        "Start recording a normal video on the glasses. Use for requests to record or film a video. " +
            "The video stays on the glasses, not in image analysis. At most one camera request per question.",
        "video recording started",
    ),
    RECORD_HYPERLAPSE(
        "record_hyperlapse", "Record hyperlapse",
        "Start recording a hyperlapse on the glasses, only when the wearer asks for hyperlapse. " +
            "The video stays on the glasses. At most one camera request per question.",
        "hyperlapse recording started",
    ),
    STOP_RECORDING(
        "stop_recording", "Stop recording",
        "Stop recording video or hyperlapse on the glasses. This does not stop music or end the conversation. " +
            "It is available even when camera use is off. At most one camera request per question.",
        "video recording is stopped",
    ),
}
