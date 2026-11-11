package moe.misakachan.chapssalddeok.domain.ai

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 앱이 보내는 오디오 규격: 16kHz·모노·16bit PCM. 서버가 WAV 헤더를 붙여 STT에 넘긴다. */
object Wav {
    const val SAMPLE_RATE = 16_000
    const val BYTES_PER_SECOND = SAMPLE_RATE * 2

    fun seconds(pcmBytes: Int): Double = pcmBytes.toDouble() / BYTES_PER_SECOND

    fun wrapPcm16kMono(pcm: ByteArray): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        header.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        header.putInt(SAMPLE_RATE).putInt(BYTES_PER_SECOND).putShort(2).putShort(16)
        header.put("data".toByteArray()).putInt(pcm.size)
        return header.array() + pcm
    }
}
