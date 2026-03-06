package com.example.open_autoglm_android.util

import com.google.gson.Gson

object CommandTranslator {
    private val gson = Gson()
    private const val TAG = "CommandTranslator"

    // 核心：把自然语言转成AutoGLM的标准化指令JSON
    fun translateToCommand(text: String): String {
        // 简单示例：支持常见操作，你可以扩展更多
        val command = when {
            text.contains("打开", ignoreCase = true) -> {
                // 提取应用名称：比如“打开微信”→“微信”
                val appName = text.replace("打开", "").trim()
                createCommand("LAUNCH_APP", mapOf("appName" to appName))
            }
            text.contains("点击", ignoreCase = true) -> {
                // 提取点击目标：比如“点击张三”→“张三”
                val target = text.replace("点击", "").trim()
                createCommand("CLICK", mapOf("target" to target))
            }
            text.contains("输入", ignoreCase = true) -> {
                // 提取输入内容：比如“输入今晚聚餐”→“今晚聚餐”
                val content = text.replace("输入", "").trim()
                createCommand("INPUT_TEXT", mapOf("content" to content))
            }
            text.contains("返回", ignoreCase = true) -> {
                createCommand("BACK", emptyMap())
            }
            text.contains("回家", ignoreCase = true) || text.contains("主页", ignoreCase = true) -> {
                createCommand("HOME", emptyMap())
            }
            else -> {
                // 无法识别的指令
                createCommand("UNKNOWN", mapOf("text" to text))
            }
        }
        return gson.toJson(command)
    }

    // 构建标准化指令对象
    private fun createCommand(opType: String, params: Map<String, String>): Command {
        return Command(
            deviceId = android.os.Build.SERIAL,
            taskId = "task_${System.currentTimeMillis()}",
            operations = listOf(
                Command.Operation(
                    type = opType,
                    params = Command.OperationParams().apply {
                        // 动态赋值参数
                        params.forEach { (key, value) ->
                            when (key) {
                                "appName" -> appName = value
                                "target" -> target = value
                                "content" -> content = value
                            }
                        }
                    }
                )
            )
        )
    }

    // 数据模型（和CommandParser里的一致）
    data class Command(
        val deviceId: String,
        val taskId: String,
        val operations: List<Operation>
    ) {
        data class Operation(
            val type: String,
            val params: OperationParams
        )

        data class OperationParams(
            var appName: String? = null,
            var target: String? = null,
            var content: String? = null,
            var x: Int? = null,
            var y: Int? = null
        )
    }
}