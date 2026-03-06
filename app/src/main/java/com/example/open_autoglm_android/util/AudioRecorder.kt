package com.example.open_autoglm_android.util

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.annotation.RequiresPermission

object AudioRecorder {
    private const val TAG = "AudioRecorder"
    // 音频参数（和豆包API要求一致）
    private const val SAMPLE_RATE = 16000 // 豆包ASR要求16000采样率
    private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO // 单声道
    private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT // PCM格式
    private var audioRecord: AudioRecord? = null
    private var isRecording = false
    private var recordThread: Thread? = null

    // 开始录音：采集语音并传给豆包
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun startRecording(onAudioData: (ByteArray) -> Unit) {
        if (isRecording) return
        isRecording = true

        // 计算最小缓冲区大小
        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (bufferSize == AudioRecord.ERROR_BAD_VALUE) {
            Log.e(TAG, "音频缓冲区大小计算失败")
            return
        }

        // 创建录音对象
        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC, // 麦克风源
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            bufferSize * 2 // 扩大缓冲区避免丢数据
        )

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "录音初始化失败")
            return
        }

        // 启动录音线程
        recordThread = Thread {
            audioRecord?.startRecording()
            val buffer = ByteArray(bufferSize)
            while (isRecording) {
                val readSize = audioRecord?.read(buffer, 0, buffer.size) ?: -1
                if (readSize > 0) {
                    // 把采集到的语音数据传给豆包
                    onAudioData(buffer.copyOf(readSize))
                }
            }
            // 停止录音
            audioRecord?.stop()
            audioRecord?.release()
            audioRecord = null
        }
        recordThread?.start()
        Log.d(TAG, "🎙️ 麦克风开始录音")
    }

    // 停止录音
    fun stopRecording() {
        isRecording = false
        recordThread?.join()
        recordThread = null
        Log.d(TAG, "🎙️ 麦克风停止录音")
    }

    // 检查录音权限（外部调用）
    fun isPermissionGranted(): Boolean {
        return audioRecord?.state == AudioRecord.STATE_INITIALIZED
    }
}