package com.example.open_autoglm_android.domain

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.example.open_autoglm_android.data.InputMode
import com.example.open_autoglm_android.service.AutoGLMAccessibilityService
import com.example.open_autoglm_android.service.FloatingWindowService
import com.example.open_autoglm_android.service.MyInputMethodService
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import kotlinx.coroutines.delay
import java.io.StringReader

data class ActionDetail(
    val type: String,
    val x1: Float? = null,
    val y1: Float? = null,
    val x2: Float? = null,
    val y2: Float? = null,
    val text: String? = null
)

data class ExecuteResult(
    val success: Boolean,
    val message: String? = null,
    val actionDetail: ActionDetail? = null
)

class ActionExecutor(private val service: AutoGLMAccessibilityService) {

    suspend fun execute(actionJson: String, screenWidth: Int, screenHeight: Int): ExecuteResult {
        return try {
            Log.d("ActionExecutor", "开始解析动作: ${actionJson.take(500)}")

            val jsonString = extractJsonFromText(actionJson)
            Log.d("ActionExecutor", "提取的 JSON: ${jsonString.take(200)}")

            if (jsonString.isEmpty() || jsonString == actionJson.trim()) {
                val fixedJson = tryFixMalformedJson(actionJson)
                if (fixedJson.isNotEmpty()) {
                    try {
                        val jsonElement = JsonParser.parseString(fixedJson)
                        if (jsonElement.isJsonObject) {
                            val actionObj = jsonElement.asJsonObject
                            Log.d("ActionExecutor", "修复后解析成功，对象: $actionObj")
                            return processActionObject(actionObj, screenWidth, screenHeight)
                        }
                    } catch (e: Exception) {
                        Log.w("ActionExecutor", "修复后的 JSON 仍然无法解析", e)
                    }
                }

                return ExecuteResult(
                    success = false,
                    message = "无法从响应中提取有效的 JSON 动作。响应内容: ${actionJson.take(200)}"
                )
            }

            val jsonElement = try {
                JsonParser.parseString(jsonString)
            } catch (e: Exception) {
                Log.w("ActionExecutor", "标准解析失败，尝试 lenient 模式", e)
                try {
                    val reader = JsonReader(StringReader(jsonString))
                    reader.isLenient = true
                    JsonParser.parseReader(reader)
                } catch (e2: Exception) {
                    Log.e("ActionExecutor", "Lenient 模式也失败", e2)
                    val fixedJson = tryFixMalformedJson(jsonString)
                    if (fixedJson.isNotEmpty()) {
                        try {
                            return processActionObject(
                                JsonParser.parseString(fixedJson).asJsonObject,
                                screenWidth,
                                screenHeight
                            )
                        } catch (e3: Exception) {
                            Log.e("ActionExecutor", "修复后仍然无法解析", e3)
                        }
                    }
                    throw e2
                }
            }

            if (!jsonElement.isJsonObject) {
                val errorMsg = if (jsonElement.isJsonPrimitive) {
                    "响应不是 JSON 对象，而是: ${jsonElement.asString.take(100)}"
                } else {
                    "响应不是 JSON 对象"
                }
                throw IllegalStateException(errorMsg)
            }

            val actionObj = jsonElement.asJsonObject
            Log.d("ActionExecutor", "解析成功，对象: $actionObj")

            processActionObject(actionObj, screenWidth, screenHeight)
        } catch (e: Exception) {
            Log.e("ActionExecutor", "解析动作失败", e)
            ExecuteResult(success = false, message = "解析动作失败: ${e.message}")
        }
    }

    private suspend fun processActionObject(
        actionObj: JsonObject,
        screenWidth: Int,
        screenHeight: Int
    ): ExecuteResult {
        val metadata = actionObj.get("_metadata")?.asString ?: ""

        return when (metadata) {
            "finish" -> {
                val message = actionObj.get("message")?.asString ?: "任务完成"
                bringAppToForeground()
                ExecuteResult(success = true, message = message)
            }

            "do" -> {
                val action = actionObj.get("action")?.asString ?: ""
                executeAction(action, actionObj, screenWidth, screenHeight)
            }

            else -> {
                ExecuteResult(success = false, message = "未知的动作类型: $metadata")
            }
        }
    }

    private fun extractJsonFromText(text: String): String {
        val trimmed = text.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                JsonParser.parseString(trimmed)
                return trimmed
            } catch (e: Exception) {
            }
        }

        val jsonCandidates = mutableListOf<String>()
        var startIndex = -1
        var braceCount = 0

        for (i in trimmed.indices) {
            when (trimmed[i]) {
                '{' -> {
                    if (startIndex == -1) startIndex = i
                    braceCount++
                }

                '}' -> {
                    braceCount--
                    if (braceCount == 0 && startIndex != -1) {
                        val candidate = trimmed.substring(startIndex, i + 1)
                        try {
                            JsonParser.parseString(candidate)
                            jsonCandidates.add(candidate)
                        } catch (e: Exception) {
                        }
                        startIndex = -1
                    }
                }
            }
        }

        if (jsonCandidates.isNotEmpty()) return jsonCandidates.first()

        val fixedJson = tryFixMalformedJson(trimmed)
        if (fixedJson.isNotEmpty()) {
            try {
                JsonParser.parseString(fixedJson)
                return fixedJson
            } catch (e: Exception) {
            }
        }

        return trimmed
    }

    private fun tryFixMalformedJson(text: String): String {
        val functionCallPattern = Regex("""(do|finish)\s*\(([^)]+)\)""", RegexOption.IGNORE_CASE)
        val functionMatch = functionCallPattern.find(text)

        if (functionMatch != null) {
            val functionName = functionMatch.groupValues[1].lowercase()
            val paramsStr = functionMatch.groupValues[2]

            if (functionName == "finish") {
                val messagePattern =
                    Regex("""message\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                val messageMatch = messagePattern.find(paramsStr)
                val message = messageMatch?.groupValues?.get(1) ?: paramsStr.trim().trim('"', '\'')
                return """{"_metadata": "finish", "message": "$message"}"""
            } else if (functionName == "do") {
                val action = mutableMapOf<String, Any>("_metadata" to "do")
                val paramPattern = Regex(
                    """(\w+)\s*=\s*("(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|\[[^\]]+\]|\d+\.?\d*|true|false)""",
                    RegexOption.IGNORE_CASE
                )
                val paramMatches = paramPattern.findAll(paramsStr)

                for (match in paramMatches) {
                    val key = match.groupValues[1]
                    val valueStr = match.groupValues[2].trim()
                    val value: Any = when {
                        valueStr.startsWith("[") -> {
                            val arrayValues = valueStr.substring(1, valueStr.length - 1).split(",")
                                .map { it.trim() }
                            "[" + arrayValues.joinToString(",") + "]"
                        }

                        valueStr.startsWith("\"") || valueStr.startsWith("'") -> {
                            valueStr.trim('"', '\'').replace("\\\"", "\"").replace("\\'", "'")
                        }

                        valueStr == "true" -> true
                        valueStr == "false" -> false
                        valueStr.contains(".") -> valueStr.toDoubleOrNull() ?: valueStr
                        else -> valueStr.toIntOrNull() ?: valueStr
                    }
                    action[key] = value
                }

                val jsonBuilder = StringBuilder("{")
                jsonBuilder.append("\"_metadata\": \"do\"")
                for ((key, value) in action) {
                    if (key == "_metadata") continue
                    jsonBuilder.append(", \"$key\": ")
                    when (value) {
                        is String -> {
                            if (value.startsWith("[")) jsonBuilder.append(value)
                            else jsonBuilder.append("\"${value.replace("\"", "\\\"")}\"")
                        }

                        is Number, is Boolean -> jsonBuilder.append(value)
                        else -> {
                            val vStr = value.toString()
                            if (vStr.startsWith("[")) jsonBuilder.append(vStr)
                            else jsonBuilder.append("\"${vStr.replace("\"", "\\\"")}\"")
                        }
                    }
                }
                jsonBuilder.append("}")
                return jsonBuilder.toString()
            }
        }

        val pattern1 = Regex(
            """do\s*\(\s*action\s*=\s*["']([^"']+)["']\s*,\s*app\s*=\s*["']([^"']+)["']\s*\)""",
            RegexOption.IGNORE_CASE
        )
        val match1 = pattern1.find(text)
        if (match1 != null) {
            return """{"_metadata": "do", "action": "${match1.groupValues[1]}", "app": "${match1.groupValues[2]}"}"""
        }

        val launchPattern =
            Regex("""(?:打开|启动|运行|launch)\s*([^\s，,。.]+)""", RegexOption.IGNORE_CASE)
        val launchMatch = launchPattern.find(text)
        if (launchMatch != null) {
            return """{"_metadata": "do", "action": "Launch", "app": "${launchMatch.groupValues[1].trim()}"}"""
        }

        // 处理格式错误的情况：如 [{'Tap", element=[879,847]) 或 ['Tap", element=[879,847])
        // 匹配模式：[{'ActionName", element=[x,y]) 或 ['ActionName", element=[x,y])
        val malformedArrayPattern = Regex(
            """\[\s*['"]\s*([^'",\]]+)\s*["']\s*,\s*element\s*=\s*\[([^\]]+)\]\s*\)?""",
            RegexOption.IGNORE_CASE
        )
        val malformedMatch = malformedArrayPattern.find(text)
        if (malformedMatch != null) {
            val actionName = malformedMatch.groupValues[1].trim()
            val elementStr = malformedMatch.groupValues[2].trim()
            Log.d("ActionExecutor", "修复格式错误：识别到动作 $actionName，元素 $elementStr")
            return """{"_metadata": "do", "action": "$actionName", "element": [$elementStr]}"""
        }

        // 处理格式错误的情况：如 [{'Type", text="ciallo") 或 ['Type", text="ciallo")
        // 匹配模式：[{'ActionName", text="value") 或 ['ActionName", text="value")
        val malformedTextPattern = Regex(
            """\[\s*['"]\s*([^'",\]]+)\s*["']\s*,\s*text\s*=\s*["']([^"']+)["']\s*\)?""",
            RegexOption.IGNORE_CASE
        )
        val malformedTextMatch = malformedTextPattern.find(text)
        if (malformedTextMatch != null) {
            val actionName = malformedTextMatch.groupValues[1].trim()
            val textValue = malformedTextMatch.groupValues[2].trim()
            Log.d("ActionExecutor", "修复格式错误（text参数）：识别到动作 $actionName，文本 $textValue")
            return """{"_metadata": "do", "action": "$actionName", "text": "$textValue"}"""
        }

        // 处理缺少 action= 的情况：如 Tap, element=[879,847] 或 Tap element=[879,847]
        val missingActionPattern = Regex(
            """(Tap|Swipe|Type|Launch|Back|Home|LongPress|DoubleTap)\s*[,，]?\s*element\s*=\s*\[([^\]]+)\]""",
            RegexOption.IGNORE_CASE
        )
        val missingActionMatch = missingActionPattern.find(text)
        if (missingActionMatch != null) {
            val actionName = missingActionMatch.groupValues[1].trim()
            val elementStr = missingActionMatch.groupValues[2].trim()
            Log.d("ActionExecutor", "修复缺少 action= 的格式：识别到动作 $actionName，元素 $elementStr")
            return """{"_metadata": "do", "action": "$actionName", "element": [$elementStr]}"""
        }

        // 处理缺少 action= 的情况：如 Type, text="ciallo" 或 Type text="ciallo"
        val missingActionTextPattern = Regex(
            """(Type|Tap|Swipe|Launch|Back|Home|LongPress|DoubleTap)\s*[,，]?\s*text\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        val missingActionTextMatch = missingActionTextPattern.find(text)
        if (missingActionTextMatch != null) {
            val actionName = missingActionTextMatch.groupValues[1].trim()
            val textValue = missingActionTextMatch.groupValues[2].trim()
            Log.d("ActionExecutor", "修复缺少 action= 的格式（text参数）：识别到动作 $actionName，文本 $textValue")
            return """{"_metadata": "do", "action": "$actionName", "text": "$textValue"}"""
        }

        // 处理更简单的格式：如 ['Tap", element=[879,847]) 或 ['Tap", element=[879,847]
        val simpleMalformedPattern = Regex(
            """\[\s*['"]\s*([^'",\]]+)\s*["']\s*,\s*element\s*=\s*\[([^\]]+)\]""",
            RegexOption.IGNORE_CASE
        )
        val simpleMatch = simpleMalformedPattern.find(text)
        if (simpleMatch != null) {
            val actionName = simpleMatch.groupValues[1].trim()
            val elementStr = simpleMatch.groupValues[2].trim()
            Log.d("ActionExecutor", "修复简单格式错误：识别到动作 $actionName，元素 $elementStr")
            return """{"_metadata": "do", "action": "$actionName", "element": [$elementStr]}"""
        }

        return ""
    }

    private fun convertRelativeToAbsolute(
        element: List<Float>,
        screenWidth: Int,
        screenHeight: Int
    ): Pair<Float, Float> {
        val x = (element[0] / 1000f) * screenWidth
        val y = (element[1] / 1000f) * screenHeight
        return Pair(x, y)
    }

    private suspend fun executeAction(
        action: String,
        actionObj: JsonObject,
        screenWidth: Int,
        screenHeight: Int
    ): ExecuteResult {
        // 隐藏悬浮窗，避免遮挡点击区域
        FloatingWindowService.getInstance()?.setVisibility(false)
        // 增加延迟，确保悬浮窗完全隐藏后再执行手势（增加到300ms以提高可靠性）
        delay(300)
        val result = try {
            when (action.lowercase()) {
                "launch" -> launchApp(actionObj)
                "tap" -> tap(actionObj, screenWidth, screenHeight)
                "type" -> type(actionObj)
                "swipe" -> swipe(actionObj, screenWidth, screenHeight)
                "back" -> back()
                "home" -> home()
                "longpress", "long press" -> longPress(actionObj, screenWidth, screenHeight)
                "doubletap", "double tap" -> doubleTap(actionObj, screenWidth, screenHeight)
                "wait" -> wait(actionObj)
                else -> ExecuteResult(success = false, message = "不支持的操作: $action")
            }
        } finally {
            // 增加延迟，确保手势执行完成后再显示悬浮窗
            delay(100)
            FloatingWindowService.getInstance()?.setVisibility(true)
        }
        return result
    }

    private suspend fun launchApp(actionObj: JsonObject): ExecuteResult {
        val appName = actionObj.get("app")?.asString ?: return ExecuteResult(
            success = false,
            message = "Launch 操作缺少 app 参数"
        )
        val packageName = getPackageName(appName)

        // 检查应用是否已启用
        if (!AppRegistry.isAppEnabled(packageName)) {
            Log.w("ActionExecutor", "尝试打开未启用的应用: $appName (包名: $packageName)")
            return ExecuteResult(
                success = false,
                message = "应用 $appName 未启用。请在应用管理页面启用该应用后再试。"
            )
        }

        return try {
            val pm = service.packageManager
            val intent = pm.getLaunchIntentForPackage(packageName)
                ?: return ExecuteResult(
                    success = false,
                    message = "找不到应用: $appName (包名: $packageName)"
                )
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            service.startActivity(intent)
            delay(2000)
            ExecuteResult(success = true, actionDetail = ActionDetail("launch", text = appName))
        } catch (e: Exception) {
            ExecuteResult(success = false, message = "启动应用失败: ${e.message}")
        }
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            service.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }

    private suspend fun tap(
        actionObj: JsonObject,
        screenWidth: Int,
        screenHeight: Int
    ): ExecuteResult {
        val element = actionObj.get("element")
        if (element?.isJsonArray == true) {
            val array = element.asJsonArray
            if (array.size() >= 2) {
                val (absoluteX, absoluteY) = convertRelativeToAbsolute(
                    listOf(
                        array[0].asFloat,
                        array[1].asFloat
                    ), screenWidth, screenHeight
                )
                Log.d("ActionExecutor", "准备执行点击：相对坐标 [${array[0].asFloat}, ${array[1].asFloat}] -> 绝对坐标 ($absoluteX, $absoluteY)")
                
                // 验证坐标是否在屏幕范围内
                if (absoluteX < 0 || absoluteX > screenWidth || absoluteY < 0 || absoluteY > screenHeight) {
                    Log.w("ActionExecutor", "⚠️ 坐标超出屏幕范围：($absoluteX, $absoluteY)，屏幕尺寸：($screenWidth, $screenHeight)")
                    return ExecuteResult(
                        success = false,
                        message = "坐标超出屏幕范围：($absoluteX, $absoluteY)",
                        actionDetail = ActionDetail("tap", x1 = absoluteX, y1 = absoluteY)
                    )
                }
                
                // 优先使用 Shizuku 执行点击（在 ColorOS 上更可靠）
                var tapSuccess = false
                
                // 方案1：优先尝试 Shizuku（ColorOS 上更稳定）
                if (com.example.open_autoglm_android.util.ShizukuInputHelper.isAvailable()) {
                    try {
                        val shizukuStatus = com.example.open_autoglm_android.util.ShizukuInputHelper.getStatusInfo()
                        Log.d("ActionExecutor", "📱 优先使用 Shizuku 执行点击：($absoluteX, $absoluteY)")
                        Log.d("ActionExecutor", "📋 Shizuku 状态：$shizukuStatus")
                        
                        tapSuccess = com.example.open_autoglm_android.util.ShizukuInputHelper.tap(absoluteX, absoluteY)
                        if (tapSuccess) {
                            Log.d("ActionExecutor", "✅ [Shizuku] 点击命令执行成功")
                        } else {
                            Log.w("ActionExecutor", "⚠️ [Shizuku] 点击失败，尝试无障碍手势备用方案...")
                        }
                    } catch (e: Exception) {
                        Log.e("ActionExecutor", "❌ [Shizuku] 执行异常：${e.message}，尝试无障碍手势备用方案...", e)
                    }
                } else {
                    Log.d("ActionExecutor", "📋 Shizuku 不可用，尝试无障碍手势备用方案...")
                }
                
                // 方案2：如果 Shizuku 失败或不可用，使用无障碍手势作为备用方案
                if (!tapSuccess) {
                    Log.d("ActionExecutor", "📱 使用无障碍手势执行点击：($absoluteX, $absoluteY)")
                    tapSuccess = service.tap(absoluteX, absoluteY)
                    
                    if (tapSuccess) {
                        Log.d("ActionExecutor", "✅ 无障碍手势已调度，等待执行完成...")
                    } else {
                        Log.w("ActionExecutor", "❌ 无障碍手势调度也失败")
                    }
                }
                
                // 增加延迟，等待手势执行完成并给UI时间响应
                // 手势执行是异步的，需要等待其完成
                delay(500)
                Log.d("ActionExecutor", "点击延迟完成，返回结果")
                return ExecuteResult(
                    success = tapSuccess,
                    message = if (tapSuccess) {
                        "已点击坐标: ($absoluteX, $absoluteY)"
                    } else {
                        "点击失败：无障碍手势和 Shizuku 备用方案均失败，请检查无障碍服务或 Shizuku 是否已启用"
                    },
                    actionDetail = ActionDetail("tap", x1 = absoluteX, y1 = absoluteY)
                )
            }
            return ExecuteResult(success = false, message = "坐标格式错误")
        } else {
            val text = actionObj.get("text")?.asString
            if (text != null) {
                val node = service.findNodeByText(text)
                if (node != null) {
                    val rect = android.graphics.Rect()
                    node.getBoundsInScreen(rect)
                    val x = rect.centerX().toFloat()
                    val y = rect.centerY().toFloat()
                    val success = service.performClick(node)
                    node.recycle()
                    delay(500)
                    return ExecuteResult(
                        success = success,
                        actionDetail = ActionDetail("tap", x1 = x, y1 = y, text = text)
                    )
                }
                return ExecuteResult(success = false, message = "找不到元素: $text")
            }
            return ExecuteResult(success = false, message = "Tap 操作缺少 element 或 text 参数")
        }
    }

    private suspend fun type(actionObj: JsonObject): ExecuteResult {
        val text = actionObj.get("text")?.asString ?: return ExecuteResult(
            success = false,
            message = "Type 操作缺少 text 参数"
        )

        var typeSuccess = false

        // 方案1：优先使用 Shizuku 输入（最可靠）
        if (com.example.open_autoglm_android.util.ShizukuInputHelper.isAvailable()) {
            try {
                val shizukuStatus = com.example.open_autoglm_android.util.ShizukuInputHelper.getStatusInfo()
                Log.d("ActionExecutor", "📱 优先使用 Shizuku 输入文本：$text")
                Log.d("ActionExecutor", "📋 Shizuku 状态：$shizukuStatus")
                
                typeSuccess = com.example.open_autoglm_android.util.ShizukuInputHelper.inputText(text)
                if (typeSuccess) {
                    delay(500)
                    Log.d("ActionExecutor", "✅ [Shizuku] 文本输入成功")
                    return ExecuteResult(
                        success = true,
                        actionDetail = ActionDetail("type", text = text)
                    )
                } else {
                    Log.w("ActionExecutor", "⚠️ [Shizuku] input text 命令失败，尝试 Shizuku 粘贴模式...")
                }
            } catch (e: Exception) {
                Log.e("ActionExecutor", "❌ [Shizuku] input text 异常：${e.message}，尝试 Shizuku 粘贴模式...", e)
            }
            
            // 方案2：如果 Shizuku input text 失败，尝试 Shizuku 粘贴模式
            if (!typeSuccess) {
                try {
                    val clipboard = service.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("auto_glm", text))
                    Log.d("ActionExecutor", "📋 已复制文本到剪贴板，尝试使用 Shizuku 模拟粘贴...")
                    delay(300)
                    
                    val pasteSuccess = com.example.open_autoglm_android.util.ShizukuInputHelper.keyEvent(279) // KEYCODE_PASTE
                    if (pasteSuccess) {
                        delay(500)
                        Log.d("ActionExecutor", "✅ [Shizuku] 使用粘贴模式输入成功")
                        return ExecuteResult(
                            success = true,
                            actionDetail = ActionDetail("type", text = text)
                        )
                    } else {
                        Log.w("ActionExecutor", "⚠️ [Shizuku] 粘贴模式也失败，尝试其他方案...")
                    }
                } catch (e: Exception) {
                    Log.e("ActionExecutor", "❌ [Shizuku] 粘贴模式异常：${e.message}，尝试其他方案...", e)
                }
            }
        } else {
            Log.d("ActionExecutor", "📋 Shizuku 不可用，尝试其他方案...")
        }

        // 方案3：如果 Shizuku 都失败，尝试使用 IME 模式
        if (!typeSuccess && MyInputMethodService.isEnabled()) {
            Log.d("ActionExecutor", "📱 使用 IME 模式输入文本：$text")
            typeSuccess = MyInputMethodService.typeText(text)
            if (typeSuccess) {
                delay(500)
                Log.d("ActionExecutor", "✅ IME 输入成功")
                return ExecuteResult(
                    success = true,
                    actionDetail = ActionDetail("type", text = text)
                )
            }
            Log.w("ActionExecutor", "⚠️ IME 输入失败，尝试无障碍服务备用方案...")
        }

        // 方案3：使用无障碍服务输入（需要找到输入框）
        if (!typeSuccess) {
            Log.d("ActionExecutor", "📱 使用无障碍服务输入文本：$text")
            
            // 在 ColorOS 上，可能需要等待根节点（增加等待时间到 5000ms）
            var root = if (AutoGLMAccessibilityService.isColorOSSystem()) {
                Log.d("ActionExecutor", "⏳ ColorOS 系统：等待有效根节点...")
                service.waitForValidRootNode(5000)
            } else {
                service.getRootNode()
            }
            
            // 如果等待根节点超时，尝试使用 Shizuku 点击屏幕底部中间区域（通常是输入框位置）来激活输入框
            var clickedInputArea = false
            if (root == null && AutoGLMAccessibilityService.isColorOSSystem() && com.example.open_autoglm_android.util.ShizukuInputHelper.isAvailable()) {
                Log.d("ActionExecutor", "⚠️ 等待根节点超时，尝试使用 Shizuku 点击输入框区域激活...")
                val displayMetrics = service.resources.displayMetrics
                val screenWidth = displayMetrics.widthPixels
                val screenHeight = displayMetrics.heightPixels
                // 点击屏幕底部中间区域（通常是输入框位置）
                val inputAreaX = screenWidth / 2
                val inputAreaY = (screenHeight * 0.85).toInt() // 屏幕底部 85% 位置
                try {
                    clickedInputArea = com.example.open_autoglm_android.util.ShizukuInputHelper.tap(inputAreaX.toFloat(), inputAreaY.toFloat())
                    if (clickedInputArea) {
                        Log.d("ActionExecutor", "✅ 已点击输入框区域，等待激活...")
                        delay(1000) // 等待输入框激活（增加等待时间）
                        // 再次尝试获取根节点（缩短等待时间）
                        root = service.waitForValidRootNode(2000)
                    }
                } catch (e: Exception) {
                    Log.w("ActionExecutor", "⚠️ Shizuku 点击输入框区域失败：${e.message}")
                }
            }
            
            if (root == null) {
                Log.w("ActionExecutor", "❌ 无法获取根节点，尝试使用备用输入方案...")
                
                // 备用方案1：优先尝试 Shizuku 输入（可能输入框现在已经激活了）
                if (com.example.open_autoglm_android.util.ShizukuInputHelper.isAvailable()) {
                    try {
                        Log.d("ActionExecutor", "🔄 尝试使用 Shizuku 输入文本（输入框可能已激活）...")
                        typeSuccess = com.example.open_autoglm_android.util.ShizukuInputHelper.inputText(text)
                        if (typeSuccess) {
                            delay(500)
                            Log.d("ActionExecutor", "✅ [Shizuku] 文本输入成功（备用方案）")
                            return ExecuteResult(
                                success = true,
                                actionDetail = ActionDetail("type", text = text)
                            )
                        }
                    } catch (e: Exception) {
                        Log.e("ActionExecutor", "❌ [Shizuku] 备用输入失败：${e.message}")
                    }
                    
                    // 备用方案2：如果 Shizuku input text 失败，尝试 Shizuku 粘贴模式
                    if (!typeSuccess) {
                        try {
                            val clipboard = service.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("auto_glm", text))
                            Log.d("ActionExecutor", "📋 已复制文本到剪贴板，尝试使用 Shizuku 模拟粘贴...")
                            delay(300)
                            
                            val pasteSuccess = com.example.open_autoglm_android.util.ShizukuInputHelper.keyEvent(279) // KEYCODE_PASTE
                            if (pasteSuccess) {
                                delay(500)
                                Log.d("ActionExecutor", "✅ [Shizuku] 使用粘贴模式输入成功（备用方案）")
                                return ExecuteResult(
                                    success = true,
                                    actionDetail = ActionDetail("type", text = text)
                                )
                            }
                        } catch (e: Exception) {
                            Log.e("ActionExecutor", "❌ [Shizuku] 粘贴模式失败：${e.message}")
                        }
                    }
                }
                
                // 备用方案3：如果 Shizuku 都失败，尝试使用 IME 输入（如果已启用）
                if (!typeSuccess && clickedInputArea && MyInputMethodService.isEnabled()) {
                    Log.d("ActionExecutor", "🔄 尝试使用 IME 输入（输入框可能已激活）...")
                    typeSuccess = MyInputMethodService.typeText(text)
                    if (typeSuccess) {
                        delay(500)
                        Log.d("ActionExecutor", "✅ IME 输入成功（备用方案）")
                        return ExecuteResult(
                            success = true,
                            actionDetail = ActionDetail("type", text = text)
                        )
                    }
                }
                
                return ExecuteResult(
                    success = false,
                    message = "无法获取根节点（ColorOS 系统可能需要更多时间加载）"
                )
            }
            
            val inputNode = findEditableNode(root)
            if (inputNode != null) {
                val rect = android.graphics.Rect()
                inputNode.getBoundsInScreen(rect)
                val x = rect.centerX().toFloat()
                val y = rect.centerY().toFloat()
                
                // 如果输入模式不是 SET_TEXT，需要先点击输入框激活，然后等待
                // setText 内部会处理点击，但我们这里需要额外等待以确保点击完成
                delay(300)  // 等待输入框激活
                
                typeSuccess = service.setText(inputNode, text)
                inputNode.recycle()
                delay(500)  // 等待文本输入完成
                root.recycle()
                
                if (typeSuccess) {
                    Log.d("ActionExecutor", "✅ 无障碍服务输入成功")
                    return ExecuteResult(
                        success = true,
                        actionDetail = ActionDetail("type", x1 = x, y1 = y, text = text)
                    )
                } else {
                    Log.w("ActionExecutor", "❌ 无障碍服务输入失败")
                }
            } else {
                root.recycle()
                Log.w("ActionExecutor", "❌ 找不到输入框，尝试使用备用输入方案...")
                
                // 备用方案1：优先尝试 Shizuku 输入
                if (com.example.open_autoglm_android.util.ShizukuInputHelper.isAvailable()) {
                    try {
                        Log.d("ActionExecutor", "🔄 尝试使用 Shizuku 输入文本（找不到输入框）...")
                        typeSuccess = com.example.open_autoglm_android.util.ShizukuInputHelper.inputText(text)
                        if (typeSuccess) {
                            delay(500)
                            Log.d("ActionExecutor", "✅ [Shizuku] 文本输入成功（备用方案）")
                            return ExecuteResult(
                                success = true,
                                actionDetail = ActionDetail("type", text = text)
                            )
                        }
                    } catch (e: Exception) {
                        Log.e("ActionExecutor", "❌ [Shizuku] 备用输入失败：${e.message}")
                    }
                    
                    // 备用方案2：如果 Shizuku input text 失败，尝试 Shizuku 粘贴模式
                    if (!typeSuccess) {
                        try {
                            val clipboard = service.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("auto_glm", text))
                            Log.d("ActionExecutor", "📋 已复制文本到剪贴板，尝试使用 Shizuku 模拟粘贴...")
                            delay(300)
                            
                            val pasteSuccess = com.example.open_autoglm_android.util.ShizukuInputHelper.keyEvent(279) // KEYCODE_PASTE
                            if (pasteSuccess) {
                                delay(500)
                                Log.d("ActionExecutor", "✅ [Shizuku] 使用粘贴模式输入成功（备用方案）")
                                return ExecuteResult(
                                    success = true,
                                    actionDetail = ActionDetail("type", text = text)
                                )
                            }
                        } catch (e: Exception) {
                            Log.e("ActionExecutor", "❌ [Shizuku] 粘贴模式失败：${e.message}")
                        }
                    }
                }
            }
        }
        
        return ExecuteResult(
            success = false,
            message = "文本输入失败：Shizuku、IME 和无障碍服务均失败"
        )
    }

    private suspend fun swipe(
        actionObj: JsonObject,
        screenWidth: Int,
        screenHeight: Int
    ): ExecuteResult {
        val start = actionObj.get("start")?.asJsonArray
        val end = actionObj.get("end")?.asJsonArray
        if (start == null || end == null || start.size() < 2 || end.size() < 2) return ExecuteResult(
            success = false,
            message = "Swipe 操作缺少 start 或 end 参数"
        )
        val (startX, startY) = convertRelativeToAbsolute(
            listOf(start[0].asFloat, start[1].asFloat),
            screenWidth,
            screenHeight
        )
        val (endX, endY) = convertRelativeToAbsolute(
            listOf(end[0].asFloat, end[1].asFloat),
            screenWidth,
            screenHeight
        )
        val swipeSuccess = service.swipe(startX, startY, endX, endY)
        if (!swipeSuccess) {
            Log.w("ActionExecutor", "⚠️ 滑动手势调度失败：($startX, $startY) -> ($endX, $endY)")
        }
        // 增加延迟，等待手势执行完成（手势持续时间为300ms，加上额外缓冲）
        delay(500)
        return ExecuteResult(
            success = swipeSuccess,
            message = if (swipeSuccess) "已滑动从 ($startX, $startY) 到 ($endX, $endY)" else "滑动手势调度失败",
            actionDetail = ActionDetail("swipe", x1 = startX, y1 = startY, x2 = endX, y2 = endY)
        )
    }

    private suspend fun back(): ExecuteResult {
        service.performBack()
        delay(500)
        return ExecuteResult(success = true, actionDetail = ActionDetail("back"))
    }

    private suspend fun home(): ExecuteResult {
        service.performHome()
        delay(500)
        return ExecuteResult(success = true, actionDetail = ActionDetail("home"))
    }

    private suspend fun longPress(
        actionObj: JsonObject,
        screenWidth: Int,
        screenHeight: Int
    ): ExecuteResult {
        val element = actionObj.get("element")?.asJsonArray
        if (element == null || element.size() < 2) return ExecuteResult(
            success = false,
            message = "LongPress 操作缺少 element 参数"
        )
        val (x, y) = convertRelativeToAbsolute(
            listOf(element[0].asFloat, element[1].asFloat),
            screenWidth,
            screenHeight
        )
        val longPressSuccess = service.longPress(x, y)
        if (!longPressSuccess) {
            Log.w("ActionExecutor", "⚠️ 长按手势调度失败：($x, $y)")
        }
        // 增加延迟，等待手势执行完成（手势持续时间为800ms，加上额外缓冲）
        delay(1000)
        return ExecuteResult(
            success = longPressSuccess,
            message = if (longPressSuccess) "已长按坐标: ($x, $y)" else "长按手势调度失败",
            actionDetail = ActionDetail("longpress", x1 = x, y1 = y)
        )
    }

    private suspend fun doubleTap(
        actionObj: JsonObject,
        screenWidth: Int,
        screenHeight: Int
    ): ExecuteResult {
        val element = actionObj.get("element")?.asJsonArray
        if (element == null || element.size() < 2) return ExecuteResult(
            success = false,
            message = "DoubleTap 操作缺少 element 参数"
        )
        val (x, y) = convertRelativeToAbsolute(
            listOf(element[0].asFloat, element[1].asFloat),
            screenWidth,
            screenHeight
        )
        val firstTapSuccess = service.tap(x, y)
        if (!firstTapSuccess) {
            Log.w("ActionExecutor", "⚠️ 第一次点击手势调度失败：($x, $y)")
        }
        delay(150)  // 等待第一次点击完成
        val secondTapSuccess = service.tap(x, y)
        if (!secondTapSuccess) {
            Log.w("ActionExecutor", "⚠️ 第二次点击手势调度失败：($x, $y)")
        }
        delay(200)  // 等待第二次点击完成
        val overallSuccess = firstTapSuccess && secondTapSuccess
        return ExecuteResult(
            success = overallSuccess,
            message = if (overallSuccess) "已双击坐标: ($x, $y)" else "双击手势调度失败",
            actionDetail = ActionDetail("doubletap", x1 = x, y1 = y)
        )
    }

    private suspend fun wait(actionObj: JsonObject): ExecuteResult {
        val durationMs = parseDurationMillis(actionObj.get("duration"))
        delay(durationMs)
        return ExecuteResult(
            success = true,
            message = "已等待 ${durationMs}ms",
            actionDetail = ActionDetail("wait")
        )
    }

    private fun parseDurationMillis(durationElement: JsonElement?): Long {
        if (durationElement == null) return 1000L
        if (durationElement.isJsonPrimitive) {
            val prim = durationElement.asJsonPrimitive
            if (prim.isNumber) return prim.asLong.coerceAtLeast(0L)
            if (prim.isString) {
                val raw = prim.asString.trim()
                val regex =
                    Regex("""(?i)(\d+(?:\.\d+)?)\s*(ms|millisecond|milliseconds|s|sec|secs|second|seconds)?""")
                val match = regex.find(raw)
                if (match != null) {
                    val value = match.groupValues[1].toDoubleOrNull() ?: 1.0
                    val unit = match.groupValues.getOrNull(2)?.lowercase()
                    val millis = when (unit) {
                        "ms", "millisecond", "milliseconds" -> value
                        "s", "sec", "secs", "second", "seconds" -> value * 1000
                        else -> value * 1000
                    }
                    return millis.toLong().coerceAtLeast(0L)
                }
            }
        }
        return 1000L
    }

    fun bringAppToForeground() {
        try {
            val packageName = service.packageName
            val intent = service.packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                service.startActivity(intent)
            }
        } catch (e: Exception) {
            Log.e("ActionExecutor", "返回应用失败", e)
        }
    }

    private fun getPackageName(appName: String): String {
        return AppRegistry.getPackageName(appName)
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2 && root.isEditable) return root
        val childCount = root.childCount
        if (childCount > 0) {
            val children = mutableListOf<AccessibilityNodeInfo>()
            for (i in 0 until childCount) {
                root.getChild(i)?.let { children.add(it) }
            }
            for (child in children) {
                val editable = findEditableNode(child)
                if (editable != null) {
                    for (otherChild in children) if (otherChild != child) otherChild.recycle()
                    child.recycle()
                    return editable
                }
                child.recycle()
            }
        }
        return null
    }
}
