package com.example.open_autoglm_android.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object ScreenshotHelper {
    private const val TAG = "ScreenshotHelper"
    var mediaProjection: MediaProjection? = null
        private set
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var projectionCallback: MediaProjection.Callback? = null
    @Volatile
    private var isCapturing = false
    // 保持 VirtualDisplay 持续活跃，避免 MediaProjection 被系统停止
    private var persistentVirtualDisplay: VirtualDisplay? = null
    private var persistentImageReader: ImageReader? = null
    private var cachedWidth = 0
    private var cachedHeight = 0
    private var cachedDensity = 0
    // 标记 MediaProjection 是否已被使用（创建过 VirtualDisplay）
    @Volatile
    private var isProjectionUsed = false
    
    /**
     * 设置 MediaProjection 实例（在用户授权后调用）
     * 注意：每个 resultData 只能使用一次，如果 MediaProjection 已过期，需要重新请求权限
     */
    fun setMediaProjection(projection: MediaProjection?) {
        synchronized(this) {
            // 先清理旧的资源
            cleanupOldProjection()
            
            // 设置新的 projection
            mediaProjection = projection
            isProjectionUsed = false  // 重置使用标记
            
            // 为新 projection 注册回调（Android 14+ 必需）
            if (projection != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                projectionCallback = object : MediaProjection.Callback() {
                    override fun onStop() {
                        Log.d(TAG, "MediaProjection stopped by system")
                        synchronized(this@ScreenshotHelper) {
                            cleanupOldProjection()
                            isProjectionUsed = false
                        }
                    }
                }
                try {
                    projection.registerCallback(projectionCallback!!, mainHandler)
                    Log.d(TAG, "MediaProjection callback registered")
                } catch (e: Exception) {
                    Log.e(TAG, "注册 MediaProjection 回调失败：${e.message}", e)
                    projectionCallback = null
                }
            }
        }
    }
    
    /**
     * 清理旧的 MediaProjection 资源
     */
    private fun cleanupOldProjection() {
        // 先移除旧的回调
        val oldCallback = projectionCallback
        if (mediaProjection != null && oldCallback != null) {
            try {
                mediaProjection?.unregisterCallback(oldCallback)
            } catch (e: Exception) {
                Log.w(TAG, "取消注册回调失败：${e.message}")
            }
        }
        projectionCallback = null
        
        // 清理旧的持久化 VirtualDisplay
        try {
            persistentVirtualDisplay?.release()
        } catch (e: Exception) {
            Log.w(TAG, "释放旧持久化 VirtualDisplay 失败：${e.message}")
        }
        persistentVirtualDisplay = null
        
        try {
            persistentImageReader?.close()
        } catch (e: Exception) {
            Log.w(TAG, "关闭旧持久化 ImageReader 失败：${e.message}")
        }
        persistentImageReader = null
        
        // 清除缓存的尺寸
        cachedWidth = 0
        cachedHeight = 0
        cachedDensity = 0
        
        // 停止旧的 projection
        val oldProjection = mediaProjection
        if (oldProjection != null) {
            try {
                oldProjection.stop()
            } catch (e: Exception) {
                Log.w(TAG, "停止旧 MediaProjection 失败：${e.message}")
            }
        }
    }
    
    /**
     * 使用 MediaProjection 截图
     * 使用持久的 VirtualDisplay 来保持 MediaProjection 活跃，避免被系统停止
     */
    suspend fun takeScreenshot(context: Context): Bitmap? = withContext(Dispatchers.IO) {
        // 防止并发截图
        if (isCapturing) {
            Log.w(TAG, "截图正在进行中，请等待")
            return@withContext null
        }
        
        val projection = synchronized(this@ScreenshotHelper) {
            mediaProjection
        } ?: run {
            Log.e(TAG, "MediaProjection 未初始化，请先请求权限")
            return@withContext null
        }
        
        isCapturing = true
        
        try {
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val displayMetrics = DisplayMetrics()
            windowManager.defaultDisplay.getMetrics(displayMetrics)
            val width = displayMetrics.widthPixels
            val height = displayMetrics.heightPixels
            val density = displayMetrics.densityDpi
            
            // 确保回调已注册（Android 14+ 必需）
            synchronized(this@ScreenshotHelper) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && projectionCallback == null && mediaProjection != null) {
                    projectionCallback = object : MediaProjection.Callback() {
                        override fun onStop() {
                            Log.d(TAG, "MediaProjection stopped during capture")
                            synchronized(this@ScreenshotHelper) {
                                isCapturing = false
                                cleanupOldProjection()
                                isProjectionUsed = false
                            }
                        }
                    }
                    try {
                        mediaProjection?.registerCallback(projectionCallback!!, mainHandler)
                        Log.d(TAG, "MediaProjection callback registered before capture")
                    } catch (e: Exception) {
                        Log.e(TAG, "注册回调失败：${e.message}", e)
                        projectionCallback = null
                    }
                }
            }
            
            // 如果持久化的 VirtualDisplay 不存在或尺寸不匹配，创建新的
            // 但要注意：每个 MediaProjection 实例只能创建一次 VirtualDisplay
            val needRecreate: Boolean
            synchronized(this@ScreenshotHelper) {
                needRecreate = persistentVirtualDisplay == null || 
                              persistentImageReader == null ||
                              cachedWidth != width || 
                              cachedHeight != height || 
                              cachedDensity != density ||
                              !isProjectionUsed
            }
            
            if (needRecreate) {
                Log.d(TAG, "需要创建/重新创建持久化 VirtualDisplay (尺寸: ${width}x${height}, density: $density)")
                
                // 清理旧的（如果存在）
                synchronized(this@ScreenshotHelper) {
                    try {
                        persistentVirtualDisplay?.release()
                    } catch (e: Exception) {
                        Log.w(TAG, "清理旧的持久化 VirtualDisplay 失败: ${e.message}")
                    }
                    persistentVirtualDisplay = null
                    
                    try {
                        persistentImageReader?.close()
                    } catch (e: Exception) {
                        Log.w(TAG, "关闭旧的持久化 ImageReader 失败: ${e.message}")
                    }
                    persistentImageReader = null
                }
                
                // 创建持久的 ImageReader 和 VirtualDisplay
                val newImageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
                
                try {
                    val newVirtualDisplay = projection.createVirtualDisplay(
                        "Screenshot",
                        width,
                        height,
                        density,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        newImageReader.surface,
                        null,
                        null
                    )
                    
                    synchronized(this@ScreenshotHelper) {
                        persistentVirtualDisplay = newVirtualDisplay
                        persistentImageReader = newImageReader
                        cachedWidth = width
                        cachedHeight = height
                        cachedDensity = density
                        isProjectionUsed = true  // 标记已使用
                    }
                    
                    Log.d(TAG, "持久化 VirtualDisplay 创建成功 (${width}x${height})")
                } catch (e: SecurityException) {
                    Log.e(TAG, "创建持久化 VirtualDisplay 失败，MediaProjection 可能已过期或被重用: ${e.message}", e)
                    newImageReader.close()
                    synchronized(this@ScreenshotHelper) {
                        mediaProjection = null
                        isProjectionUsed = false
                        projectionCallback = null
                    }
                    cachedWidth = 0
                    cachedHeight = 0
                    cachedDensity = 0
                    return@withContext null
                } catch (e: IllegalStateException) {
                    Log.e(TAG, "创建持久化 VirtualDisplay 失败，可能 MediaProjection 已被使用: ${e.message}", e)
                    newImageReader.close()
                    synchronized(this@ScreenshotHelper) {
                        // 如果是因为重用问题，需要重新请求权限
                        mediaProjection = null
                        isProjectionUsed = false
                    }
                    return@withContext null
                }
                
                // 等待 VirtualDisplay 准备就绪
                delay(300)
            } else {
                Log.d(TAG, "重用现有的持久化 VirtualDisplay")
            }
            
            // 使用持久的 ImageReader 获取图像（尝试多次）
            val currentImageReader: ImageReader?
            synchronized(this@ScreenshotHelper) {
                currentImageReader = persistentImageReader
            }
            
            if (currentImageReader == null) {
                Log.e(TAG, "ImageReader 为 null，无法获取图像")
                return@withContext null
            }
            
            var image: android.media.Image? = null
            var retryCount = 0
            val maxRetries = 5
            while (image == null && retryCount < maxRetries) {
                image = currentImageReader.acquireLatestImage()
                if (image == null) {
                    retryCount++
                    if (retryCount < maxRetries) {
                        delay(100) // 等待 100ms 后重试
                        Log.d(TAG, "无法获取图像，重试 $retryCount/$maxRetries")
                    }
                }
            }
            
            image ?: run {
                Log.w(TAG, "无法获取图像，已重试 $maxRetries 次，可能是临时问题或 MediaProjection 已过期")
                // 清理 VirtualDisplay 资源，但保留 MediaProjection（可能是临时问题）
                synchronized(this@ScreenshotHelper) {
                    try {
                        persistentVirtualDisplay?.release()
                        persistentImageReader?.close()
                    } catch (ex: Exception) {
                        Log.w(TAG, "清理资源失败: ${ex.message}")
                    }
                    persistentVirtualDisplay = null
                    persistentImageReader = null
                    cachedWidth = 0
                    cachedHeight = 0
                    cachedDensity = 0
                    isProjectionUsed = false
                    // 注意：不在这里清空 mediaProjection，保留权限以便下次使用
                    // 如果 MediaProjection 真的过期，会在下次创建 VirtualDisplay 时抛出异常
                    Log.d(TAG, "已清理 VirtualDisplay 资源，但保留 MediaProjection 以便下次使用")
                }
                return@withContext null
            }
            
            // 将 Image 转换为 Bitmap
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * width
            
            val bitmap = Bitmap.createBitmap(
                width + rowPadding / pixelStride,
                height,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            
            // 裁剪掉填充部分
            val finalBitmap = if (rowPadding == 0) {
                bitmap
            } else {
                Bitmap.createBitmap(bitmap, 0, 0, width, height)
            }
            
            image.close()
            
            Log.d(TAG, "截图成功：${finalBitmap.width}x${finalBitmap.height}")
            return@withContext finalBitmap
        } catch (e: Exception) {
            Log.e(TAG, "截图失败：${e.message}", e)
            // 如果是 SecurityException 或 IllegalStateException，说明 MediaProjection 已过期或被重用
            if (e is SecurityException || e is IllegalStateException) {
                Log.e(TAG, "MediaProjection 已过期或被重用，需要重新请求权限: ${e.message}")
                synchronized(this@ScreenshotHelper) {
                    try {
                        persistentVirtualDisplay?.release()
                        persistentImageReader?.close()
                    } catch (ex: Exception) {
                        Log.w(TAG, "清理资源失败: ${ex.message}")
                    }
                    persistentVirtualDisplay = null
                    persistentImageReader = null
                    cachedWidth = 0
                    cachedHeight = 0
                    cachedDensity = 0
                    isProjectionUsed = false
                    // 标记 MediaProjection 已过期，需要重新请求权限
                    mediaProjection = null
                    projectionCallback = null
                    Log.d(TAG, "已清空 MediaProjection，下次需要重新请求权限")
                }
            } else {
                // 其他异常可能是临时问题，保留 MediaProjection
                Log.w(TAG, "截图异常（非过期错误），保留 MediaProjection: ${e.message}")
            }
            return@withContext null
        } finally {
            isCapturing = false
        }
    }
    
    /**
     * 清理资源（但保留 MediaProjection 和持久化的 VirtualDisplay，以便后续使用）
     */
    fun cleanup() {
        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
            Log.w(TAG, "清理 VirtualDisplay 失败: ${e.message}")
        }
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (e: Exception) {
            Log.w(TAG, "清理 ImageReader 失败: ${e.message}")
        }
        imageReader = null
        isCapturing = false
        // 注意：不在这里停止 mediaProjection 和持久化的 VirtualDisplay
        // 持久化的 VirtualDisplay 需要保持活跃以维持 MediaProjection
    }
    
    /**
     * 完全清理资源，包括停止 MediaProjection 和持久化的 VirtualDisplay
     */
    fun cleanupAll() {
        cleanup()
        
        // 清理持久化的 VirtualDisplay
        try {
            persistentVirtualDisplay?.release()
        } catch (e: Exception) {
            Log.w(TAG, "清理持久化 VirtualDisplay 失败: ${e.message}")
        }
        persistentVirtualDisplay = null
        
        try {
            persistentImageReader?.close()
        } catch (e: Exception) {
            Log.w(TAG, "清理持久化 ImageReader 失败: ${e.message}")
        }
        persistentImageReader = null
        
        val callback = projectionCallback
        if (mediaProjection != null && callback != null) {
            try {
                mediaProjection?.unregisterCallback(callback)
            } catch (e: Exception) {
                Log.w(TAG, "取消注册回调失败：${e.message}")
            }
        }
        projectionCallback = null
        mediaProjection?.stop()
        mediaProjection = null
        
        // 清除缓存的尺寸
        cachedWidth = 0
        cachedHeight = 0
        cachedDensity = 0
    }
}
