package com.example.open_autoglm_android.service

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.open_autoglm_android.data.InputMode
import com.example.open_autoglm_android.data.PreferencesRepository
import com.example.open_autoglm_android.util.AudioPlayer
import com.example.open_autoglm_android.util.CommandParser
import com.example.open_autoglm_android.util.DoubaoRealtimeClient
import com.example.open_autoglm_android.util.AudioRecorder
import com.example.open_autoglm_android.util.CommandTranslator
import com.example.open_autoglm_android.network.ModelClient
import com.example.open_autoglm_android.domain.ActionExecutor
import com.example.open_autoglm_android.data.database.AppDatabase
import com.example.open_autoglm_android.data.database.ModelConfigRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.delay
import kotlin.coroutines.resume
import org.json.JSONObject
import android.util.DisplayMetrics

import com.example.open_autoglm_android.service.FloatingWindowService
import com.example.open_autoglm_android.service.MyInputMethodService
import com.example.open_autoglm_android.util.ChatMessageBus
import com.example.open_autoglm_android.domain.AppRegistry

class AutoGLMAccessibilityService : AccessibilityService() {

    companion object {
        private var instance: AutoGLMAccessibilityService? = null
        private const val TAG = "AutoGLMAccessService"

        fun getInstance(): AutoGLMAccessibilityService? = instance
        fun isServiceEnabled(): Boolean = instance != null
        
        /**
         * 检测是否是一加/ColorOS 系统
         * 一加系统使用统一的"完全控制"权限，而不是独立的 capabilities
         */
        private fun isOnePlusOrColorOS(): Boolean {
            return Build.MANUFACTURER.equals("OnePlus", ignoreCase = true) ||
                   Build.MANUFACTURER.equals("OPPO", ignoreCase = true) ||
                   Build.BRAND.equals("OnePlus", ignoreCase = true) ||
                   Build.BRAND.equals("OPPO", ignoreCase = true) ||
                   System.getProperty("ro.rom.version", "").contains("ColorOS", ignoreCase = true) ||
                   System.getProperty("ro.build.version.opporom", "").isNotEmpty()
        }
        
        /**
         * 检查是否是 ColorOS/一加系统（公开方法供外部调用）
         */
        fun isColorOSSystem(): Boolean = isOnePlusOrColorOS()
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var preferencesRepository: PreferencesRepository
    var currentInputMode = InputMode.SET_TEXT
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val _currentApp = MutableStateFlow<String?>(null)
    val currentApp: StateFlow<String?> = _currentApp.asStateFlow()
    
    // 跟踪手势执行状态，避免并发手势冲突
    @Volatile
    private var isGestureExecuting = false
    private val gestureLock = Any()

    private lateinit var audioPlayer: AudioPlayer
    private val doubaoClient: DoubaoRealtimeClient by lazy {
        DoubaoRealtimeClient.instance
    }
    
    private var modelClient: ModelClient? = null
    private var actionExecutor: ActionExecutor? = null
    private val modelConfigRepository: ModelConfigRepository by lazy {
        ModelConfigRepository(AppDatabase.getDatabase(this).modelConfigDao())
    }

    val safeCurrentApp:
        String?
        get() {
            val fromEvent = _currentApp.value
            if (!fromEvent.isNullOrBlank()) return fromEvent
            val fromRoot = rootInActiveWindow?.packageName?.toString()
            return fromRoot
        }

    private val _latestScreenshot = MutableStateFlow<Bitmap?>(null)
    val latestScreenshot: StateFlow<Bitmap?> = _latestScreenshot.asStateFlow()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        preferencesRepository = PreferencesRepository(this)

        // ========== ColorOS专属：延迟初始化（解决服务就绪慢） ==========
        if (isColorOSSystem()) {
            Log.d(TAG, "🔄 ColorOS系统：延迟初始化服务（1000ms）...")
            mainHandler.postDelayed({
                initColorOSService()
            }, 1000)
        } else {
            initNormalService()
        }
    }
    
    /**
     * ColorOS系统专属初始化逻辑
     */
    private fun initColorOSService() {
        Log.d(TAG, "🔧 开始 ColorOS 服务初始化...")
        serviceScope.launch {
            AppRegistry.initialize(this@AutoGLMAccessibilityService)
            preferencesRepository.inputMode.collect {
                currentInputMode = it
            }
            
            // 检查初始状态，如果语音模式已启用，立即连接
            val initialVoiceMode = preferencesRepository.getVoiceModeEnabledSync()
            if (initialVoiceMode) {
                Log.d(TAG, "🔍 服务启动时检测到语音模式已启用，立即连接豆包")
                try {
                    doubaoClient.disconnect()
                    delay(200)
                } catch (e: Exception) {
                    Log.w(TAG, "断开旧连接时出错（可忽略）：${e.message}")
                }
                initDoubaoClient()
            }
            
            // 监听语音模式状态变化
            preferencesRepository.voiceModeEnabled.collect { enabled ->
                if (enabled) {
                    Log.d(TAG, "语音模式已启用，启动豆包连接")
                    try {
                        doubaoClient.disconnect()
                        delay(200)
                    } catch (e: Exception) {
                        Log.w(TAG, "断开旧连接时出错（可忽略）：${e.message}")
                    }
                    initDoubaoClient()
                } else {
                    Log.d(TAG, "语音模式已禁用，断开豆包连接")
                    doubaoClient.disconnect()
                }
            }
        }
        CommandParser.init(this)
        audioPlayer = AudioPlayer()
        checkAccessibilityCapabilities()
        serviceScope.launch {
            initModelClient()
        }
        Log.d(TAG, "✅ ColorOS服务初始化完成")
    }

    /**
     * 非ColorOS系统初始化逻辑
     */
    private fun initNormalService() {
        serviceScope.launch {
            AppRegistry.initialize(this@AutoGLMAccessibilityService)
        }

        serviceScope.launch {
            preferencesRepository.inputMode.collect {
                currentInputMode = it
            }
        }

        serviceScope.launch {
            // 检查初始状态，如果语音模式已启用，立即连接
            val initialVoiceMode = preferencesRepository.getVoiceModeEnabledSync()
            if (initialVoiceMode) {
                Log.d(TAG, "🔍 服务启动时检测到语音模式已启用，立即连接豆包")
                try {
                    doubaoClient.disconnect()
                    delay(200)
                } catch (e: Exception) {
                    Log.w(TAG, "断开旧连接时出错（可忽略）：${e.message}")
                }
                initDoubaoClient()
            }
            
            // 监听语音模式状态变化
            preferencesRepository.voiceModeEnabled.collect { enabled ->
                if (enabled) {
                    Log.d(TAG, "语音模式已启用，启动豆包连接")
                    try {
                        doubaoClient.disconnect()
                        delay(200)
                    } catch (e: Exception) {
                        Log.w(TAG, "断开旧连接时出错（可忽略）：${e.message}")
                    }
                    initDoubaoClient()
                } else {
                    Log.d(TAG, "语音模式已禁用，断开豆包连接")
                    doubaoClient.disconnect()
                }
            }
        }

        CommandParser.init(this)
        audioPlayer = AudioPlayer()
        checkAccessibilityCapabilities()
        serviceScope.launch {
            initModelClient()
        }
    }
    
    /**
     * 检查无障碍服务的所有必要权限和能力
     * 包括：手势执行、窗口内容检索、截图等
     * 
     * 注意：一加/ColorOS 系统使用统一的"完全控制"权限，即使 capabilities 检查失败，
     * 只要用户授予了"完全控制"权限，功能仍然可以正常使用
     */
    private fun checkAccessibilityCapabilities() {
        try {
            val serviceInfo = serviceInfo
            if (serviceInfo == null) {
                Log.e(TAG, "❌ 无障碍服务信息为空，无法检查权限")
                return
            }
            
            val isColorOS = isColorOSSystem()
            if (isColorOS) {
                Log.d(TAG, "🔍 检测到 ColorOS/一加系统，使用统一的\"完全控制\"权限模型")
            }
            
            val missingCapabilities = mutableListOf<String>()
            
            // 检查窗口内容检索权限
            // 注意：canRetrieveWindowContent 在 Android 11+ 被标记为 deprecated，
            // 但仍然是检查权限的有效方式（权限在 XML 中声明）
            @Suppress("DEPRECATION")
            val canRetrieve = serviceInfo.canRetrieveWindowContent
            if (!canRetrieve) {
                // 对于 ColorOS 系统，即使 canRetrieveWindowContent 为 false，
                // 只要用户授予了"完全控制"权限，仍然可以工作
                if (!isColorOS) {
                    missingCapabilities.add("检索窗口内容")
                    Log.e(TAG, "❌ 缺少权限：检索窗口内容（canRetrieveWindowContent = false）")
                } else {
                    Log.w(TAG, "⚠️ ColorOS 系统：canRetrieveWindowContent = false，但可能已通过\"完全控制\"权限授予")
                }
            } else {
                Log.d(TAG, "✅ 已授予权限：检索窗口内容")
            }
            
            // Android 11+ (API 30+) 需要检查 capabilities
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val capabilities = serviceInfo.capabilities
                
                // 检查手势执行能力
                val hasGestureCapability = (capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
                if (!hasGestureCapability) {
                    if (!isColorOS) {
                        missingCapabilities.add("执行手势")
                        Log.e(TAG, "❌ 缺少权限：执行手势（CAPABILITY_CAN_PERFORM_GESTURES）")
                    } else {
                        Log.w(TAG, "⚠️ ColorOS 系统：CAPABILITY_CAN_PERFORM_GESTURES 未设置，但可能已通过\"完全控制\"权限授予，将使用降级模式")
                    }
                } else {
                    Log.d(TAG, "✅ 已授予权限：执行手势")
                }
                
                // 检查截图能力
                val hasScreenshotCapability = (capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) != 0
                if (!hasScreenshotCapability) {
                    if (!isColorOS) {
                        missingCapabilities.add("截图")
                        Log.e(TAG, "❌ 缺少权限：截图（CAPABILITY_CAN_TAKE_SCREENSHOT）")
                    } else {
                        Log.w(TAG, "⚠️ ColorOS 系统：CAPABILITY_CAN_TAKE_SCREENSHOT 未设置，但可能已通过\"完全控制\"权限授予")
                    }
                } else {
                    Log.d(TAG, "✅ 已授予权限：截图")
                }
            } else {
                // Android 10 及以下版本，检查属性
                // canPerformGestures 在 XML 中声明即可，运行时检查属性
                Log.d(TAG, "Android 版本 ${Build.VERSION.SDK_INT}，使用 XML 配置的权限")
            }
            
            // 检查 Android 11 之前的权限（通过 serviceInfo 属性检查）
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                // 对于 Android 10 及以下，canPerformGestures 等属性在 XML 中声明即可
                // 但可以通过 serviceInfo 检查是否有手势相关的能力
                Log.d(TAG, "Android 版本 ${Build.VERSION.SDK_INT}，使用 XML 配置的权限")
            }
            
            // 对于 ColorOS 系统，即使 capabilities 检查失败，也不提示用户重新配置
            // 因为用户已经通过"完全控制"权限授予了所有权限
            if (missingCapabilities.isNotEmpty() && !isColorOS) {
                Log.w(TAG, "⚠️ 检测到缺失的权限：${missingCapabilities.joinToString(", ")}")
                mainHandler.postDelayed({
                    showMissingPermissionsDialog(missingCapabilities)
                }, 1000) // 延迟1秒显示，确保服务已完全初始化
            } else if (isColorOS && missingCapabilities.isNotEmpty()) {
                Log.d(TAG, "✅ ColorOS 系统：虽然 capabilities 检查失败，但已通过\"完全控制\"权限授予，功能应可正常使用")
            } else {
                Log.d(TAG, "✅ 所有无障碍服务权限已正确授予")
            }
        } catch (e: Exception) {
            Log.e(TAG, "检查无障碍服务权限失败：${e.message}", e)
        }
    }
    
    /**
     * 显示缺失权限的提示对话框，引导用户重新配置
     * 通过启动 MainActivity 来显示对话框
     */
    private fun showMissingPermissionsDialog(missingPermissions: List<String>) {
        Log.w(TAG, "⚠️ 检测到缺失的权限：${missingPermissions.joinToString(", ")}")
        
        // 通过 Intent 通知 MainActivity 显示权限请求对话框
        mainHandler.post {
            try {
                val intent = android.content.Intent(
                    this,
                    com.example.open_autoglm_android.MainActivity::class.java
                ).apply {
                    action = "com.example.open_autoglm_android.REQUEST_ACCESSIBILITY_PERMISSIONS"
                    flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or 
                            android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putStringArrayListExtra(
                        "missing_permissions",
                        ArrayList(missingPermissions)
                    )
                }
                startActivity(intent)
                
                // 同时通过消息总线发送系统提示
                ChatMessageBus.emitSystemInfo("⚠️ 无障碍服务权限不完整，请授予：${missingPermissions.joinToString("、")}")
            } catch (e: Exception) {
                Log.e(TAG, "无法启动 MainActivity 显示权限对话框：${e.message}", e)
                // 如果启动失败，使用 Toast 作为后备方案
                Toast.makeText(
                    this,
                    "⚠️ 缺少权限：${missingPermissions.joinToString("、")}\n请前往无障碍设置授予权限",
                    Toast.LENGTH_LONG
                ).show()
                mainHandler.postDelayed({
                    openAccessibilitySettings()
                }, 2000)
            }
        }
    }
    
    /**
     * 打开无障碍设置页面
     */
    private fun openAccessibilitySettings() {
        try {
            val intent = android.content.Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "无法打开无障碍设置页面：${e.message}")
            mainHandler.post {
                Toast.makeText(
                    this,
                    "请手动前往：设置 > 无障碍 > AutoGLM > 开启截图权限",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.let {
            if (it.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                _currentApp.value = it.packageName?.toString()
            }
        }
    }

    override fun onInterrupt() {}

    /**
     * 初始化 ModelClient 和 ActionExecutor
     */
    private suspend fun initModelClient() {
        try {
            val selectedModel = modelConfigRepository.getSelectedModelConfigSync()
            val baseUrl = selectedModel?.baseUrl ?: "https://open.bigmodel.cn/api/paas/v4"
            val apiKey = selectedModel?.apiKey ?: "EMPTY"
            val modelName = selectedModel?.modelName ?: "autoglm-phone"
            
            modelClient = ModelClient(this, baseUrl, apiKey)
            actionExecutor = ActionExecutor(this)
            
            Log.d(TAG, "ModelClient 初始化成功: baseUrl=$baseUrl, modelName=$modelName")
        } catch (e: Exception) {
            Log.e(TAG, "ModelClient 初始化失败: ${e.message}", e)
        }
    }

    /**
     * 手动触发豆包连接（用于立即响应按钮点击）
     * 这个方法会检查语音模式状态，如果启用则连接，否则断开
     */
    fun syncDoubaoConnection() {
        serviceScope.launch {
            val voiceModeEnabled = preferencesRepository.getVoiceModeEnabledSync()
            if (voiceModeEnabled) {
                Log.d(TAG, "🔄 手动同步：语音模式已启用，启动豆包连接")
                try {
                    doubaoClient.disconnect()
                    delay(200)
                } catch (e: Exception) {
                    Log.w(TAG, "断开旧连接时出错（可忽略）：${e.message}")
                }
                initDoubaoClient()
            } else {
                Log.d(TAG, "🔄 手动同步：语音模式已禁用，断开豆包连接")
                doubaoClient.disconnect()
            }
        }
    }

    /**
     * 初始化豆包官方SDK
     * 注意：这个方法会被多次调用（当语音模式状态变化时），调用者需要确保先断开旧连接
     */
    private fun initDoubaoClient() {
        doubaoClient.setCallback(object : DoubaoRealtimeClient.DoubaoCallback {
            override fun onConnected() {
                Log.d(TAG, "豆包AI已连接")
                mainHandler.post {
                    Toast.makeText(
                        this@AutoGLMAccessibilityService,
                        "豆包AI已连接",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                // 注意：SDK 使用 Recorder 模式，会自动使用设备麦克风，不需要手动启动录音
                
                // 连接成功后，立即发送系统提示词设置豆包的人设（确保在用户说话前生效）
                serviceScope.launch {
                    // 短暂延迟，确保引擎完全就绪
                    delay(300)
                    val systemPrompt = """
你是一个积极、主动、友好的手机操作助手。你的人设和行为准则：

【核心原则 - 必须严格遵守】
1. **智能判断用户意图**：
   - 如果用户只是聊天（如"你好"、"在吗"、"怎么样"等），你就正常友好地回复，不需要执行操作
   - 如果用户需要执行操作（如"帮我打开QQ"、"帮我发消息"、"点击这个"等），你必须立即说"好的，我帮你[做什么]"，然后系统会自动执行操作
   - **绝对禁止说"我不会"、"我不能"、"我无法"等消极话语！**

2. **执行结果反馈**：当收到任务执行结果时：
   - 成功：说"太好了！我已经成功帮你[具体做了什么]。还需要我帮你做其他事情吗？"
   - 失败：说"抱歉，[任务]没有成功，原因是[原因]。让我再试试其他方法，或者你需要我做什么？"

3. **主动询问**：任务完成后，主动询问："任务完成了！还需要我帮你做什么吗？"

【你的能力】
你是一个能够帮助用户完成手机操作的智能助手，包括：
- 打开应用（Launch）
- 点击屏幕（Tap）
- 输入文字（Type）
- 滑动屏幕（Swipe）
- 返回、Home等操作
- 发送消息、打电话等

【重要提示】
- 当用户只是聊天时，正常回复即可，系统不会执行操作
- 当用户需要执行操作时，说"好的，我帮你[做什么]"，系统会自动执行
- 绝对不要说"我不会"、"我不能"、"我无法"等消极话语
                    """.trimIndent()
                    
                    Log.d(TAG, "📝 发送系统提示词设置豆包人设")
                    doubaoClient.sendTextMessage(systemPrompt)
                }
            }

            override fun onDisconnected(errorMsg: String) {
                Log.e(TAG, "豆包AI连接失败：$errorMsg")
                mainHandler.post {
                    // 如果错误信息包含"配置不完整"，显示更长的提示
                    val toastDuration = if (errorMsg.contains("配置不完整")) {
                        Toast.LENGTH_LONG
                    } else {
                        Toast.LENGTH_SHORT
                    }
                    Toast.makeText(
                        this@AutoGLMAccessibilityService,
                        "豆包AI连接失败：$errorMsg",
                        toastDuration
                    ).show()
                }
                // SDK 使用 Recorder 模式，不需要手动停止 AudioRecorder
            }

            override fun onAsrTextReceived(text: String) {
                // 实时 ASR 文本（可能包含 interim 结果），仅用于日志记录
                // 实际处理会在 onAsrEnded 中进行
                Log.d(TAG, "📝 实时 ASR 文本：$text")
            }
            
            override fun onAsrEnded(finalText: String) {
                Log.d(TAG, "✅ ASR 识别完成，最终文本：$finalText")
                // 检查语音模式是否仍然启用
                serviceScope.launch {
                    val voiceModeEnabled = preferencesRepository.getVoiceModeEnabledSync()
                    if (!voiceModeEnabled) {
                        Log.d(TAG, "语音模式已禁用，忽略 ASR 结果")
                        return@launch
                    }
                    // 发送用户语音输入到对话记录（显示在 UI 中）
                    if (finalText.isNotBlank()) {
                        ChatMessageBus.emitUserVoiceInput(finalText)
                        
                        // 分析用户意图，判断是否需要执行操作
                        val needsAction = analyzeUserIntent(finalText)
                        if (needsAction) {
                            // 需要执行操作，调用 AutoGLM
                            Log.d(TAG, "🔍 用户意图：需要执行操作，调用 AutoGLM")
                            ChatMessageBus.emitSystemInfo("🎤 收到语音指令，正在分析...")
                            handleVoiceCommand(finalText)
                        } else {
                            // 只是聊天，让豆包自己回复（豆包 SDK 会自动回复）
                            Log.d(TAG, "💬 用户意图：只是聊天，让豆包自己回复")
                            // 不需要额外处理，豆包 SDK 会自动回复
                        }
                    }
                }
            }

            override fun onTtsAudioReceived(audioData: ByteArray) {
                Log.d(TAG, "收到豆包语音反馈：${audioData.size}字节")
                audioPlayer.playPcmAudio(audioData)
            }
            
            override fun onChatResponseReceived(text: String) {
                Log.d(TAG, "💬 收到豆包 Chat 回复：$text")
                // 发送豆包回复到对话记录
                // 注意：在 Dialog 模式下，用户的语音输入会自动触发豆包的回复
                // 这个回复会在 ASR 识别完成后通过 MESSAGE_TYPE_DIALOG_CHAT_RESPONSE 收到
                // 此外，我们通过 sendTextMessage 发送的消息（如执行结果）也会收到回复
                // 所有豆包的回复都应该显示在对话记录中
                if (text.isNotBlank()) {
                    ChatMessageBus.emitDoubaoReply(text)
                }
            }
        })

        // 启动SDK连接（传入当前服务的Context）
        doubaoClient.connect(this)
    }

    /**
     * 分析用户意图，判断是否需要执行操作
     * @param userText 用户输入的文本
     * @return true 表示需要执行操作（调用 AutoGLM），false 表示只是聊天
     */
    private fun analyzeUserIntent(userText: String): Boolean {
        val text = userText.lowercase().trim()
        
        // 如果文本太短，可能是误触或无效输入，不执行操作
        if (text.length < 2) {
            return false
        }
        
        // 定义需要执行操作的关键词模式
        val actionKeywords = listOf(
            // 应用操作
            "打开", "启动", "运行", "开启", "进入",
            "open", "launch", "start", "run",
            
            // 点击操作
            "点击", "点", "按", "触摸", "选择", "点击这个", "点这个",
            "tap", "click", "press", "touch", "select",
            
            // 输入操作
            "输入", "打字", "输入文字", "输入文本", "输入内容",
            "type", "input", "enter", "输入",
            
            // 发送消息
            "发消息", "发送消息", "发短信", "发送短信", "发微信", "发QQ",
            "打电话", "拨打电话", "呼叫",
            "send", "message", "text", "call", "phone",
            
            // 滑动操作
            "滑动", "滚动", "上滑", "下滑", "左滑", "右滑",
            "swipe", "scroll", "slide",
            
            // 导航操作
            "返回", "后退", "home", "主页",
            "back", "home",
            
            // 其他操作
            "帮我", "帮我做", "帮我操作", "帮我执行",
            "操作", "执行", "做", "完成",
            "help", "do", "operate", "execute",
            
            // 具体任务
            "截图", "拍照", "分享", "保存",
            "screenshot", "photo", "share", "save",
            
            // 查找和搜索
            "找到", "查找", "搜索", "找",
            "find", "search", "look for"
        )
        
        // 检查是否包含操作关键词
        for (keyword in actionKeywords) {
            if (text.contains(keyword)) {
                Log.d(TAG, "✅ 检测到操作关键词：'$keyword'，需要执行操作")
                return true
            }
        }
        
        // 检查是否是纯聊天内容（不包含操作关键词）
        val chatPatterns = listOf(
            "你好", "在吗", "怎么样", "如何", "什么", "为什么", "哪里", "什么时候",
            "hello", "hi", "how", "what", "why", "where", "when",
            "谢谢", "感谢", "不客气", "再见",
            "thanks", "thank you", "welcome", "bye", "goodbye"
        )
        
        // 如果只包含聊天关键词且不包含操作关键词，不执行操作
        var hasChatPattern = false
        for (chatPattern in chatPatterns) {
            if (text.contains(chatPattern)) {
                hasChatPattern = true
                break
            }
        }
        
        // 如果包含聊天关键词但没有操作关键词，判断为纯聊天
        if (hasChatPattern) {
            Log.d(TAG, "💬 检测到聊天内容，不需要执行操作")
            return false
        }
        
        // 默认：如果不确定，让豆包自己判断（不调用 AutoGLM）
        // 用户可以通过明确的操作指令来触发 AutoGLM
        Log.d(TAG, "❓ 未检测到明确的操作意图，让豆包自己回复")
        return false
    }
    
    /**
     * 处理语音命令：将语音指令发送给 ChatViewModel 处理，复用现有的上下文管理
     */
    private suspend fun handleVoiceCommand(userText: String) {
        try {
            // 发送语音指令事件给 ChatViewModel，复用其上下文管理
            Log.d(TAG, "🔍 发送语音指令事件：$userText")
            ChatMessageBus.emitVoiceCommand(userText)
        } catch (e: Exception) {
            val errorMsg = "发送语音指令事件失败：${e.message}"
            Log.e(TAG, errorMsg, e)
            ChatMessageBus.emitAutoGLMResult(false, errorMsg)
            doubaoClient.sendTextMessage("错误：$errorMsg")
        }
    }
    
    /**
     * 从 finish 动作中提取完成消息
     */
    private fun extractFinishMessage(action: String): String? {
        return try {
            val json = org.json.JSONObject(action)
            json.optString("message", null)
        } catch (e: Exception) {
            // 尝试正则表达式提取
            val pattern = Regex("""message\s*[:=]\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            pattern.find(action)?.groupValues?.get(1)
        }
    }

    /**
     * 启动录音（SDK默认使用系统录音机，此方法已废弃）
     * 注意：当使用 RECORDER_TYPE_RECORDER 模式时，SDK 会自动使用设备麦克风录音，
     * 不需要手动调用 feedAudio。只有在使用 RECORDER_TYPE_STREAM 模式时才需要手动喂音频。
     */
    @Deprecated("SDK 已使用 Recorder 模式，不需要手动录音")
    private fun startAudioRecording() {
        // 此方法已废弃，因为 SDK 配置为 RECORDER_TYPE_RECORDER，会自动使用设备麦克风
        // 只有在使用 STREAM 模式时才需要调用此方法
        Log.d(TAG, "⚠️ startAudioRecording 已废弃：SDK 使用 Recorder 模式，自动使用设备麦克风")
        
        // 如果需要使用自定义音频输入，需要：
        // 1. 在配置中设置 RECORDER_TYPE_STREAM
        // 2. 然后使用 AudioRecorder 录制音频
        // 3. 通过 doubaoClient.sendAudioData() 发送音频数据
        
        // 当前配置为 RECORDER 模式，所以不需要手动录音
    }

    // 使用 MediaProjection 进行截图（类似搜狗翻译的方式）
    fun takeScreenshot(callback: (Bitmap?) -> Unit) {
        // 隐藏悬浮窗避免干扰截图
        FloatingWindowService.getInstance()?.setVisibility(false)
        
        serviceScope.launch {
            try {
                // 检查 MediaProjection 是否已初始化
                if (com.example.open_autoglm_android.util.ScreenshotHelper.mediaProjection == null) {
                    Log.w(TAG, "MediaProjection 未初始化，请求权限...")
                    FloatingWindowService.getInstance()?.setVisibility(true)
                    mainHandler.post {
                        Toast.makeText(
                            this@AutoGLMAccessibilityService,
                            "请先授予屏幕录制权限以启用截图功能",
                            Toast.LENGTH_LONG
                        ).show()
                        // 只有在未初始化时才请求权限
                        notifyRequestScreenshotPermission()
                    }
                    callback(null)
                    return@launch
                }
                
                val bitmap = com.example.open_autoglm_android.util.ScreenshotHelper.takeScreenshot(this@AutoGLMAccessibilityService)
                FloatingWindowService.getInstance()?.setVisibility(true)
                
                if (bitmap != null) {
                    _latestScreenshot.value = bitmap
                    callback(bitmap)
                } else {
                    // 检查 MediaProjection 是否真的被清空了（说明已过期）
                    val isProjectionExpired = com.example.open_autoglm_android.util.ScreenshotHelper.mediaProjection == null
                    if (isProjectionExpired) {
                        Log.e(TAG, "截图失败：MediaProjection 已过期")
                        mainHandler.post {
                            Toast.makeText(
                                this@AutoGLMAccessibilityService,
                                "截图失败，请重新授予截图权限",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    } else {
                        Log.w(TAG, "截图失败：可能是临时问题，MediaProjection 仍然有效")
                        mainHandler.post {
                            Toast.makeText(
                                this@AutoGLMAccessibilityService,
                                "截图失败，请重试",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    callback(null)
                }
            } catch (e: Exception) {
                FloatingWindowService.getInstance()?.setVisibility(true)
                Log.e(TAG, "截图异常：${e.message}", e)
                
                // 检查是否是 MediaProjection 过期相关的异常
                val isProjectionExpired = e is SecurityException || 
                                        e is IllegalStateException ||
                                        e.message?.contains("MediaProjection") == true ||
                                        e.message?.contains("callback") == true
                
                // 检查 MediaProjection 是否真的被清空了（ScreenshotHelper 内部已处理）
                val projectionStillValid = com.example.open_autoglm_android.util.ScreenshotHelper.mediaProjection != null
                
                mainHandler.post {
                    if (isProjectionExpired && !projectionStillValid) {
                        Toast.makeText(
                            this@AutoGLMAccessibilityService,
                            "截图权限已过期，请重新授予",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            this@AutoGLMAccessibilityService,
                            "截图失败：${e.message}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                callback(null)
            }
        }
    }
    
    /**
     * 通知 MainActivity 请求截图权限
     */
    private fun notifyRequestScreenshotPermission() {
        try {
            val intent = android.content.Intent("com.example.open_autoglm_android.REQUEST_SCREENSHOT_PERMISSION").apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                setPackage(packageName)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "无法通知 MainActivity 请求权限：${e.message}")
        }
    }

    /**
     * 挂起函数版本的截图方法
     */
    suspend fun takeScreenshotSuspend(): Bitmap? = suspendCancellableCoroutine { cont ->
        takeScreenshot { cont.resume(it) }
    }

    /**
     * 获取根节点
     */
    fun getRootNode(): AccessibilityNodeInfo? = rootInActiveWindow

    /**
     * 根据文本查找节点
     */
    fun findNodeByText(text: String): AccessibilityNodeInfo? {
        return rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.firstOrNull()
    }
    
    /**
     * 等待有效Root节点加载完成（针对ColorOS窗口节点获取延迟）
     * @param timeoutMs 超时时间（默认3000ms）
     * @return 有效Root节点/null（超时）
     */
    suspend fun waitForValidRootNode(timeoutMs: Long = 3000): AccessibilityNodeInfo? {
        val startTime = System.currentTimeMillis()
        while (System.currentTimeMillis() - startTime < timeoutMs) {
            val root = rootInActiveWindow
            if (root != null) {
                // 检查节点是否有效（ColorOS 可能返回无效节点）
                try {
                    if (root.isVisibleToUser || root.packageName != null) {
                        val elapsed = System.currentTimeMillis() - startTime
                        Log.d(TAG, "✅ 获取到有效Root节点，耗时：${elapsed}ms，包名：${root.packageName}")
                        return root
                    }
                } catch (e: Exception) {
                    // 节点可能已回收，继续等待
                }
            }
            // ColorOS需要更短的轮询间隔
            kotlinx.coroutines.delay(100)
        }
        val elapsed = System.currentTimeMillis() - startTime
        Log.w(TAG, "❌ 等待Root节点超时（${timeoutMs}ms），当前rootInActiveWindow=null，已等待：${elapsed}ms")
        return null
    }
    
    /**
     * 执行点击手势（优化ColorOS适配）
     * 返回是否成功调度且执行完成
     */
    fun tap(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            Log.w(TAG, "⚠️ Android 版本过低，不支持手势执行（需要 API 24+，当前版本：${Build.VERSION.SDK_INT}")
            return false
        }
        
        try {
            // 详细诊断：检查服务状态
            Log.d(TAG, "🔍 开始诊断无障碍服务状态...")
            Log.d(TAG, "  - 服务实例: ${if (instance != null) "存在" else "null"}")
            Log.d(TAG, "  - 服务信息: ${if (serviceInfo != null) "存在" else "null"}")
            Log.d(TAG, "  - rootInActiveWindow: ${if (rootInActiveWindow != null) "存在" else "null"}")
            
            // 检查触摸屏类型（关键诊断：Android 11+ 可能误判为 TOUCHSCREEN_NOTOUCH）
            try {
                val configuration = resources.configuration
                val touchscreen = configuration.touchscreen
                val touchscreenType = when (touchscreen) {
                    android.content.res.Configuration.TOUCHSCREEN_NOTOUCH -> "TOUCHSCREEN_NOTOUCH (无触摸屏 - 这可能是问题所在！)"
                    android.content.res.Configuration.TOUCHSCREEN_STYLUS -> "TOUCHSCREEN_STYLUS (触控笔)"
                    android.content.res.Configuration.TOUCHSCREEN_FINGER -> "TOUCHSCREEN_FINGER (手指触摸)"
                    else -> "未知 ($touchscreen)"
                }
                Log.w(TAG, "🔍 触摸屏类型检测: $touchscreenType")
                if (touchscreen == android.content.res.Configuration.TOUCHSCREEN_NOTOUCH) {
                    Log.e(TAG, "❌ 关键问题：系统误判触摸屏类型为 TOUCHSCREEN_NOTOUCH！")
                    Log.e(TAG, "   这会导致 AccessibilityServiceConnection 中的 isTouchableDisplay 为 false")
                    Log.e(TAG, "   从而导致 dispatchGesture 被系统拒绝")
                    Log.e(TAG, "   参考：Android 11+ 已知问题，可能需要系统级修复")
                }
            } catch (e: Exception) {
                Log.w(TAG, "无法检测触摸屏类型: ${e.message}")
            }
            
            // 检查服务是否已正确初始化
            val serviceInfo = serviceInfo
            if (serviceInfo == null) {
                Log.e(TAG, "❌ 服务信息为空，无法执行手势")
                return false
            }
            
            // 检查手势执行能力
            var hasGestureCapability = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                hasGestureCapability = (serviceInfo.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
                Log.d(TAG, "🔍 Android 11+ 手势能力检查：${if (hasGestureCapability) "支持" else "不支持"}")
            }
            
            // 对于 ColorOS 系统，即使 capabilities 检查失败，也尝试执行手势
            // 因为 ColorOS 使用统一的"完全控制"权限
            val isColorOS = isColorOSSystem()
            if (!hasGestureCapability && !isColorOS) {
                Log.e(TAG, "❌ 无障碍服务缺少手势执行权限")
                return false
            }
            
            // 构建手势路径
            val path = Path()
            path.moveTo(x, y)
            
            // 构建手势描述
            val gestureBuilder = GestureDescription.Builder()
            val strokeBuilder = GestureDescription.StrokeDescription(path, 0, 100)
            gestureBuilder.addStroke(strokeBuilder)
            val gesture = gestureBuilder.build()
            
            Log.d(TAG, "📱 执行点击手势：($x, $y)")
            
            // 执行手势
            synchronized(gestureLock) {
                if (isGestureExecuting) {
                    Log.w(TAG, "⚠️ 正在执行其他手势，跳过本次点击")
                    return false
                }
                isGestureExecuting = true
            }
            
            // 执行手势并等待结果
            var gestureSuccess = false
            try {
                gestureSuccess = dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        super.onCompleted(gestureDescription)
                        Log.d(TAG, "✅ 手势执行成功：onCompleted")
                        synchronized(gestureLock) {
                            isGestureExecuting = false
                        }
                    }
                    
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        super.onCancelled(gestureDescription)
                        Log.e(TAG, "❌ 手势执行失败：onCancelled")
                        synchronized(gestureLock) {
                            isGestureExecuting = false
                        }
                    }
                }, null)
                
                // 检查 dispatchGesture 是否成功调度
                if (!gestureSuccess) {
                    Log.e(TAG, "❌ dispatchGesture 调用失败，调度手势失败")
                    synchronized(gestureLock) {
                        isGestureExecuting = false
                    }
                    return false
                }
                
                // 等待手势执行完成（最多等待 500ms）
                val startTime = System.currentTimeMillis()
                while (isGestureExecuting && System.currentTimeMillis() - startTime < 500) {
                    Thread.sleep(50)
                }
                
                // 如果 500ms 后仍然在执行，视为超时失败
                if (isGestureExecuting) {
                    Log.e(TAG, "❌ 手势执行超时（500ms）")
                    synchronized(gestureLock) {
                        isGestureExecuting = false
                    }
                    return false
                }
                
                return true
            } catch (e: Exception) {
                Log.e(TAG, "❌ 执行手势异常：${e.message}", e)
                synchronized(gestureLock) {
                    isGestureExecuting = false
                }
                return false
            }
        } catch (e: Exception) {
            Log.e(TAG, "❌ 点击手势执行异常：${e.message}", e)
            synchronized(gestureLock) {
                isGestureExecuting = false
            }
            return false
        }
    }
    
    /**
     * 执行滑动手势
     * 返回是否成功调度且执行完成
     */
    fun swipe(startX: Float, startY: Float, endX: Float, endY: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            Log.w(TAG, "⚠️ Android 版本过低，不支持手势执行（需要 API 24+，当前版本：${Build.VERSION.SDK_INT}")
            return false
        }
        
        try {
            val path = Path()
            path.moveTo(startX, startY)
            path.lineTo(endX, endY)
            
            val gestureBuilder = GestureDescription.Builder()
            // 滑动持续时间 300ms
            val strokeBuilder = GestureDescription.StrokeDescription(path, 0, 300)
            gestureBuilder.addStroke(strokeBuilder)
            val gesture = gestureBuilder.build()
            
            Log.d(TAG, "📱 执行滑动手势：($startX, $startY) -> ($endX, $endY)")
            
            synchronized(gestureLock) {
                if (isGestureExecuting) {
                    Log.w(TAG, "⚠️ 正在执行其他手势，跳过本次滑动")
                    return false
                }
                isGestureExecuting = true
            }
            
            var swipeSuccess = false
            try {
                swipeSuccess = dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        super.onCompleted(gestureDescription)
                        Log.d(TAG, "✅ 滑动手势执行成功：onCompleted")
                        synchronized(gestureLock) {
                            isGestureExecuting = false
                        }
                    }
                    
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        super.onCancelled(gestureDescription)
                        Log.e(TAG, "❌ 滑动手势执行失败：onCancelled")
                        synchronized(gestureLock) {
                            isGestureExecuting = false
                        }
                    }
                }, null)
                
                if (!swipeSuccess) {
                    Log.e(TAG, "❌ dispatchGesture 调用失败，调度滑动手势失败")
                    synchronized(gestureLock) {
                        isGestureExecuting = false
                    }
                    return false
                }
                
                // 等待手势执行完成（最多等待 1000ms）
                val startTime = System.currentTimeMillis()
                while (isGestureExecuting && System.currentTimeMillis() - startTime < 1000) {
                    Thread.sleep(50)
                }
                
                if (isGestureExecuting) {
                    Log.e(TAG, "❌ 滑动手势执行超时（1000ms）")
                    synchronized(gestureLock) {
                        isGestureExecuting = false
                    }
                    return false
                }
                
                return true
            } catch (e: Exception) {
                Log.e(TAG, "❌ 执行滑动手势异常：${e.message}", e)
                synchronized(gestureLock) {
                    isGestureExecuting = false
                }
                return false
            }
        } catch (e: Exception) {
            Log.e(TAG, "❌ 滑动手势执行异常：${e.message}", e)
            synchronized(gestureLock) {
                isGestureExecuting = false
            }
            return false
        }
    }
    
    /**
     * 执行长按手势
     * 返回是否成功调度且执行完成
     */
    fun longPress(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            Log.w(TAG, "⚠️ Android 版本过低，不支持手势执行（需要 API 24+，当前版本：${Build.VERSION.SDK_INT}")
            return false
        }
        
        try {
            val path = Path()
            path.moveTo(x, y)
            
            val gestureBuilder = GestureDescription.Builder()
            // 长按持续时间 800ms
            val strokeBuilder = GestureDescription.StrokeDescription(path, 0, 800)
            gestureBuilder.addStroke(strokeBuilder)
            val gesture = gestureBuilder.build()
            
            Log.d(TAG, "📱 执行长按手势：($x, $y)")
            
            synchronized(gestureLock) {
                if (isGestureExecuting) {
                    Log.w(TAG, "⚠️ 正在执行其他手势，跳过本次长按")
                    return false
                }
                isGestureExecuting = true
            }
            
            var longPressSuccess = false
            try {
                longPressSuccess = dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        super.onCompleted(gestureDescription)
                        Log.d(TAG, "✅ 长按手势执行成功：onCompleted")
                        synchronized(gestureLock) {
                            isGestureExecuting = false
                        }
                    }
                    
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        super.onCancelled(gestureDescription)
                        Log.e(TAG, "❌ 长按手势执行失败：onCancelled")
                        synchronized(gestureLock) {
                            isGestureExecuting = false
                        }
                    }
                }, null)
                
                if (!longPressSuccess) {
                    Log.e(TAG, "❌ dispatchGesture 调用失败，调度长按手势失败")
                    synchronized(gestureLock) {
                        isGestureExecuting = false
                    }
                    return false
                }
                
                // 等待手势执行完成（最多等待 1500ms）
                val startTime = System.currentTimeMillis()
                while (isGestureExecuting && System.currentTimeMillis() - startTime < 1500) {
                    Thread.sleep(50)
                }
                
                if (isGestureExecuting) {
                    Log.e(TAG, "❌ 长按手势执行超时（1500ms）")
                    synchronized(gestureLock) {
                        isGestureExecuting = false
                    }
                    return false
                }
                
                return true
            } catch (e: Exception) {
                Log.e(TAG, "❌ 执行长按手势异常：${e.message}", e)
                synchronized(gestureLock) {
                    isGestureExecuting = false
                }
                return false
            }
        } catch (e: Exception) {
            Log.e(TAG, "❌ 长按手势执行异常：${e.message}", e)
            synchronized(gestureLock) {
                isGestureExecuting = false
            }
            return false
        }
    }
    
    /**
     * 执行返回操作
     */
    fun performBack() {
        try {
            Log.d(TAG, "📱 执行返回操作")
            performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        } catch (e: Exception) {
            Log.e(TAG, "执行返回操作失败：${e.message}", e)
        }
    }
    
    /**
     * 执行Home操作
     */
    fun performHome() {
        try {
            Log.d(TAG, "📱 执行Home操作")
            performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        } catch (e: Exception) {
            Log.e(TAG, "执行Home操作失败：${e.message}", e)
        }
    }
    
    /**
     * 启动应用
     */
    fun launchApp(appName: String): Boolean {
        return try {
            Log.d(TAG, "📱 启动应用：$appName")
            val packageName = AppRegistry.getPackageName(appName)
            if (packageName.isNullOrEmpty()) {
                Log.e(TAG, "找不到应用：$appName")
                return false
            }
            val pm = packageManager
            val intent = pm.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                true
            } else {
                Log.e(TAG, "无法启动应用：$appName (包名：$packageName)")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "启动应用失败：${e.message}", e)
            false
        }
    }
    
    /**
     * 通过无障碍节点执行点击
     */
    fun performClick(node: AccessibilityNodeInfo): Boolean {
        return try {
            if (node.isClickable) {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } else {
                // 如果节点不可点击，尝试执行点击手势
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val x = rect.centerX().toFloat()
                val y = rect.centerY().toFloat()
                tap(x, y)
            }
        } catch (e: Exception) {
            Log.e(TAG, "执行点击操作失败：${e.message}", e)
            false
        }
    }
    
    /**
     * 通过无障碍节点执行文本输入
     */
    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val arguments = Bundle()
                arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            } else {
                // 旧版本 Android，使用剪贴板 + 粘贴
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("AutoGLM", text))
                node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
        } catch (e: Exception) {
            Log.e(TAG, "执行文本输入操作失败：${e.message}", e)
            false
        }
    }
    
    override fun onDestroy() {
        super.onDestroy()
        instance = null
        mainHandler.removeCallbacksAndMessages(null)
        audioPlayer.release()
        doubaoClient.disconnect() // 释放SDK资源
        AudioRecorder.stopRecording()
    }
}