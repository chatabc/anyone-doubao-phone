package com.example.open_autoglm_android.util

import android.util.Log
import com.google.gson.Gson
import com.example.open_autoglm_android.service.AutoGLMAccessibilityService

object CommandParser {
    private const val TAG = "CommandParser"
    private val gson = Gson() // JSON解析工具（固定）
    private var accessibilityService: AutoGLMAccessibilityService? = null // 绑定原有自动化功能

    // 初始化：把“翻译官”和原有自动化功能绑定
    fun init(service: AutoGLMAccessibilityService) {
        accessibilityService = service
    }

    // 核心功能：把豆包的指令翻译成机器能懂的操作，执行后返回结果
    fun parseAndExecute(commandJson: String): String {
        return try {
            val command = gson.fromJson(commandJson, Command::class.java)
            if (accessibilityService == null) {
                return "请先开启无障碍服务！"
            }

            command.operations.forEach { op ->
                when (op.type) {
                    // 适配项目新增的 launchApp 方法（启动应用）
                    "LAUNCH_APP" -> {
                        val appName = op.params.appName ?: return "缺少应用名称"
                        accessibilityService?.launchApp(appName)
                    }
                    // 适配项目的 tap 方法（点击，参数是Float）
                    "CLICK" -> {
                        val target = op.params.target
                        val x = op.params.x ?: -1
                        val y = op.params.y ?: -1
                        if (x != -1 && y != -1) {
                            accessibilityService?.tap(x.toFloat(), y.toFloat()) // 转Float类型
                        } else if (!target.isNullOrBlank()) {
                            val node = accessibilityService?.findNodeByText(target) // 按文本找节点
                            node?.let { accessibilityService?.performClick(it) } // 点击节点
                        } else {
                            return "点击操作缺少参数（坐标或目标文本）"
                        }
                    }
                    // 适配项目的 setText 方法（输入文本）
                    "INPUT_TEXT" -> {
                        val content = op.params.content ?: return "缺少输入文本"
                        val target = op.params.target ?: "输入框" // 默认找输入框（可自定义）
                        val node = accessibilityService?.findNodeByText(target)
                        if (node != null) {
                            accessibilityService?.setText(node, content)
                        } else {
                            return "未找到输入框节点"
                        }
                    }
                    // 适配项目的 swipe 方法（滑动，参数是Float）
                    "SWIPE" -> {
                        val startX = op.params.startX ?: 0
                        val startY = op.params.startY ?: 0
                        val endX = op.params.endX ?: 0
                        val endY = op.params.endY ?: 0
                        accessibilityService?.swipe(startX.toFloat(), startY.toFloat(), endX.toFloat(), endY.toFloat())
                    }
                    // 适配项目的 performBack 方法（返回）
                    "BACK" -> accessibilityService?.performBack()
                    // 适配项目的 performHome 方法（Home）
                    "HOME" -> accessibilityService?.performHome()
                    // 适配项目的 longPress 方法（长按）
                    "LONG_PRESS" -> {
                        val x = op.params.x ?: -1
                        val y = op.params.y ?: -1
                        if (x != -1 && y != -1) {
                            accessibilityService?.longPress(x.toFloat(), y.toFloat())
                        } else {
                            return "长按操作缺少坐标参数"
                        }
                    }
                    else -> return "不支持的操作类型：${op.type}"
                }
            }
            "任务执行成功（任务ID：${command.taskId}）"
        } catch (e: Exception) {
            Log.e(TAG, "指令解析失败：${e.message}", e)
            "执行失败：${e.message}"
        }
    }

    // 数据模型：和豆包指令的格式对应（固定，不用改）
    data class Command(
        val deviceId: String,
        val taskId: String,
        val operations: List<Operation>
    )

    data class Operation(
        val type: String,
        val params: OperationParams
    )

    data class OperationParams(
        val appName: String? = null,
        val target: String? = null,
        val x: Int? = null,
        val y: Int? = null,
        val content: String? = null,
        val startX: Int? = null,
        val startY: Int? = null,
        val endX: Int? = null,
        val endY: Int? = null,
        val duration: Int? = null
    )
}