package com.macedonga.visor.domain.model.media

/**
 * One reassembled frame: the glasses' presentation time in microseconds, then Annex-B video. [seq]
 * counts frames, so a reader can tell one was lost and wait for the next keyframe.
 */
class VideoFrame(
    val seq: Long,
    val ptsUs: Long,
    val data: ByteArray,
    val arrivedNs: Long = System.nanoTime(),
    val codec: VideoCodec = VideoCodec.HEVC,
) {
    val isKey: Boolean by lazy { codec.isKeyFrame(data) }
}
