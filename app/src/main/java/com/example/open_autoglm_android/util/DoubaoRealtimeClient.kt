package com.example.open_autoglm_android.util

import android.app.Application
import android.content.Context
import android.util.Log
import org.json.JSONObject
import com.bytedance.speech.speechengine.SpeechEngine
import com.bytedance.speech.speechengine.SpeechEngineDefines
import com.bytedance.speech.speechengine.SpeechEngineGenerator
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

// 【删除这行错误导入】
// import com.bytedance.speech.speechengine.listeners.SpeechEngineListener

class DoubaoRealtimeClient private constructor() {
    private val tag = "DoubaoSpeechEngine"
    private var speechEngine: SpeechEngine? = null
    private var callback: DoubaoCallback? = null
    private var context: Context? = null
    // 累积 ASR 最终文本（用于在 ASR 结束时处理）
    private var lastFinalAsrText = ""
    // 上下文模式相关
    private var preferencesRepository: com.example.open_autoglm_android.data.PreferencesRepository? = null
    // 协程作用域，用于在回调中执行异步操作
    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // 默认配置（非敏感信息）
    private val defaultResourceId = "volc.speech.dialog"
    private val defaultUid = "auto_glm_user"
    private val aecModelPath = "aec.model"

    interface DoubaoCallback {
        fun onConnected()
        fun onDisconnected(errorMsg: String)
        fun onAsrTextReceived(text: String)  // 实时 ASR 文本（可能包含 interim 结果）
        fun onAsrEnded(finalText: String)    // ASR 识别结束时的最终文本
        fun onTtsAudioReceived(audioData: ByteArray)
        fun onChatResponseReceived(text: String)  // 豆包 Chat 回复文本
    }

    companion object {
        val instance: DoubaoRealtimeClient by lazy(mode = LazyThreadSafetyMode.SYNCHRONIZED) {
            DoubaoRealtimeClient()
        }
    }

    fun setCallback(callback: DoubaoCallback) {
        this.callback = callback
    }

    fun connect(context: Context) {
        this.context = context
        try {
            val application = context.applicationContext as Application
            // 初始化 PreferencesRepository
            preferencesRepository = com.example.open_autoglm_android.data.PreferencesRepository(context)
            
            // 调试：检查库的加载路径
            try {
                val abi = android.os.Build.SUPPORTED_ABIS[0]
                Log.d(tag, "📱 设备架构：${android.os.Build.SUPPORTED_ABIS.joinToString(", ")}")
                Log.d(tag, "📱 主要架构：$abi")
                
                // 检查应用的 nativeLibraryDir
                val nativeLibDir = context.applicationInfo.nativeLibraryDir
                Log.d(tag, "📂 原生库目录：$nativeLibDir")
                
                // 检查库文件是否存在
                val libFile = java.io.File(nativeLibDir, "libspeechengine.so")
                Log.d(tag, "📄 库文件路径：${libFile.absolutePath}")
                Log.d(tag, "📄 库文件存在：${libFile.exists()}")
                if (libFile.exists()) {
                    Log.d(tag, "📄 库文件大小：${libFile.length()} 字节")
                } else {
                    // 检查其他架构的目录
                    val baseDir = java.io.File(nativeLibDir).parentFile
                    if (baseDir != null && baseDir.exists()) {
                        val allLibDirs = baseDir.listFiles { file -> file.isDirectory && file.name.startsWith("lib") }
                        Log.d(tag, "📂 所有原生库目录：${allLibDirs?.joinToString(", ") { it.name }}")
                        allLibDirs?.forEach { dir ->
                            val libInDir = java.io.File(dir, "libspeechengine.so")
                            Log.d(tag, "📄 ${dir.name}/libspeechengine.so 存在：${libInDir.exists()}")
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(tag, "⚠️ 调试信息获取失败：${e.message}")
            }
            
            // 尝试手动加载原生库（如果 SDK 没有自动加载）
            try {
                System.loadLibrary("speechengine")
                Log.d(tag, "✅ 手动加载 libspeechengine.so 成功")
            } catch (e: UnsatisfiedLinkError) {
                Log.w(tag, "⚠️ 手动加载库失败，尝试使用 SDK 自动加载：${e.message}")
                Log.w(tag, "⚠️ 详细错误：${e.stackTraceToString()}")
                // 继续尝试 SDK 的自动加载
            }
            
            // 尝试加载原生库，如果失败则捕获异常
            try {
                SpeechEngineGenerator.PrepareEnvironment(context.applicationContext, application)
            } catch (e: UnsatisfiedLinkError) {
                val abi = android.os.Build.SUPPORTED_ABIS[0]
                val errorMsg = if (abi.contains("x86")) {
                    "原生库加载失败：豆包语音引擎 SDK 当前版本不支持 x86/x86_64 架构。\n" +
                    "设备架构：$abi\n" +
                    "SDK 支持的架构：armeabi-v7a, arm64-v8a\n" +
                    "解决方案：请在 ARM 架构的设备或模拟器上运行，或联系 SDK 提供商获取支持 x86_64 的版本。"
                } else {
                    "原生库加载失败：${e.message}。请确保 libspeechengine.so 已正确打包到 APK 中。可能的原因：1) 依赖库未正确下载；2) 原生库未包含在 APK 中；3) CPU 架构不匹配。"
                }
                Log.e(tag, errorMsg, e)
                Log.e(tag, "❌ 详细堆栈：${e.stackTraceToString()}")
                callback?.onDisconnected(errorMsg)
                return
            }

            // 从配置中读取豆包配置（必须由用户配置，无默认值，完全从用户设置读取）
            val preferencesRepository = com.example.open_autoglm_android.data.PreferencesRepository(context)
            val appId = kotlinx.coroutines.runBlocking { 
                preferencesRepository.getDoubaoAppIdSync()
            }
            val appKey = kotlinx.coroutines.runBlocking { 
                preferencesRepository.getDoubaoAppKeySync()
            }
            val token = kotlinx.coroutines.runBlocking { 
                preferencesRepository.getDoubaoTokenSync()
            }
            val resourceId = kotlinx.coroutines.runBlocking { 
                preferencesRepository.getDoubaoResourceIdSync() 
            }
            val uid = kotlinx.coroutines.runBlocking { 
                preferencesRepository.getDoubaoUidSync() 
            }

            // 详细日志：显示实际读取到的配置值（部分显示，保护隐私）
            Log.d(tag, "📋 从用户配置读取豆包配置：")
            Log.d(tag, "   - AppId: ${if (appId.isNullOrBlank()) "未配置" else "${appId.take(4)}...${appId.takeLast(2)}"}")
            Log.d(tag, "   - AppKey: ${if (appKey.isNullOrBlank()) "未配置" else "${appKey.take(4)}...${appKey.takeLast(4)}"}")
            Log.d(tag, "   - Token: ${if (token.isNullOrBlank()) "未配置" else "${token.take(4)}...${token.takeLast(4)}"}")
            Log.d(tag, "   - ResourceId: $resourceId")
            Log.d(tag, "   - Uid: $uid")

            // 检查必需的配置是否已设置（完全依赖用户配置，无任何默认值）
            if (appId.isNullOrBlank() || appKey.isNullOrBlank() || token.isNullOrBlank()) {
                val missingConfigs = mutableListOf<String>()
                if (appId.isNullOrBlank()) missingConfigs.add("App ID")
                if (appKey.isNullOrBlank()) missingConfigs.add("App Key")
                if (token.isNullOrBlank()) missingConfigs.add("Token")
                
                val errorMsg = "豆包实时对话配置不完整，缺少：${missingConfigs.joinToString("、")}。请在设置页面配置完整的豆包配置信息。"
                Log.e(tag, "❌ $errorMsg")
                Log.e(tag, "   当前配置状态：")
                Log.e(tag, "   - AppId: ${if (appId.isNullOrBlank()) "未配置" else "已配置（${appId.length}字符）"}")
                Log.e(tag, "   - AppKey: ${if (appKey.isNullOrBlank()) "未配置" else "已配置（${appKey.length}字符）"}")
                Log.e(tag, "   - Token: ${if (token.isNullOrBlank()) "未配置" else "已配置（${token.length}字符）"}")
                
                // 确保 callback 已设置后再调用（使用安全调用操作符避免智能转换问题）
                val currentCallback = callback
                if (currentCallback != null) {
                    currentCallback.onDisconnected(errorMsg)
                } else {
                    Log.e(tag, "⚠️ callback 未设置，无法通知连接失败")
                }
                return
            }

            speechEngine = SpeechEngineGenerator.getInstance()
            
            // 第一步：创建引擎实例
            speechEngine?.createEngine()
            
            // 第二步：设置配置（必须在 initEngine 之前）
            speechEngine?.apply {
                // 【必需配置】Engine Name
                setOptionString(SpeechEngineDefines.PARAMS_KEY_ENGINE_NAME_STRING, SpeechEngineDefines.DIALOG_ENGINE)
                
                // 【必需配置】鉴权相关
                setOptionString(SpeechEngineDefines.PARAMS_KEY_APP_ID_STRING, appId)
                setOptionString(SpeechEngineDefines.PARAMS_KEY_APP_KEY_STRING, appKey)
                setOptionString(SpeechEngineDefines.PARAMS_KEY_APP_TOKEN_STRING, token)
                setOptionString(SpeechEngineDefines.PARAMS_KEY_RESOURCE_ID_STRING, resourceId)
                setOptionString(SpeechEngineDefines.PARAMS_KEY_UID_STRING, uid)

                // 【必需配置】对话服务配置
                setOptionString(SpeechEngineDefines.PARAMS_KEY_DIALOG_ADDRESS_STRING, "wss://openspeech.bytedance.com")
                setOptionString(SpeechEngineDefines.PARAMS_KEY_DIALOG_URI_STRING, "/api/v3/realtime/dialogue")

                // 【可选配置】AEC 回声消除 - 检查模型文件是否存在
                // 注意：如果启用录音机和播放器，建议开启 AEC
                // 如果模型文件不存在，则禁用 AEC
                val aecModelExists = try {
                    val file = java.io.File(context.filesDir, aecModelPath)
                    if (file.exists() && file.length() > 0) {
                        Log.d(tag, "✅ AEC 模型文件已存在：${file.absolutePath}，大小：${file.length()} 字节")
                        true
                    } else {
                        // 尝试从 assets 复制
                        try {
                            context.assets.open(aecModelPath).use { input ->
                                file.parentFile?.mkdirs()
                                java.io.FileOutputStream(file).use { output ->
                                    input.copyTo(output)
                                }
                            }
                            if (file.exists() && file.length() > 0) {
                                Log.d(tag, "✅ AEC 模型文件已从 assets 复制到：${file.absolutePath}，大小：${file.length()} 字节")
                                true
                            } else {
                                Log.w(tag, "⚠️ AEC 模型文件复制后为空或不存在")
                                false
                            }
                        } catch (e: java.io.FileNotFoundException) {
                            Log.w(tag, "⚠️ AEC 模型文件不在 assets 中：$aecModelPath，将禁用 AEC")
                            false
                        } catch (e: Exception) {
                            Log.w(tag, "⚠️ 复制 AEC 模型文件失败：${e.message}，将禁用 AEC")
                            false
                        }
                    }
                } catch (e: Exception) {
                    Log.w(tag, "⚠️ 检查 AEC 模型文件失败：${e.message}，将禁用 AEC")
                    false
                }
                
                // 根据文档，同时启用录音机和播放器时建议开启 AEC
                // 但如果模型文件不存在，则必须禁用
                setOptionBoolean(SpeechEngineDefines.PARAMS_KEY_ENABLE_AEC_BOOL, aecModelExists)
                if (aecModelExists) {
                    val aecModelFile = java.io.File(context.filesDir, aecModelPath)
                    val aecModelPathStr = aecModelFile.absolutePath
                    setOptionString(SpeechEngineDefines.PARAMS_KEY_AEC_MODEL_PATH_STRING, aecModelPathStr)
                    Log.d(tag, "✅ AEC 已启用，模型路径：$aecModelPathStr")
                } else {
                    Log.d(tag, "ℹ️ AEC 已禁用（模型文件不可用）")
                }
                
                // 【可选配置】录音机配置
                setOptionString(SpeechEngineDefines.PARAMS_KEY_RECORDER_TYPE_STRING, SpeechEngineDefines.RECORDER_TYPE_RECORDER)

                // 【可选配置】日志级别（开发时使用 TRACE 最低级别，线上使用 WARN）
                // 注意：根据官方文档，TRACE 是最低级别，DEBUG 可能不存在
                try {
                    setOptionString(SpeechEngineDefines.PARAMS_KEY_LOG_LEVEL_STRING, SpeechEngineDefines.LOG_LEVEL_TRACE)
                } catch (e: Exception) {
                    // 如果 TRACE 不存在，尝试使用 DEBUG
                    try {
                        setOptionString(SpeechEngineDefines.PARAMS_KEY_LOG_LEVEL_STRING, SpeechEngineDefines.LOG_LEVEL_DEBUG)
                    } catch (e2: Exception) {
                        Log.w(tag, "⚠️ 设置日志级别失败，使用默认值：${e2.message}")
                    }
                }
                
                // 【可选配置】调试路径（设置为空字符串表示不保存日志文件）
                try {
                    setOptionString(SpeechEngineDefines.PARAMS_KEY_DEBUG_PATH_STRING, "")
                } catch (e: Exception) {
                    Log.w(tag, "⚠️ 设置调试路径失败：${e.message}")
                }
                
                // 【可选配置】播放器配置（默认开启）
                setOptionBoolean(SpeechEngineDefines.PARAMS_KEY_DIALOG_ENABLE_PLAYER_BOOL, true)
                
                Log.d(tag, "📋 SDK配置完成：")
                Log.d(tag, "   - Engine Name: ${SpeechEngineDefines.DIALOG_ENGINE}")
                Log.d(tag, "   - Dialog Address: wss://openspeech.bytedance.com")
                Log.d(tag, "   - Dialog URI: /api/v3/realtime/dialogue")
                Log.d(tag, "   - AEC Enabled: $aecModelExists")
                Log.d(tag, "   - Recorder Type: ${SpeechEngineDefines.RECORDER_TYPE_RECORDER}")
                Log.d(tag, "   - Player Enabled: true")
            }

            // 第三步：初始化引擎实例（返回错误码）
            // 根据文档，initEngine() 返回错误码，ERR_NO_ERROR (0) 表示成功
            // 注意：initEngine 会验证所有必需的配置项，如果配置错误会返回错误码
            Log.d(tag, "📤 开始初始化引擎...")
            
            // 确保在初始化前所有配置都已设置完成
            // 根据官方文档，initEngine 之前必须设置所有配置项
            val initResult = try {
                speechEngine?.initEngine() ?: -1
            } catch (e: Exception) {
                Log.e(tag, "❌ initEngine 调用异常：${e.message}", e)
                -1
            }
            
            Log.d(tag, "📤 引擎初始化结果：$initResult (ERR_NO_ERROR=${SpeechEngineDefines.ERR_NO_ERROR})")
            
            if (initResult != SpeechEngineDefines.ERR_NO_ERROR) {
                val errorMsg = "引擎初始化失败，错误码：$initResult"
                Log.e(tag, "❌ $errorMsg")
                Log.e(tag, "❌ 可能的原因：")
                Log.e(tag, "   1) SDK配置错误（检查必需的配置项是否都已正确设置）")
                Log.e(tag, "   2) 网络连接问题（检查网络权限和连接状态）")
                Log.e(tag, "   3) 鉴权信息无效（检查 AppId、AppKey、Token 是否正确）")
                Log.e(tag, "   4) 设备兼容性问题（检查设备架构和系统版本，SDK 仅支持 armeabi-v7a 和 arm64-v8a）")
                Log.e(tag, "   5) AEC 模型路径错误（如果启用了 AEC，检查模型文件路径是否正确）")
                Log.e(tag, "   6) ResourceId 错误（必须设置为 'volc.speech.dialog'）")
                Log.e(tag, "   7) 对话服务地址或 URI 配置错误")
                
                // 错误码 190002 通常是配置或网络问题
                if (initResult == 190002) {
                    Log.e(tag, "❌ 错误码 190002 常见原因：")
                    Log.e(tag, "   - 网络连接失败或超时")
                    Log.e(tag, "   - 鉴权信息（AppId/AppKey/Token）不正确")
                    Log.e(tag, "   - ResourceId 配置错误（应为 'volc.speech.dialog'）")
                    Log.e(tag, "   - 对话服务地址配置错误")
                }
                
                callback?.onDisconnected(errorMsg)
                return
            }
            
            Log.d(tag, "✅ 引擎初始化成功")
            
            // 第四步：设置 Context 和 Listener（必须在 initEngine 成功之后）
            speechEngine?.setContext(context)
            speechEngine?.setListener(object : SpeechEngine.SpeechListener {
                override fun onSpeechMessage(type: Int, data: ByteArray?, len: Int) {
                    if (data == null || len <= 0) return
                    val content = String(data, 0, len, Charsets.UTF_8)

                    when (type) {
                        SpeechEngineDefines.MESSAGE_TYPE_ENGINE_START -> {
                            Log.d(tag, "✅ 引擎启动成功：$content")
                            callback?.onConnected()
                        }
                        // SessionStarted 事件（事件ID 150），用于获取 dialog_id
                        150 -> {
                            Log.d(tag, "📋 收到 SessionStarted 事件：$content")
                            try {
                                val json = JSONObject(content)
                                val dialogId = json.optString("dialog_id", "")
                                if (dialogId.isNotEmpty()) {
                                    // 在协程中保存 dialog_id
                                    coroutineScope.launch {
                                        saveDialogId(dialogId)
                                    }
                                    Log.d(tag, "✅ 已获取 dialog_id: $dialogId")
                                } else {
                                    Log.w(tag, "⚠️ SessionStarted 事件中未找到 dialog_id")
                                }
                            } catch (e: Exception) {
                                Log.e(tag, "❌ 解析 SessionStarted 事件失败：${e.message}")
                            }
                        }
                        SpeechEngineDefines.MESSAGE_TYPE_DIALOG_ASR_INFO -> {
                            Log.d(tag, "🎤 ASR识别开始：用户开始说话")
                        }
                        SpeechEngineDefines.MESSAGE_TYPE_DIALOG_ASR_RESPONSE -> {
                            Log.d(tag, "📥 收到ASR文本：$content")
                            callback?.onAsrTextReceived(content)
                            
                            // 解析并提取最终文本（is_interim=false 时）
                            try {
                                val json = JSONObject(content)
                                val results = json.optJSONArray("results")
                                if (results != null && results.length() > 0) {
                                    val firstResult = results.getJSONObject(0)
                                    val isInterim = firstResult.optBoolean("is_interim", true)
                                    if (!isInterim) {
                                        val finalText = firstResult.optString("text", "")
                                        if (finalText.isNotEmpty()) {
                                            lastFinalAsrText = finalText
                                            Log.d(tag, "✅ ASR 最终文本已更新：$finalText")
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                Log.w(tag, "解析 ASR 响应失败：${e.message}")
                            }
                        }
                        SpeechEngineDefines.MESSAGE_TYPE_DIALOG_ASR_ENDED -> {
                            Log.d(tag, "🎤 ASR识别结束：用户停止说话")
                            // ASR 结束时，调用回调处理最终文本
                            if (lastFinalAsrText.isNotEmpty()) {
                                Log.d(tag, "📤 ASR 识别完成，最终文本：$lastFinalAsrText")
                                callback?.onAsrEnded(lastFinalAsrText)
                                lastFinalAsrText = ""  // 清空，准备下一次识别
                            } else {
                                Log.w(tag, "⚠️ ASR 结束但没有最终文本，可能识别失败")
                            }
                        }
                        SpeechEngineDefines.MESSAGE_TYPE_DIALOG_CHAT_RESPONSE -> {
                            Log.d(tag, "💬 Chat回复内容：$content")
                            // 解析 Chat 回复 JSON，提取文本内容
                            try {
                                val json = JSONObject(content)
                                // 尝试多种可能的字段名
                                val chatText = json.optString("content", "")
                                    .takeIf { it.isNotEmpty() }
                                    ?: json.optString("text", "")
                                    .takeIf { it.isNotEmpty() }
                                    ?: json.optString("message", "")
                                    .takeIf { it.isNotEmpty() }
                                    ?: content  // 如果都为空，使用原始内容
                                
                                if (chatText.isNotEmpty()) {
                                    // 通过回调发送豆包回复
                                    callback?.onChatResponseReceived(chatText)
                                }
                            } catch (e: Exception) {
                                Log.w(tag, "解析 Chat 回复失败，使用原始内容：${e.message}")
                                // 如果解析失败，直接使用原始内容
                                callback?.onChatResponseReceived(content)
                            }
                        }
                        SpeechEngineDefines.MESSAGE_TYPE_DIALOG_CHAT_ENDED -> {
                            Log.d(tag, "💬 Chat回复结束")
                        }
                        SpeechEngineDefines.MESSAGE_TYPE_DECODER_AUDIO_DATA -> {
                            Log.d(tag, "🔊 收到TTS音频：${data.size}字节")
                            callback?.onTtsAudioReceived(data)
                        }
                        SpeechEngineDefines.MESSAGE_TYPE_ENGINE_ERROR -> {
                            Log.e(tag, "❌ SDK错误：$content")
                            try {
                                val json = JSONObject(content)
                                // SDK 返回的错误格式：{"err_code":..., "err_msg":{...}}
                                val errorCode = json.optInt("err_code", json.optInt("error_code", -1))
                                val errMsgObj = json.optJSONObject("err_msg")
                                val errorMessage = if (errMsgObj != null) {
                                    // err_msg 可能是嵌套对象，尝试获取 error 字段
                                    errMsgObj.optString("error", errMsgObj.toString())
                                } else {
                                    json.optString("err_msg", json.optString("error_message", "未知错误"))
                                }
                                
                                val fullErrorMsg = when {
                                    errorCode != -1 -> "引擎错误，错误码：$errorCode，消息：$errorMessage"
                                    errorMessage.isNotEmpty() -> "引擎错误：$errorMessage"
                                    else -> "引擎错误：$content"
                                }
                                
                                Log.e(tag, fullErrorMsg)
                                Log.e(tag, "❌ 详细错误信息：$content")
                                
                                // 如果是 AppKey 错误，提供更明确的提示
                                if (errorMessage.contains("invalid X-Api-App-Key", ignoreCase = true)) {
                                    Log.e(tag, "❌ AppKey 验证失败，请检查 AppKey 配置是否正确")
                                }
                                
                                callback?.onDisconnected(fullErrorMsg)
                            } catch (e: Exception) {
                                Log.e(tag, "解析引擎错误消息失败：${e.message}", e)
                                Log.e(tag, "原始错误内容：$content")
                                callback?.onDisconnected("SDK错误：$content")
                            }
                        }
                        SpeechEngineDefines.MESSAGE_TYPE_ENGINE_STOP -> {
                            Log.d(tag, "🔌 引擎关闭：$content")
                            callback?.onDisconnected("SDK已断开")
                        }
                        else -> {
                            Log.d(tag, "📨 收到其他消息类型：$type，内容：$content")
                        }
                    }
                }
            })
            
            // 第五步：启动引擎（根据文档，应该先调用 SYNC_STOP 避免异步线程问题）
            Log.d(tag, "📤 准备启动引擎...")
            speechEngine?.sendDirective(SpeechEngineDefines.DIRECTIVE_SYNC_STOP_ENGINE, "")
            
            // 构建启动参数，根据上下文模式设置决定是否使用 dialog_id
            // 使用 runBlocking 同步等待参数构建（因为 connect 不是 suspend 函数）
            val startParams = runBlocking {
                buildStartSessionParams()
            }
            Log.d(tag, "📤 启动参数：$startParams")
            
            val startResult = speechEngine?.sendDirective(
                SpeechEngineDefines.DIRECTIVE_START_ENGINE, 
                startParams
            ) ?: -1
            
            Log.d(tag, "📤 启动引擎指令发送结果：$startResult (ERR_NO_ERROR=${SpeechEngineDefines.ERR_NO_ERROR})")
            
            if (startResult != SpeechEngineDefines.ERR_NO_ERROR) {
                val errorMsg = "启动引擎失败，错误码：$startResult"
                Log.e(tag, errorMsg)
                callback?.onDisconnected(errorMsg)
            } else {
                Log.d(tag, "✅ 启动引擎指令已发送，等待引擎启动回调...")
            }
            

        } catch (e: Exception) {
            val errorMsg = "SDK连接异常：${e.message}"
            Log.e(tag, errorMsg, e)
            callback?.onDisconnected(errorMsg)
        }
    }

    fun sendTextMessage(text: String) {
        try {
            // 使用 JSONObject 正确构建 JSON，避免转义问题
            val jsonObject = JSONObject().apply {
                put("content", text)
            }
            val json = jsonObject.toString()
            Log.d(tag, "📤 发送文本消息到豆包：$json")
            val result = speechEngine?.sendDirective(SpeechEngineDefines.DIRECTIVE_EVENT_CHAT_TEXT_QUERY, json)
            if (result != SpeechEngineDefines.ERR_NO_ERROR) {
                Log.e(tag, "❌ 发送文本消息失败，错误码：$result")
            }
        } catch (e: Exception) {
            Log.e(tag, "❌ 发送文本异常：${e.message}", e)
        }
    }

    fun sendAudioData(audioData: ByteArray) {
        try {
            speechEngine?.feedAudio(audioData, audioData.size)
        } catch (e: Exception) {
            Log.e(tag, "❌ 发送音频异常：${e.message}", e)
        }
    }

    fun disconnect() {
        try {
            // 根据文档，应该使用 SYNC_STOP 等待回调函数执行完成
            speechEngine?.sendDirective(SpeechEngineDefines.DIRECTIVE_SYNC_STOP_ENGINE, "")
            speechEngine?.destroyEngine()
            speechEngine = null
            Log.d(tag, "✅ SDK资源已释放")
        } catch (e: Exception) {
            Log.e(tag, "❌ 释放SDK失败：${e.message}", e)
        }
    }

    /**
     * 构建启动会话的参数 JSON
     * 根据上下文模式设置决定是否使用 dialog_id
     */
    private suspend fun buildStartSessionParams(): String {
        val dialogJson = JSONObject()
        dialogJson.put("bot_name", "豆包")
        
        // 检查是否启用上下文模式
        val contextModeEnabled = preferencesRepository?.getDoubaoContextModeEnabledSync() ?: false
        
        if (contextModeEnabled) {
            // 如果启用上下文模式，尝试使用保存的 dialog_id
            val savedDialogId = preferencesRepository?.getDoubaoDialogIdSync()
            if (!savedDialogId.isNullOrEmpty()) {
                dialogJson.put("dialog_id", savedDialogId)
                Log.d(tag, "✅ 上下文模式已启用，使用保存的 dialog_id: $savedDialogId")
            } else {
                Log.d(tag, "💡 上下文模式已启用，但未找到保存的 dialog_id，将使用新的会话")
            }
        } else {
            // 如果未启用上下文模式，清空 dialog_id（使用新会话）
            Log.d(tag, "💬 上下文模式未启用，使用新会话")
        }
        
        val result = JSONObject()
        result.put("dialog", dialogJson)
        return result.toString()
    }

    /**
     * 保存 dialog_id（在收到 SessionStarted 事件时调用）
     */
    suspend fun saveDialogId(dialogId: String) {
        try {
            preferencesRepository?.saveDoubaoDialogId(dialogId)
            Log.d(tag, "✅ 已保存 dialog_id: $dialogId")
        } catch (e: Exception) {
            Log.e(tag, "❌ 保存 dialog_id 失败：${e.message}")
        }
    }

    /**
     * 清空 dialog_id（在关闭上下文模式时调用）
     */
    suspend fun clearDialogId() {
        try {
            preferencesRepository?.clearDoubaoDialogId()
            Log.d(tag, "✅ 已清空 dialog_id")
        } catch (e: Exception) {
            Log.e(tag, "❌ 清空 dialog_id 失败：${e.message}")
        }
    }
}