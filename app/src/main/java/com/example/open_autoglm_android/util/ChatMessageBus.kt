package com.example.open_autoglm_android.util

import com.example.open_autoglm_android.ui.viewmodel.ChatMessage
import com.example.open_autoglm_android.ui.viewmodel.MessageRole
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 消息总线：用于无障碍服务向 ChatViewModel 发送消息
 * 支持显示：
 * 1. 用户语音输入（ASR 识别结果）
 * 2. 豆包 AI 的回复（TTS/文本）
 * 3. AutoGLM 的执行命令和结果
 */
object ChatMessageBus {
    
    /**
     * 消息事件类型
     */
    enum class MessageEventType {
        USER_VOICE_INPUT,      // 用户语音输入（ASR 识别结果）
        VOICE_COMMAND,         // 语音指令（需要执行操作）
        DOUBAO_REPLY,          // 豆包 AI 回复
        AUTOGLM_ACTION,        // AutoGLM 执行的操作
        AUTOGLM_RESULT,        // AutoGLM 执行结果
        SYSTEM_INFO            // 系统信息（如"正在分析屏幕并执行..."）
    }
    
    data class ChatMessageEvent(
        val type: MessageEventType,
        val content: String,
        val role: MessageRole = MessageRole.USER,  // 默认为用户消息
        val thinking: String? = null,              // 思考过程（用于 AutoGLM）
        val action: String? = null                 // 操作指令（用于 AutoGLM）
    )
    
    private val _messageEvents = MutableSharedFlow<ChatMessageEvent>(replay = 0, extraBufferCapacity = 64)
    val messageEvents: SharedFlow<ChatMessageEvent> = _messageEvents.asSharedFlow()
    
    /**
     * 发送消息事件
     */
    fun emit(event: ChatMessageEvent) {
        _messageEvents.tryEmit(event)
    }
    
    /**
     * 发送用户语音输入（ASR 识别结果）
     */
    fun emitUserVoiceInput(text: String) {
        emit(ChatMessageEvent(
            type = MessageEventType.USER_VOICE_INPUT,
            content = text,
            role = MessageRole.USER
        ))
    }
    
    /**
     * 发送语音指令（需要执行操作）
     */
    fun emitVoiceCommand(text: String) {
        emit(ChatMessageEvent(
            type = MessageEventType.VOICE_COMMAND,
            content = text,
            role = MessageRole.USER
        ))
    }
    
    /**
     * 发送豆包 AI 回复
     */
    fun emitDoubaoReply(content: String) {
        emit(ChatMessageEvent(
            type = MessageEventType.DOUBAO_REPLY,
            content = content,
            role = MessageRole.ASSISTANT
        ))
    }
    
    /**
     * 发送 AutoGLM 操作指令
     */
    fun emitAutoGLMAction(action: String, thinking: String? = null) {
        emit(ChatMessageEvent(
            type = MessageEventType.AUTOGLM_ACTION,
            content = action,
            role = MessageRole.ASSISTANT,
            thinking = thinking,
            action = action
        ))
    }
    
    /**
     * 发送 AutoGLM 执行结果
     */
    fun emitAutoGLMResult(success: Boolean, message: String) {
        val content = if (success) {
            "✅ $message"
        } else {
            "❌ $message"
        }
        emit(ChatMessageEvent(
            type = MessageEventType.AUTOGLM_RESULT,
            content = content,
            role = MessageRole.ASSISTANT
        ))
    }
    
    /**
     * 发送系统信息
     */
    fun emitSystemInfo(content: String) {
        emit(ChatMessageEvent(
            type = MessageEventType.SYSTEM_INFO,
            content = content,
            role = MessageRole.ASSISTANT
        ))
    }
}