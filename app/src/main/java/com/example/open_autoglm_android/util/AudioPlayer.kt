package com.example.open_autoglm_android.util  // 注意是util还是utils（单数/复数）
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log

class AudioPlayer {
    // 与豆包TTS参数严格匹配（24000采样率、单声道、16位PCM）
    private val SAMPLE_RATE = 24000
    private val CHANNEL_CONFIG = AudioFormat.CHANNEL_OUT_MONO
    private val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    private var audioTrack: AudioTrack? = null
    private var isPlaying = false

    // 播放PCM音频（核心：分批次写入+增大缓冲）
    fun playPcmAudio(audioData: ByteArray) {
        if (audioData.isEmpty()) {
            Log.w("AudioPlayer", "⚠️ 音频数据为空，跳过播放")
            return
        }
        try {
            // 计算最小缓冲大小（增大缓冲避免不足）
            val minBufferSize = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT
            ) * 2 // 缓冲翻倍

            // 初始化AudioTrack（使用VOICE_CALL流类型，优先语音音量）
            audioTrack = AudioTrack(
                AudioManager.STREAM_VOICE_CALL,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                minBufferSize,
                AudioTrack.MODE_STREAM
            )

            audioTrack?.let { track ->
                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    Log.e("AudioPlayer", "❌ AudioTrack初始化失败")
                    return
                }
                isPlaying = true
                track.play()

                // 分批次写入音频数据（避免一次性写入导致缓冲不足）
                val chunkSize = 512 // 每次写入512字节
                var offset = 0
                while (offset < audioData.size && isPlaying) {
                    val writeSize = if (audioData.size - offset < chunkSize) {
                        audioData.size - offset
                    } else {
                        chunkSize
                    }
                    // 写入音频数据
                    val bytesWritten = track.write(audioData, offset, writeSize)
                    if (bytesWritten < 0) {
                        Log.e("AudioPlayer", "❌ 音频写入失败，错误码：$bytesWritten")
                        break
                    }
                    offset += bytesWritten
                    // 短暂休眠，给缓冲留时间（避免underrun）
                    Thread.sleep(5)
                }
            }
        } catch (e: Exception) {
            Log.e("AudioPlayer", "❌ 播放音频失败: ${e.message}", e)
        } finally {
            stop() // 播放完成后停止
        }
    }

    // 停止播放
    fun stop() {
        try {
            isPlaying = false
            audioTrack?.let {
                if (it.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    it.stop()
                }
                it.release()
            }
            audioTrack = null
        } catch (e: Exception) {
            Log.e("AudioPlayer", "❌ 停止播放失败: ${e.message}", e)
        }
    }

    // 释放资源
    fun release() {
        stop()
    }
}