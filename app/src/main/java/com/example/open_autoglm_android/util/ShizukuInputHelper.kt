package com.example.open_autoglm_android.util

import android.util.Log
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 使用 Shizuku 执行系统级输入操作的辅助类
 * 可以作为无障碍服务手势的备用方案
 */
object ShizukuInputHelper {
    private const val TAG = "ShizukuInputHelper"
    
    /**
     * 创建 Shizuku 进程的辅助方法（处理不同版本的 API 兼容性）
     */
    private fun createShizukuProcess(command: String): ShizukuRemoteProcess? {
        return try {
            // 方法1：尝试直接调用 getMethod
            try {
                val method = Shizuku::class.java.getMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java
                )
                method.invoke(null, arrayOf("sh", "-c", command), null, null) as ShizukuRemoteProcess
            } catch (e: NoSuchMethodException) {
                // 方法2：尝试使用 getDeclaredMethod（如果是私有方法）
                try {
                    val declaredMethod = Shizuku::class.java.getDeclaredMethod(
                        "newProcess",
                        Array<String>::class.java,
                        Array<String>::class.java,
                        String::class.java
                    )
                    declaredMethod.isAccessible = true
                    declaredMethod.invoke(null, arrayOf("sh", "-c", command), null, null) as ShizukuRemoteProcess
                } catch (e2: NoSuchMethodException) {
                    // 方法3：尝试使用 String[] 类型（Java 数组类型）
                    try {
                        val stringArrayClass = Class.forName("[Ljava.lang.String;")
                        val method3 = Shizuku::class.java.getMethod(
                            "newProcess",
                            stringArrayClass,
                            stringArrayClass,
                            String::class.java
                        )
                        method3.invoke(null, arrayOf("sh", "-c", command), null, null) as ShizukuRemoteProcess
                    } catch (e3: NoSuchMethodException) {
                        // 方法4：遍历所有方法，找到匹配的 newProcess 方法
                        val newProcessMethod = Shizuku::class.java.methods.firstOrNull { method ->
                            method.name == "newProcess" && 
                            method.parameterCount == 3 &&
                            method.parameterTypes[0].isArray &&
                            (method.parameterTypes[1] == null || method.parameterTypes[1].isArray) &&
                            method.parameterTypes[2] == String::class.java
                        }
                        if (newProcessMethod != null) {
                            newProcessMethod.isAccessible = true
                            newProcessMethod.invoke(null, arrayOf("sh", "-c", command), null, null) as ShizukuRemoteProcess
                        } else {
                            throw NoSuchMethodException("找不到 newProcess 方法")
                        }
                    }
                }
            }
        } catch (e: Exception) {
                Log.e(TAG, "创建 Shizuku 进程失败: ${e.javaClass.simpleName}: ${e.message}", e)
                // 输出所有可用的方法名，用于调试
                Log.d(TAG, "Shizuku 类中所有方法名: ${Shizuku::class.java.methods.map { it.name }.distinct().joinToString()}")
                null
            }
    }
    
    /**
     * 检查 Shizuku 是否可用且已授权
     * @return Pair<是否可用, 详细状态信息>
     */
    fun isAvailable(): Boolean {
        return try {
            if (!Shizuku.pingBinder()) {
                Log.w(TAG, "❌ Shizuku binder 不可用 - 请确保已安装 Shizuku 应用并启动服务")
                Log.w(TAG, "   安装指南：https://shizuku.rikka.app/")
                Log.w(TAG, "   启动方法：打开 Shizuku 应用 > 点击「通过 ADB 启动」或「通过 Root 启动」")
                return false
            }
            val hasPermission = Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!hasPermission) {
                Log.w(TAG, "⚠️ Shizuku 已安装但未授权 - 请在 Shizuku 应用中授予权限")
                Log.w(TAG, "   授权方法：打开 Shizuku 应用 > 找到本应用 > 授予权限")
            }
            hasPermission
        } catch (e: Exception) {
            Log.e(TAG, "❌ Shizuku 检查失败: ${e.message}", e)
            false
        }
    }
    
    /**
     * 获取 Shizuku 详细状态信息（用于诊断）
     */
    fun getStatusInfo(): String {
        return try {
            val binderAvailable = Shizuku.pingBinder()
            if (!binderAvailable) {
                return "Shizuku 未安装或服务未启动\n" +
                        "请安装 Shizuku 应用：https://shizuku.rikka.app/\n" +
                        "启动方法：打开 Shizuku 应用 > 点击「通过 ADB 启动」"
            }
            val hasPermission = Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!hasPermission) {
                return "Shizuku 已安装但未授权\n" +
                        "授权方法：打开 Shizuku 应用 > 找到本应用 > 授予权限"
            }
            "Shizuku 已就绪，可以使用"
        } catch (e: Exception) {
            "Shizuku 检查异常: ${e.message}"
        }
    }
    
    /**
     * 使用 Shizuku 执行 input tap 命令
     * @param x X 坐标（像素）
     * @param y Y 坐标（像素）
     * @return 是否成功执行
     */
    suspend fun tap(x: Float, y: Float): Boolean = withContext(Dispatchers.IO) {
        if (!isAvailable()) {
            val statusInfo = getStatusInfo()
            Log.w(TAG, "❌ Shizuku 不可用或未授权，无法执行点击")
            Log.w(TAG, "   状态详情：$statusInfo")
            return@withContext false
        }
        
        try {
            // 将浮点坐标转换为整数（input tap 命令需要整数坐标）
            val xInt = x.toInt()
            val yInt = y.toInt()
            val command = "input tap $xInt $yInt"
            
            Log.d(TAG, "📱 [Shizuku] 准备执行点击命令: $command (原始坐标: $x, $y)")
            
            // 使用 Shizuku 执行命令
            val process = createShizukuProcess(command) ?: run {
                Log.e(TAG, "无法创建 Shizuku 进程，所有方法都失败了")
                return@withContext false
            }
            
            // 等待命令执行完成
            val exitCode = process.waitFor()
            
            // 读取输出（如果有）
            val output = StringBuilder()
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    output.appendLine(line)
                }
            }
            
            val errorOutput = StringBuilder()
            BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    errorOutput.appendLine(line)
                }
            }
            
            if (exitCode == 0) {
                Log.d(TAG, "✅ [Shizuku] 点击命令执行成功: ($xInt, $yInt)")
                if (output.isNotEmpty()) {
                    Log.v(TAG, "[Shizuku] 命令输出: $output")
                }
                return@withContext true
            } else {
                Log.w(TAG, "⚠️ [Shizuku] 点击命令执行失败，退出码: $exitCode")
                if (errorOutput.isNotEmpty()) {
                    Log.w(TAG, "[Shizuku] 错误输出: $errorOutput")
                }
                return@withContext false
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "❌ [Shizuku] 执行点击时发生安全异常: ($x, $y)", e)
            return@withContext false
        } catch (e: Exception) {
            Log.e(TAG, "❌ [Shizuku] 执行点击时发生异常: ($x, $y)", e)
            return@withContext false
        }
    }
    
    /**
     * 使用 Shizuku 执行 input swipe 命令
     */
    suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, duration: Int = 300): Boolean = withContext(Dispatchers.IO) {
        if (!isAvailable()) {
            return@withContext false
        }
        
        try {
            val command = "input swipe ${startX.toInt()} ${startY.toInt()} ${endX.toInt()} ${endY.toInt()} $duration"
            Log.d(TAG, "📱 [Shizuku] 准备执行滑动命令: $command")
            
            val process = createShizukuProcess(command) ?: run {
                Log.e(TAG, "无法创建 Shizuku 进程")
                return@withContext false
            }
            
            val exitCode = process.waitFor()
            val success = exitCode == 0
            if (success) {
                Log.d(TAG, "✅ [Shizuku] 滑动命令执行成功")
            } else {
                Log.w(TAG, "⚠️ [Shizuku] 滑动命令执行失败，退出码: $exitCode")
            }
            return@withContext success
        } catch (e: Exception) {
            Log.e(TAG, "❌ [Shizuku] 执行滑动时发生异常", e)
            return@withContext false
        }
    }
    
    /**
     * 使用 Shizuku 执行 input text 命令
     */
    suspend fun inputText(text: String): Boolean = withContext(Dispatchers.IO) {
        if (!isAvailable()) {
            return@withContext false
        }
        
        try {
            // input text 命令需要转义特殊字符
            val escapedText = text
                .replace(" ", "%s")
                .replace("&", "\\&")
                .replace("|", "\\|")
                .replace(";", "\\;")
                .replace("(", "\\(")
                .replace(")", "\\)")
            
            val command = "input text \"$escapedText\""
            Log.d(TAG, "📱 [Shizuku] 准备执行文本输入命令: $command")
            
            val process = createShizukuProcess(command) ?: run {
                Log.e(TAG, "无法创建 Shizuku 进程")
                return@withContext false
            }
            
            val exitCode = process.waitFor()
            val success = exitCode == 0
            if (success) {
                Log.d(TAG, "✅ [Shizuku] 文本输入命令执行成功")
            } else {
                Log.w(TAG, "⚠️ [Shizuku] 文本输入命令执行失败，退出码: $exitCode")
            }
            return@withContext success
        } catch (e: Exception) {
            Log.e(TAG, "❌ [Shizuku] 执行文本输入时发生异常", e)
            return@withContext false
        }
    }
    
    /**
     * 使用 Shizuku 执行 input keyevent 命令
     */
    suspend fun keyEvent(keyCode: Int): Boolean = withContext(Dispatchers.IO) {
        if (!isAvailable()) {
            return@withContext false
        }
        
        try {
            val command = "input keyevent $keyCode"
            Log.d(TAG, "📱 [Shizuku] 准备执行按键命令: $command")
            
            val process = createShizukuProcess(command) ?: run {
                Log.e(TAG, "无法创建 Shizuku 进程")
                return@withContext false
            }
            
            val exitCode = process.waitFor()
            val success = exitCode == 0
            if (success) {
                Log.d(TAG, "✅ [Shizuku] 按键命令执行成功: KEYCODE_$keyCode")
            } else {
                Log.w(TAG, "⚠️ [Shizuku] 按键命令执行失败，退出码: $exitCode")
            }
            return@withContext success
        } catch (e: Exception) {
            Log.e(TAG, "❌ [Shizuku] 执行按键时发生异常", e)
            return@withContext false
        }
    }
}
