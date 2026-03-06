package com.example.open_autoglm_android.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit

object WebSocketManager {
    private const val TAG = "WebSocketManager"
    // 替换为你的中间件地址（后续要搭建，现在先填占位符，测试时改）
    private const val WEB_SOCKET_URL = "ws://你的中间件IP:8080/auto-glm"
    private var webSocket: WebSocket? = null
    private var callback: WebSocketCallback? = null
    private val handler = Handler(Looper.getMainLooper())
    // 网络客户端配置（固定代码，不用改）
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // 回调接口：收到指令、音频、连接状态变化时通知APP
    interface WebSocketCallback {
        fun onCommandReceived(command: String) // 收到豆包的指令
        fun onAudioReceived(audioData: ByteArray) // 收到豆包的语音反馈
        fun onConnectStatusChanged(isConnected: Boolean) // 连接成功/断开
    }

    // 初始化：启动网络连接器
    fun init(context: Context, callback: WebSocketCallback) {
        this.callback = callback
        connect() // 自动连接中间件
    }

    // 建立网络连接（固定代码）
    private fun connect() {
        val request = Request.Builder().url(WEB_SOCKET_URL).build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                Log.d(TAG, "已连接到中间件（豆包AI通道打通）")
                handler.post { callback?.onConnectStatusChanged(true) }
                // 发送手机唯一标识（让中间件知道是哪台手机）
                sendMessage("{\"deviceId\":\"${android.os.Build.SERIAL}\"}")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                Log.d(TAG, "收到豆包AI的指令：$text")
                handler.post { callback?.onCommandReceived(text) }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                Log.d(TAG, "收到豆包AI的语音反馈（${bytes.size}字节）")
                handler.post { callback?.onAudioReceived(bytes.toByteArray()) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                Log.e(TAG, "连接失败：${t.message}（检查中间件是否启动）")
                handler.post { callback?.onConnectStatusChanged(false) }
                // 3秒后自动重试连接
                handler.postDelayed({ connect() }, 3000)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "连接已关闭：$reason")
                handler.post { callback?.onConnectStatusChanged(false) }
            }
        })
    }

    // 发送执行结果给豆包AI（固定代码）
    fun sendMessage(message: String) {
        webSocket?.send(message) ?: Log.e(TAG, "还没连接，发送失败")
    }

    // 断开连接（APP关闭时调用）
    fun disconnect() {
        webSocket?.close(1000, "APP主动断开")
        webSocket = null
    }
}