package com.example.open_autoglm_android.ui.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.open_autoglm_android.data.ConversationRepository
import com.example.open_autoglm_android.data.PreferencesRepository
import com.example.open_autoglm_android.data.database.AppDatabase
import com.example.open_autoglm_android.data.database.Conversation
import com.example.open_autoglm_android.data.database.ModelConfigRepository
import com.example.open_autoglm_android.data.database.SavedChatMessage
import com.example.open_autoglm_android.domain.ActionExecutor
import com.example.open_autoglm_android.domain.AppRegistry
import com.example.open_autoglm_android.domain.ExecuteResult
import com.example.open_autoglm_android.network.ModelClient
import com.example.open_autoglm_android.network.dto.ChatMessage as NetworkChatMessage
import com.example.open_autoglm_android.service.AutoGLMAccessibilityService
import com.example.open_autoglm_android.service.FloatingWindowService
import com.example.open_autoglm_android.util.BitmapUtils
import com.example.open_autoglm_android.util.DeviceUtils
import com.example.open_autoglm_android.util.ChatMessageBus
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.yield

data class ChatMessage(
    val id: String,
    val role: MessageRole,
    val content: String,
    val thinking: String? = null,
    val action: String? = null,
    val imagePath: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

enum class MessageRole {
    USER, ASSISTANT
}

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val isLoading: Boolean = false,
    val isPaused: Boolean = false,
    val error: String? = null,
    val currentApp: String? = null,
    val taskCompletedMessage: String? = null,
    val conversations: List<Conversation> = emptyList(),
    val currentConversationId: String? = null,
    val currentConversationTitle: String? = null,
    val isDrawerOpen: Boolean = false,
    val voiceModeEnabled: Boolean = false
)

data class StepTiming(
    val step: Int,
    val screenshotMs: Long = 0,
    val networkMs: Long = 0,
    val executionMs: Long = 0,
    val totalMs: Long = 0
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {
    
    private val preferencesRepository = PreferencesRepository(application)
    private val conversationRepository = ConversationRepository(application)
    private val modelConfigRepository = ModelConfigRepository(AppDatabase.getDatabase(application).modelConfigDao())
    
    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()
    
    private var modelClient: ModelClient? = null
    private var actionExecutor: ActionExecutor? = null
    private var currentTaskJob: Job? = null
    
    // 维护对话上下文（消息历史，仅在运行时有效，包含图片等大数据）
    private val messageContext = mutableListOf<NetworkChatMessage>()
    // 维护每一步的耗时信息
    private val stepTimings = mutableListOf<StepTiming>()
    
    init {
        setupFloatingWindowListeners()
        viewModelScope.launch {
            // 初始化 ModelClient
            val selectedModel = modelConfigRepository.getSelectedModelConfigSync()
            val baseUrl = selectedModel?.baseUrl ?: "https://open.bigmodel.cn/api/paas/v4"
            val apiKey = selectedModel?.apiKey ?: "EMPTY"
            modelClient = ModelClient(getApplication(), baseUrl, apiKey)
            
            // 初始化 ActionExecutor
            AutoGLMAccessibilityService.getInstance()?.let { service ->
                actionExecutor = ActionExecutor(service)
            }
            
            // 监听对话列表变化
            launch {
                conversationRepository.conversations.collect { conversations ->
                    _uiState.value = _uiState.value.copy(conversations = conversations)
                }
            }
            
            // 监听当前对话变化
            launch {
                conversationRepository.currentConversationId.collect { conversationId ->
                    _uiState.value = _uiState.value.copy(currentConversationId = conversationId)
                    // 加载对话历史
                    loadConversationMessages(conversationId)
                }
            }
            
            // 监听选中模型变化
            launch {
                modelConfigRepository.selectedModelConfig.collect { selectedModel ->
                    if (selectedModel != null) {
                        // 更新ModelClient
                        modelClient = ModelClient(getApplication(), selectedModel.baseUrl, selectedModel.apiKey)
                    }
                }
            }

            launch {
                conversationRepository.currentConversationTitle.collect { conversationTitle ->
                    _uiState.value = _uiState.value.copy(currentConversationTitle = conversationTitle)
                }
            }
            
            // 监听当前应用变化 (UI 实时展示)
            launch {
                AutoGLMAccessibilityService.getInstance()?.currentApp?.collect { app ->
                    _uiState.value = _uiState.value.copy(currentApp = app)
                }
            }
            
            // 监听消息总线（用于显示语音模式的消息）
            launch {
                ChatMessageBus.messageEvents.collect { event ->
                    handleMessageBusEvent(event)
                }
            }
            
            // 加载初始语音模式状态
            launch {
                val voiceModeEnabled = preferencesRepository.getVoiceModeEnabledSync()
                _uiState.value = _uiState.value.copy(voiceModeEnabled = voiceModeEnabled)
            }
            
            // 监听语音模式状态变化
            launch {
                preferencesRepository.voiceModeEnabled.collect { enabled ->
                    _uiState.value = _uiState.value.copy(voiceModeEnabled = enabled)
                }
            }
            
            // 如果没有对话，创建一个默认对话
            val initialConversations = conversationRepository.conversations.first()
            if (initialConversations.isEmpty()) {
                conversationRepository.createConversation()
            }
        }
    }
    
    /**
     * 处理来自消息总线的事件（语音模式的消息）
     */
    private suspend fun handleMessageBusEvent(event: ChatMessageBus.ChatMessageEvent) {
        Log.d("ChatViewModel", "📨 收到消息总线事件：type=${event.type}, content=${event.content.take(50)}...")
        
        // 处理语音指令事件
        if (event.type == ChatMessageBus.MessageEventType.VOICE_COMMAND) {
            // 语音指令，需要执行操作，复用现有的发送消息逻辑
            Log.d("ChatViewModel", "🔍 收到语音指令，调用 sendMessage 处理：${event.content}")
            sendMessage(event.content)
            return
        }
        
        val chatMessage = ChatMessage(
            id = "${System.currentTimeMillis()}_${event.type.name}_${(Math.random() * 1000).toInt()}",
            role = event.role,
            content = when (event.type) {
                ChatMessageBus.MessageEventType.USER_VOICE_INPUT -> {
                    // 用户语音输入，显示为 USER 角色
                    // 直接显示内容，ChatScreen 会根据 role 自动区分用户和助手消息
                    event.content
                }
                ChatMessageBus.MessageEventType.VOICE_COMMAND -> {
                    // 语音指令，显示为 USER 角色
                    event.content
                }
                ChatMessageBus.MessageEventType.DOUBAO_REPLY -> {
                    // 豆包回复，显示为 ASSISTANT 角色
                    // 直接显示内容，ChatScreen 会根据 role 自动区分用户和助手消息
                    event.content
                }
                ChatMessageBus.MessageEventType.AUTOGLM_ACTION -> {
                    // AutoGLM 操作指令，显示操作摘要
                    // thinking 和 action 会在消息中展开显示
                    val actionSummary = try {
                        val json = org.json.JSONObject(event.action ?: event.content)
                        val action = json.optString("action", "")
                        val app = json.optString("app", "")
                        when {
                            action == "Launch" && app.isNotEmpty() -> "启动应用：$app"
                            action == "Tap" -> {
                                val element = json.optJSONArray("element")
                                if (element != null && element.length() >= 2) {
                                    "点击：(${element.getInt(0)}, ${element.getInt(1)})"
                                } else {
                                    "点击操作"
                                }
                            }
                            action == "Type" -> {
                                val text = json.optString("text", "")
                                if (text.isNotEmpty()) {
                                    "输入文本：${text.take(20)}${if (text.length > 20) "..." else ""}"
                                } else {
                                    "输入文本"
                                }
                            }
                            action == "Swipe" -> "滑动操作"
                            action == "Back" -> "返回"
                            action == "Home" -> "回到主页"
                            action == "Wait" -> "等待"
                            action.isNotEmpty() -> "执行：$action"
                            else -> "执行操作"
                        }
                    } catch (e: Exception) {
                        "执行操作"
                    }
                    "🤖 $actionSummary"
                }
                ChatMessageBus.MessageEventType.AUTOGLM_RESULT -> {
                    // AutoGLM 执行结果，显示为 ASSISTANT 角色
                    event.content
                }
                ChatMessageBus.MessageEventType.SYSTEM_INFO -> {
                    // 系统信息，显示为 ASSISTANT 角色
                    event.content
                }
            },
            thinking = event.thinking,
            action = if (event.type == ChatMessageBus.MessageEventType.AUTOGLM_ACTION) {
                // 对于 AutoGLM 操作，action 字段应该包含完整的 JSON
                event.action ?: event.content
            } else null,
            timestamp = System.currentTimeMillis()
        )
        
        // 添加到消息列表
        val currentMessages = _uiState.value.messages
        _uiState.value = _uiState.value.copy(
            messages = currentMessages + chatMessage
        )
        
        Log.d("ChatViewModel", "✅ 消息已添加到对话记录，当前消息数：${_uiState.value.messages.size}")
        
        // 保存到数据库
        saveCurrentMessages()
    }
    
    /**
     * 从 action JSON 中提取操作摘要
     */
    private fun extractActionSummary(actionJson: String): String? {
        return try {
            // 尝试解析 JSON 并提取 action 字段
            val json = org.json.JSONObject(actionJson)
            val action = json.optString("action", "")
            if (action.isNotEmpty()) {
                "执行操作：$action"
            } else {
                null
            }
        } catch (e: Exception) {
            // 如果解析失败，返回 null
            null
        }
    }

    private fun setupFloatingWindowListeners() {
        FloatingWindowService.onStopClickListener = {
            stopTask()
        }
        FloatingWindowService.onPauseResumeClickListener = {
            togglePause()
        }
    }
    
    private fun loadConversationMessages(conversationId: String?) {
        if (conversationId == null) {
            _uiState.value = _uiState.value.copy(messages = emptyList())
            return
        }
        
        viewModelScope.launch {
            val conversationWithMessages = conversationRepository.getCurrentConversation()
            if (conversationWithMessages != null) {
                val messages = conversationWithMessages.messages.map { saved ->
                    ChatMessage(
                        id = saved.id,
                        role = if (saved.role == "USER") MessageRole.USER else MessageRole.ASSISTANT,
                        content = saved.content,
                        thinking = saved.thinking,
                        action = saved.action,
                        imagePath = saved.imagePath,
                        timestamp = saved.timestamp
                    )
                }
                _uiState.value = _uiState.value.copy(messages = messages)
            }
        }
    }
    
    private suspend fun saveCurrentMessages() {
        val conversationId = _uiState.value.currentConversationId ?: return
        val savedMessages = _uiState.value.messages.map { msg ->
            SavedChatMessage(
                id = msg.id,
                conversationId = conversationId,
                role = msg.role.name,
                content = msg.content,
                thinking = msg.thinking,
                action = msg.action,
                imagePath = msg.imagePath,
                timestamp = msg.timestamp
            )
        }
        conversationRepository.updateConversationMessages(conversationId, savedMessages)
    }
    
    /**
     * 创建新对话
     */
    fun createNewConversation() {
        viewModelScope.launch {
            conversationRepository.createConversation()
            messageContext.clear()
            stepTimings.clear()
        }
    }
    
    /**
     * 切换对话
     */
    fun switchConversation(conversationId: String,conversationTitle:String) {
        conversationRepository.switchConversation(conversationId)
        messageContext.clear()
        stepTimings.clear()
        _uiState.value = _uiState.value.copy(isDrawerOpen = false, currentConversationTitle = conversationTitle)
    }
    
    /**
     * 删除对话
     */
    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            conversationRepository.deleteConversation(conversationId)
            messageContext.clear()
            stepTimings.clear()
        }
    }
    
    /**
     * 打开/关闭侧边栏
     */
    fun toggleDrawer() {
        _uiState.value = _uiState.value.copy(isDrawerOpen = !_uiState.value.isDrawerOpen)
    }

    fun openDrawer(){
        _uiState.value =  _uiState.value.copy(isDrawerOpen = true)
    }
    
    fun closeDrawer() {
        _uiState.value = _uiState.value.copy(isDrawerOpen = false)
    }
    
    fun sendMessage(userInput: String) {
        if (userInput.isBlank() || _uiState.value.isLoading) return
        
        val accessibilityService = AutoGLMAccessibilityService.getInstance()
        if (accessibilityService == null) {
            _uiState.value = _uiState.value.copy(
                error = "无障碍服务未启用，请前往设置开启"
            )
            return
        }
        
        // 清空当前对话的消息（开始新任务）
        _uiState.value = _uiState.value.copy(
            messages = emptyList(),
            taskCompletedMessage = null,
            error = null,
            isPaused = false
        )
        FloatingWindowService.getInstance()?.updatePauseStatus(false)
        
        val userMessage = ChatMessage(
            id = System.currentTimeMillis().toString(),
            role = MessageRole.USER,
            content = userInput
        )
        
        _uiState.value = _uiState.value.copy(
            messages = _uiState.value.messages + userMessage,
            isLoading = true,
            error = null
        )
        
        currentTaskJob = viewModelScope.launch {
            try {
                // 在每次任务开始前，重新加载 AppRegistry，以确保最新的映射配置被加载
                AppRegistry.initialize(getApplication())
                
                // 重新初始化 ModelClient（以防配置变化）

                val selectedModel =   modelConfigRepository.getSelectedModelConfigSync()
                val baseUrl = selectedModel?.baseUrl ?: "https://open.bigmodel.cn/api/paas/v4"
                val apiKey = selectedModel?.apiKey ?: "EMPTY"
                val modelName = selectedModel?.modelName ?: "autoglm-phone"
                
                if (apiKey == "EMPTY" || apiKey.isEmpty()) {
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = "请先在设置页面配置 API Key"
                    )
                    return@launch
                }
                
                modelClient = ModelClient(getApplication(), baseUrl, apiKey)
                actionExecutor = ActionExecutor(accessibilityService)
                
                // 清空消息上下文，开始新的任务
                messageContext.clear()
                stepTimings.clear()
                
                // 保存用户消息
                saveCurrentMessages()
                
                // 执行任务循环
                executeTaskLoop(userInput, modelName)
                
            } catch (e: CancellationException) {
                Log.d("ChatViewModel", "任务已取消")
                FloatingWindowService.getInstance()?.updateStatus("已停止", 0, "用户手动停止")
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = "错误: ${e.message}"
                )
            } finally {
                _uiState.value = _uiState.value.copy(isLoading = false)
                currentTaskJob = null
            }
        }
    }

    /**
     * 停止当前任务
     */
    fun stopTask() {
        currentTaskJob?.cancel()
        currentTaskJob = null
        _uiState.value = _uiState.value.copy(
            isLoading = false,
            isPaused = false,
            error = "任务已手动停止"
        )
        FloatingWindowService.getInstance()?.updatePauseStatus(false)
    }

    /**
     * 暂停/继续任务
     */
    fun togglePause() {
        val newState = !_uiState.value.isPaused
        _uiState.value = _uiState.value.copy(isPaused = newState)
        FloatingWindowService.getInstance()?.updatePauseStatus(newState)
    }
    
    private suspend fun executeTaskLoop(userPrompt: String, modelName: String) {
        val accessibilityService = AutoGLMAccessibilityService.getInstance() ?: return
        val client = modelClient ?: return
        val executor = actionExecutor ?: return
        
        var stepCount = 0
        val maxSteps = 50
        
        var retryCount = 0

        // 获取图片压缩配置
        val compressionEnabled = preferencesRepository.getImageCompressionEnabledSync()
        val compressionLevel = if (compressionEnabled) preferencesRepository.getImageCompressionLevelSync() else 80
        
        while (stepCount < maxSteps) {
            val stepStartTime = System.currentTimeMillis()
            
            // 检查暂停状态
            while (_uiState.value.isPaused) {
                delay(500)
                yield() // 检查协程是否已被取消，比直接访问 coroutineContext 更安全
            }

            Log.d("ChatViewModel", "执行步骤 $stepCount")
            
            // 更新悬浮窗状态
            FloatingWindowService.getInstance()?.updateStatus("执行中", stepCount, "正在检测当前状态...")

            // 使用 safeCurrentApp 获取当前应用 (包含 rootInActiveWindow 兜底)
            val currentApp = accessibilityService.safeCurrentApp
            Log.d("ChatViewModel", "当前应用: $currentApp")

            val myPackageName = getApplication<Application>().packageName
            val isAutoGLMForeground = currentApp == myPackageName

            // 如果已经在任务中（非第一步）且回到了主应用前台，通常建议等待用户切换回目标应用，避免模型在主应用内乱操作
            if (isAutoGLMForeground && stepCount > 0) {
                Log.d("ChatViewModel", "任务执行中检测到回到本应用，等待用户切换...")
                FloatingWindowService.getInstance()?.updateStatus("执行中", stepCount, "等待切回目标应用...")
                delay(2000)
                continue
            }
            
            // 截图：如果当前在本应用前台，跳过截图发送以保护隐私
            val screenshotStartTime = System.currentTimeMillis()
            val screenshot = if (isAutoGLMForeground) {
                Log.d("ChatViewModel", "当前在本应用前台，跳过截图以保护隐私")
                null
            } else {
                accessibilityService.takeScreenshotSuspend()
            }
            val screenshotDuration = System.currentTimeMillis() - screenshotStartTime
            
            if (screenshot == null && !isAutoGLMForeground) {
                val androidVersion = android.os.Build.VERSION.SDK_INT
                val errorMessage = if (androidVersion < android.os.Build.VERSION_CODES.R) {
                    "无法获取屏幕截图：需要 Android 11 (API 30) 及以上版本，当前版本: Android ${android.os.Build.VERSION.RELEASE} (API $androidVersion)"
                } else {
                    "无法获取屏幕截图，请确保无障碍服务已启用并授予截图权限。如果已启用，请尝试重启应用。"
                }
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = errorMessage
                )
                return
            }
            
            // 检查截图是否全黑（在模拟器上可能无法正常截图，所以跳过检测）
            if (screenshot != null) {
                val isEmulator = DeviceUtils.isEmulator()
                if (BitmapUtils.isBitmapBlack(screenshot)) {
                    if (isEmulator) {
                        // 在模拟器上，截图可能无法正常工作，但仍然尝试继续
                        Log.w("ChatViewModel", "检测到模拟器环境，截图是全黑的，但继续执行（模拟器限制）")
                        // 不返回，继续执行
                    } else {
                        // 在真机上，如果截图是全黑的，给出错误提示
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            error = "截图是全黑的，可能是应用设置了 FLAG_SECURE 防止截图，或者是应用正在启动中。请稍后再试。\n\n提示：如果在模拟器上运行，截图功能可能无法正常工作，建议在真机上测试。"
                        )
                        return
                    }
                }
            }
            
            // 构建消息上下文
            if (stepCount == 0) {
                // 第一次调用：添加系统消息和用户消息（包含原始任务）
                if (messageContext.isEmpty()) {
                    messageContext.add(client.createSystemMessage())
                }
                messageContext.add(client.createUserMessage(userPrompt, screenshot, currentApp, compressionLevel))
            } else {
                // 后续调用：只添加屏幕信息
                messageContext.add(client.createScreenInfoMessage(screenshot, currentApp, compressionLevel))
            }
            
            // 更新悬浮窗状态
            FloatingWindowService.getInstance()?.updateStatus("执行中", stepCount, "调用模型...")
            
            // 调用模型（使用消息上下文）
            val networkStartTime = System.currentTimeMillis()
            val messagesList: List<NetworkChatMessage> = messageContext.toList()
            val response = client.request(
                messages = messagesList,
                modelName = modelName
            )
            val networkDuration = System.currentTimeMillis() - networkStartTime
            Log.d("ChatViewModel", "模型响应: thinking=${response.thinking.take(100)}, action=${response.action.take(100)}")
            
            // 添加助手消息到上下文
            messageContext.add(client.createAssistantMessage(response.thinking, response.action))
            
            // 从上下文中移除最后一条用户消息的图片（节省 token，参考原项目）
            // 在执行动作后，移除图片只保留文本，这样可以节省大量 token
            if (messageContext.size >= 2) {
                val lastUserMessageIndex = messageContext.size - 2
                val lastUserMessage = messageContext[lastUserMessageIndex]
                if (lastUserMessage.role == "user") {
                    // 移除图片，只保留文本
                    messageContext[lastUserMessageIndex] = client.removeImagesFromMessage(lastUserMessage)
                    Log.d("ChatViewModel", "已移除最后一条用户消息中的图片，节省 token")
                }
            }
            
            // 如果模型返回的是 finish，则直接结束，不再执行动作
            val isFinishAction = response.action.contains("\"_metadata\":\"finish\"") ||
                response.action.contains("\"_metadata\": \"finish\"") ||
                response.action.lowercase().contains("finish(")
            
            // 更新悬浮窗状态
            FloatingWindowService.getInstance()?.updateStatus("执行中", stepCount, "执行动作...")
            
            // 解析并执行动作
            val executionStartTime = System.currentTimeMillis()
            val displayMetrics = getApplication<Application>().resources.displayMetrics
            val result = actionExecutor?.execute(
                response.action,
                screenshot?.width ?: displayMetrics.widthPixels,
                screenshot?.height ?: displayMetrics.heightPixels
            ) ?: ExecuteResult(false, "ActionExecutor is null")
            val executionDuration = System.currentTimeMillis() - executionStartTime
            Log.d("ChatViewModel", "动作执行结果: success=${result.success}, message=${result.message}")
            
            // 记录耗时
            val stepTotalDuration = System.currentTimeMillis() - stepStartTime
            stepTimings.add(
                StepTiming(
                    step = stepCount,
                    screenshotMs = screenshotDuration,
                    networkMs = networkDuration,
                    executionMs = executionDuration,
                    totalMs = stepTotalDuration
                )
            )
            
            // 如果执行成功且有截图，生成标记过的截图
            var savedImagePath: String? = null
            if (result.success && screenshot != null && result.actionDetail != null) {
                val detail = result.actionDetail
                var markedBitmap: Bitmap? = null
                
                when (detail.type) {
                    "tap", "longpress", "doubletap", "type" -> {
                        if (detail.x1 != null && detail.y1 != null) {
                            markedBitmap = BitmapUtils.drawTapMarker(screenshot, detail.x1, detail.y1)
                        }
                    }
                    "swipe" -> {
                        if (detail.x1 != null && detail.y1 != null && detail.x2 != null && detail.y2 != null) {
                            markedBitmap = BitmapUtils.drawSwipeMarker(screenshot, detail.x1, detail.y1, detail.x2, detail.y2)
                        }
                    }
                }
                
                if (markedBitmap != null) {
                    savedImagePath = BitmapUtils.saveBitmap(getApplication(), markedBitmap)
                    markedBitmap.recycle()
                } else {
                    // 如果没有特定标记，也保存原始截图以便回看
                    savedImagePath = BitmapUtils.saveBitmap(getApplication(), screenshot)
                }
            }

            // 添加助手消息到UI
            val assistantMessage = ChatMessage(
                id = "${System.currentTimeMillis()}_$stepCount",
                role = MessageRole.ASSISTANT,
                content = response.action,
                thinking = response.thinking,
                action = response.action,
                imagePath = savedImagePath
            )
            
            _uiState.value = _uiState.value.copy(
                messages = _uiState.value.messages + assistantMessage
            )
            
            // 保存消息
            saveCurrentMessages()

            if (isFinishAction) {
                val completionMessage = extractFinishMessage(response.action) ?: result.message ?: resultMessageFallback(response.action)
                FloatingWindowService.getInstance()?.updateStatus("已完成", stepCount, completionMessage)
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    taskCompletedMessage = completionMessage
                )
                // 确保返回应用
                executor.bringAppToForeground()
                Log.d("ChatViewModel", "任务完成(finish动作): $completionMessage")
                return
            }
            
            val isFinished = result.message != null && (result.message!!.contains("完成") || 
                result.message!!.contains("finish"))
            
            if (isFinished) {
                // 任务完成
                val completionMessage = result.message ?: "任务已完成"
                FloatingWindowService.getInstance()?.updateStatus("已完成", stepCount, completionMessage)
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    taskCompletedMessage = completionMessage
                )
                // 确保返回应用
                executor.bringAppToForeground()
                Log.d("ChatViewModel", "任务完成: $completionMessage")
                return
            }
            
            if (!result.success) {
                val isNonRetryableError = result.message?.contains("未启用") == true ||
                                         result.message?.contains("不在白名单") == true ||
                                         result.message?.contains("应用管理页面") == true
                
                if (isNonRetryableError) {
                    val errorMessage = result.message ?: "操作被阻止"
                    Log.e("ChatViewModel", "遇到不可重试的错误，终止任务: $errorMessage")
                    FloatingWindowService.getInstance()?.updateStatus("已停止", stepCount, errorMessage)
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = errorMessage
                    )
                    
                    val errorTimestamp = System.currentTimeMillis()
                    val errorMsg = ChatMessage(
                        id = "error_${errorTimestamp}",
                        role = MessageRole.ASSISTANT,
                        content = errorMessage,
                        timestamp = errorTimestamp
                    )
                    _uiState.value = _uiState.value.copy(
                        messages = _uiState.value.messages + errorMsg
                    )
                    
                    executor.bringAppToForeground()
                    return
                }
                
                retryCount++
                Log.w("ChatViewModel", "动作执行失败，准备重试 ($retryCount/3): ${result.message}")

                // 如果是 JSON 解析/格式错误，给模型一条明确的反馈消息
                val parseError = result.message?.contains("无法从响应中提取有效的 JSON 动作") == true
                if (parseError) {
                    val feedbackText = buildString {
                        appendLine("上一步你的输出格式错误，无法解析为合法的动作指令。")
                        appendLine("请严格按照系统提示中的格式，仅输出以下两种之一：")
                        appendLine("1) do(action=\"...\", ...)")
                        appendLine("2) finish(message=\"...\")")
                        appendLine("不要输出列表、自然语言说明或其他非规范格式。")
                        appendLine()
                        append("你上一次的输出是：")
                        append(response.action.take(200))
                    }
                    messageContext.add(
                        NetworkChatMessage(
                            role = "user",
                            content = listOf(
                                com.example.open_autoglm_android.network.dto.ContentItem(
                                    type = "text",
                                    text = feedbackText
                                )
                            )
                        )
                    )
                    Log.d("ChatViewModel", "已向模型反馈格式错误，要求按规范重新输出动作")
                }

                if (retryCount >= 10) {
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = result.message ?: "执行动作失败"
                    )
                    // 失败也尝试返回应用
                    executor.bringAppToForeground()
                    Log.e("ChatViewModel", "重试超过上限，结束流程: ${result.message}")
                    return
                }

                // 重试：继续下一轮循环，重新截屏并请求模型
                delay(800)
                continue
            } else {
                // 成功则重置重试计数
                retryCount = 0
            }
            
            // 等待界面稳定
            delay(1000)
            stepCount++
        }
        
        FloatingWindowService.getInstance()?.updateStatus("已停止", stepCount, "达到最大步数限制")
        _uiState.value = _uiState.value.copy(
            isLoading = false,
            error = "达到最大步数限制"
        )
        executor.bringAppToForeground()
        Log.w("ChatViewModel", "达到最大步数限制")
    }
    
    /**
     * 获取当前发送给模型的完整提示词日志
     */
    fun getFullPromptLog(): String {
        // 如果内存中有完整的上下文（带截图信息的），优先展示
        if (messageContext.isNotEmpty()) {
            return formatMessageContext(messageContext)
        }
        
        // 如果内存上下文为空，尝试从 UI 消息历史（持久化的）中恢复简版日志
        val messages = _uiState.value.messages
        if (messages.isNotEmpty()) {
            return buildString {
                append("--- 从历史消息恢复的日志 (不含图片详情) ---\n\n")
                messages.forEach { msg ->
                    append("[${msg.role}]:\n")
                    if (!msg.thinking.isNullOrBlank()) {
                        append("<thinking>\n${msg.thinking}\n</thinking>\n")
                    }
                    if (!msg.action.isNullOrBlank()) {
                        append("<action>\n${msg.action}\n</action>\n")
                    }
                    append(msg.content)
                    append("\n\n" + "-".repeat(20) + "\n\n")
                }
            }
        }
        
        return ""
    }

    private fun formatMessageContext(context: List<NetworkChatMessage>): String {
        val result = StringBuilder()
        var assistantCount = 0
        
        context.forEachIndexed { index, msg ->
            val role = msg.role.uppercase()
            val content = msg.content.joinToString("\n") { item ->
                if (item.type == "text") item.text ?: ""
                else "[IMAGE CONTENT]"
            }
            
            result.append("[$role]:\n$content")
            
            // 如果是助手消息，尝试关联耗时信息
            if (role == "ASSISTANT") {
                if (assistantCount < stepTimings.size) {
                    val timing = stepTimings[assistantCount]
                    result.append("\n\n[TIMING INFO - Step ${timing.step}]:")
                    result.append("\n- Screenshot: ${timing.screenshotMs}ms")
                    result.append("\n- Network (LLM): ${timing.networkMs}ms")
                    result.append("\n- Action Execution: ${timing.executionMs}ms")
                    result.append("\n- Step Total: ${timing.totalMs}ms")
                }
                assistantCount++
            }
            
            if (index < context.size - 1) {
                result.append("\n\n" + "-".repeat(20) + "\n\n")
            }
        }
        
        return result.toString()
    }
    
    /**
     * 从模型返回的 finish 动作中提取 message
     */
    private fun extractFinishMessage(action: String): String? {
        // JSON 形式: {"_metadata":"finish","message":"xxx"}
        val jsonPattern = Regex("\"message\"\\s*:\\s*\"([^\"]+)\"")
        val jsonMatch = jsonPattern.find(action)
        if (jsonMatch != null) return jsonMatch.groupValues[1]
        
        // 函数形式: finish(message="xxx") 或 finish(message='xxx')
        val funcPattern = Regex("finish\\s*\\(\\s*message\\s*=\\s*['\"]([^'\"]+)['\"]\\s*\\)", RegexOption.IGNORE_CASE)
        val funcMatch = funcPattern.find(action)
        if (funcMatch != null) return funcMatch.groupValues[1]
        
        return null
    }
    
    private fun resultMessageFallback(action: String): String {
        // 默认兜底，保留部分动作文本
        return if (action.length > 80) action.take(80) + "..." else action.ifBlank { "任务已完成" }
    }
    
    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }
    
    fun clearTaskCompletedMessage() {
        _uiState.value = _uiState.value.copy(taskCompletedMessage = null)
    }
    
    /**
     * 切换语音模式
     */
    fun toggleVoiceMode(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.saveVoiceModeEnabled(enabled)
            // UI 状态会通过 Flow 自动更新
            
            // 立即同步豆包连接状态（不等待 Flow 更新）
            val accessibilityService = AutoGLMAccessibilityService.getInstance()
            if (accessibilityService != null) {
                Log.d("ChatViewModel", "🔄 立即同步豆包连接状态：enabled=$enabled")
                accessibilityService.syncDoubaoConnection()
            } else {
                Log.w("ChatViewModel", "⚠️ 无障碍服务未运行，无法立即同步豆包连接")
            }
        }
    }
    
    /**
     * 清理对话历史，开始新的会话
     */
    fun clearMessages() {
        viewModelScope.launch {
            // 清空消息列表
            _uiState.value = _uiState.value.copy(
                messages = emptyList(),
                error = null,
                taskCompletedMessage = null
            )
            // 清空消息上下文
            messageContext.clear()
            stepTimings.clear()
            // 保存空消息
            saveCurrentMessages()
            Log.d("ChatViewModel", "已清理对话历史，开始新会话")
        }
    }
    
    fun refreshModelClient() {
        viewModelScope.launch {
            val baseUrl = preferencesRepository.getBaseUrlSync()
            val apiKey = preferencesRepository.getApiKeySync() ?: "EMPTY"
            modelClient = ModelClient(getApplication(), baseUrl, apiKey)
        }
    }

    override fun onCleared() {
        super.onCleared()
        // 清理资源
        currentTaskJob?.cancel()
        conversationRepository.cleanup()
    }
}
