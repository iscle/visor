package com.macedonga.visor.domain.model.assistant

enum class MediaControl(val what: String, val done: String) {
    PAUSE("Pause", "the music is paused"),
    RESUME("Resume", "the music plays again"),
    NEXT("Next track", "the next track plays"),
    PREVIOUS("Previous track", "the previous track plays"),
    STOP("Stop", "the music has stopped"),
    RESTART("Start over", "the track starts over"),
}
