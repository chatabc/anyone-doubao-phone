package com.example.open_autoglm_android

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.open_autoglm_android.navigation.Screen
import com.example.open_autoglm_android.ui.screen.AdvancedAuthScreen
import com.example.open_autoglm_android.ui.screen.AppsScreen
import com.example.open_autoglm_android.ui.screen.MainScreen
import com.example.open_autoglm_android.ui.screen.ModelConfigScreen
import com.example.open_autoglm_android.ui.screen.PromptLogScreen
import com.example.open_autoglm_android.ui.screen.SettingsScreen
import com.example.open_autoglm_android.ui.theme.OpenAutoGLMAndroidTheme
import com.example.open_autoglm_android.ui.viewmodel.AppsViewModel
import com.example.open_autoglm_android.ui.viewmodel.SettingsViewModel
import com.example.open_autoglm_android.util.AccessibilityServiceHelper
import com.example.open_autoglm_android.util.AuthHelper
import com.example.open_autoglm_android.util.AuthHelper.hasWriteSecureSettingsPermission
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity(),
    Shizuku.OnBinderReceivedListener,
    Shizuku.OnBinderDeadListener,
    ServiceConnection,
    Shizuku.OnRequestPermissionResultListener,
    LifecycleEventObserver {

    companion object {
        private const val APPLICATION_ID = "com.example.open_autoglm_android"
        private const val TAG = "MainActivity"
        private const val PERMISSION_CODE = 10001
    }

    private val settingsViewModel by viewModels<SettingsViewModel>()
    private val appsViewModel by viewModels<AppsViewModel>()

    private var userService: IUserService? = null
    private val userServiceArgs = Shizuku.UserServiceArgs(ComponentName(APPLICATION_ID, UserService::class.java.name))
        .daemon(false)
        .processNameSuffix("adb_shell")
        .debuggable(false)
        .version(1)

    private val hasRecordAudioPermission = mutableStateOf(false)
    private lateinit var requestRecordAudioPermission: ActivityResultLauncher<String>
    private lateinit var requestMediaProjectionLauncher: ActivityResultLauncher<android.content.Intent>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 1. 先初始化麦克风权限状态
        hasRecordAudioPermission.value = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        // 2. 初始化麦克风权限申请器
        initRecordAudioPermissionLauncher()
        
        // 2.5. 初始化 MediaProjection 权限申请器
        initMediaProjectionLauncher()
        
        // 2.6. 处理截图权限请求 Intent
        handleScreenshotPermissionRequest(intent)
        
        // 2.7. 处理无障碍权限请求 Intent
        handleAccessibilityPermissionsRequest(intent)

        // 3. 初始化生命周期观察者（Shizuku监听移到onStateChanged的ON_START中）
        initObserver()

        // 4. 启用沉浸式
        enableEdgeToEdge()

        // 5. 设置UI（合并且简化逻辑）
        var showAccessibilityPermissionsDialog by mutableStateOf(false)
        var missingPermissionsList by mutableStateOf<List<String>>(emptyList())
        val activity = this
        
        // 检查是否需要显示无障碍权限对话框
        intent?.let { incomingIntent ->
            if (incomingIntent.action == "com.example.open_autoglm_android.REQUEST_ACCESSIBILITY_PERMISSIONS") {
                val missingPerms = incomingIntent.getStringArrayListExtra("missing_permissions")?.toList() ?: emptyList()
                if (missingPerms.isNotEmpty()) {
                    missingPermissionsList = missingPerms
                    showAccessibilityPermissionsDialog = true
                }
            }
        }
        
        setContent {
            OpenAutoGLMAndroidTheme {
                // 无障碍权限请求对话框
                if (showAccessibilityPermissionsDialog && missingPermissionsList.isNotEmpty()) {
                    AlertDialog(
                        onDismissRequest = { showAccessibilityPermissionsDialog = false },
                        icon = {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "权限警告",
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        title = {
                            Text("需要授予无障碍服务权限")
                        },
                        text = {
                            Column {
                                Text("应用需要以下权限才能正常工作：")
                                Spacer(modifier = Modifier.height(8.dp))
                                missingPermissionsList.forEach { perm ->
                                    Text("• $perm", modifier = Modifier.padding(vertical = 2.dp))
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    "请点击\"去设置\"按钮前往无障碍设置页面，然后关闭并重新启用本服务，确保勾选所有权限选项。",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showAccessibilityPermissionsDialog = false
                                    activity.openAccessibilitySettingsForPermissions()
                                }
                            ) {
                                Text("去设置")
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = { showAccessibilityPermissionsDialog = false }
                            ) {
                                Text("取消")
                            }
                        }
                    )
                }
                
                if (!hasRecordAudioPermission.value) {
                    // 麦克风权限申请UI
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(text = "AutoGLM + 豆包实时语音助手")
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(onClick = { requestRecordAudioPermission.launch(Manifest.permission.RECORD_AUDIO) }) {
                            Text(text = "请求麦克风权限")
                        }
                    }
                } else {
                    // 主UI布局
                    var selectedTab by rememberSaveable { mutableStateOf(Screen.Main) }
                    val navController = rememberNavController()

                    Scaffold(
                        bottomBar = {
                            NavigationBar {
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Home, contentDescription = "首页") },
                                    label = { Text("首页") },
                                    selected = selectedTab == Screen.Main,
                                    onClick = {
                                        selectedTab = Screen.Main
                                        navController.navigate(Screen.Main.name) {
                                            popUpTo(Screen.Main.name) { inclusive = false }
                                            launchSingleTop = true
                                        }
                                    }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Apps, contentDescription = "应用") },
                                    label = { Text("应用") },
                                    selected = selectedTab == Screen.Apps,
                                    onClick = {
                                        selectedTab = Screen.Apps
                                        navController.navigate(Screen.Apps.name) {
                                            popUpTo(Screen.Main.name) { inclusive = false }
                                            launchSingleTop = true
                                        }
                                    }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Description, contentDescription = "日志") },
                                    label = { Text("日志") },
                                    selected = selectedTab == Screen.PromptLog,
                                    onClick = {
                                        selectedTab = Screen.PromptLog
                                        navController.navigate(Screen.PromptLog.name) {
                                            popUpTo(Screen.Main.name) { inclusive = false }
                                            launchSingleTop = true
                                        }
                                    }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Settings, contentDescription = "设置") },
                                    label = { Text("设置") },
                                    selected = selectedTab == Screen.Settings,
                                    onClick = {
                                        selectedTab = Screen.Settings
                                        navController.navigate(Screen.Settings.name) {
                                            popUpTo(Screen.Main.name) { inclusive = false }
                                            launchSingleTop = true
                                        }
                                    }
                                )
                            }
                        }
                    ) { innerPadding ->
                        NavHost(
                            navController = navController,
                            startDestination = Screen.Main.name,
                            modifier = Modifier
                                .padding(innerPadding)
                                .consumeWindowInsets(innerPadding)
                        ) {
                            composable(Screen.Main.name) { MainScreen() }
                            composable(Screen.PromptLog.name) {
                                Surface(
                                    modifier = Modifier.fillMaxSize(),
                                    color = MaterialTheme.colorScheme.background
                                ) { PromptLogScreen() }
                            }
                            composable(Screen.Apps.name) {
                                Surface(
                                    modifier = Modifier.fillMaxSize(),
                                    color = MaterialTheme.colorScheme.background
                                ) { AppsScreen(viewModel = appsViewModel) }
                            }
                            composable(Screen.AdvancedAuth.name) {
                                Surface(
                                    modifier = Modifier.fillMaxSize(),
                                    color = MaterialTheme.colorScheme.background
                                ) {
                                    AdvancedAuthScreen(onBack = { navController.popBackStack() })
                                }
                            }
                            composable(Screen.Settings.name) {
                                SettingsScreen(
                                    viewModel = settingsViewModel,
                                    onNavigateToAdvancedAuth = { navController.navigate(Screen.AdvancedAuth.name) },
                                    onNavigateToModelConfig = { navController.navigate(Screen.ModelConfig.name) }
                                )
                            }
                            composable(Screen.ModelConfig.name) {
                                ModelConfigScreen { navController.popBackStack() }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 初始化麦克风权限申请器（修复context使用，添加异常捕获）
     */
    private fun initRecordAudioPermissionLauncher() {
        requestRecordAudioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            try {
                hasRecordAudioPermission.value = granted
                val toastText = if (granted) {
                    "麦克风权限已授予"
                } else {
                    "需要麦克风权限才能使用豆包语音对话功能"
                }
                // 使用applicationContext避免内存泄漏
                Toast.makeText(applicationContext, toastText, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Log.e(TAG, "麦克风权限申请回调异常: ${e.message}", e)
            }
        }
    }
    
    /**
     * 初始化 MediaProjection 权限申请器（用于截图）
     */
    private fun initMediaProjectionLauncher() {
        requestMediaProjectionLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            try {
                if (result.resultCode == android.app.Activity.RESULT_OK) {
                    val data = result.data
                    val mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                    
                    // Android 14+ 需要在前台服务中获取 MediaProjection
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        // 确保前台服务正在运行
                        com.example.open_autoglm_android.service.MediaProjectionService.start(this)
                        lifecycleScope.launch {
                            delay(500) // 等待服务启动
                            try {
                                val projection = mediaProjectionManager.getMediaProjection(
                                    android.app.Activity.RESULT_OK,
                                    data!!
                                )
                                com.example.open_autoglm_android.util.ScreenshotHelper.setMediaProjection(projection)
                                Toast.makeText(applicationContext, "截图权限已授予", Toast.LENGTH_SHORT).show()
                                Log.d(TAG, "MediaProjection 权限已授予")
                            } catch (e: Exception) {
                                Log.e(TAG, "获取 MediaProjection 失败: ${e.message}", e)
                                Toast.makeText(applicationContext, "获取截图权限失败: ${e.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else {
                        val projection = mediaProjectionManager.getMediaProjection(
                            android.app.Activity.RESULT_OK,
                            data!!
                        )
                        com.example.open_autoglm_android.util.ScreenshotHelper.setMediaProjection(projection)
                        Toast.makeText(applicationContext, "截图权限已授予", Toast.LENGTH_SHORT).show()
                        Log.d(TAG, "MediaProjection 权限已授予")
                    }
                } else {
                    Toast.makeText(applicationContext, "需要截图权限才能使用屏幕截图功能", Toast.LENGTH_SHORT).show()
                    Log.w(TAG, "MediaProjection 权限被拒绝")
                    // 停止前台服务
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        com.example.open_autoglm_android.service.MediaProjectionService.stop(this)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "MediaProjection 权限申请回调异常: ${e.message}", e)
                Toast.makeText(applicationContext, "截图权限申请失败: ${e.message}", Toast.LENGTH_SHORT).show()
                // 停止前台服务
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    com.example.open_autoglm_android.service.MediaProjectionService.stop(this)
                }
            }
        }
    }
    
    /**
     * 请求 MediaProjection 权限（用于截图）
     */
    fun requestScreenshotPermission() {
        try {
            // Android 14+ 需要先启动前台服务
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                com.example.open_autoglm_android.service.MediaProjectionService.start(this)
                // 等待服务启动
                lifecycleScope.launch {
                    delay(500)
                    launchPermissionRequest()
                }
            } else {
                launchPermissionRequest()
            }
        } catch (e: Exception) {
            Log.e(TAG, "请求截图权限失败: ${e.message}", e)
            Toast.makeText(applicationContext, "无法请求截图权限: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
    
    private fun launchPermissionRequest() {
        try {
            val mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
            val intent = mediaProjectionManager.createScreenCaptureIntent()
            requestMediaProjectionLauncher.launch(intent)
        } catch (e: Exception) {
            Log.e(TAG, "启动权限请求失败: ${e.message}", e)
            Toast.makeText(applicationContext, "无法启动权限请求: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
    
    /**
     * 处理截图权限请求 Intent
     */
    private fun handleScreenshotPermissionRequest(intent: android.content.Intent?) {
        if (intent?.action == "com.example.open_autoglm_android.REQUEST_SCREENSHOT_PERMISSION") {
            requestScreenshotPermission()
        }
    }
    
    /**
     * 处理无障碍权限请求 Intent
     */
    private fun handleAccessibilityPermissionsRequest(intent: android.content.Intent?) {
        if (intent?.action == "com.example.open_autoglm_android.REQUEST_ACCESSIBILITY_PERMISSIONS") {
            // Intent 已在 onCreate 的 setContent 中处理，这里只是标记已处理
            Log.d(TAG, "收到无障碍权限请求 Intent")
        }
    }
    
    /**
     * 打开无障碍设置页面（用于权限配置）
     */
    fun openAccessibilitySettingsForPermissions() {
        try {
            val intent = android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(intent)
            Toast.makeText(
                applicationContext,
                "请在无障碍设置中找到本应用，关闭并重新启用，确保勾选所有权限",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Log.e(TAG, "无法打开无障碍设置页面：${e.message}", e)
            Toast.makeText(
                applicationContext,
                "请手动前往：设置 > 无障碍 > 找到本应用并重新配置权限",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /**
     * 检查并请求Shizuku权限（仅在Binder连接后调用）
     */
    private fun checkShizukuPermission() {
        try {
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                AuthHelper.requestShizukuPermission(this, PERMISSION_CODE)
            } else {
                connectShizuku()
            }
        } catch (e: IllegalStateException) {
            // 捕获Binder未连接的异常
            Log.e(TAG, "Shizuku Binder未连接，延迟1秒重试", e)
            lifecycleScope.launch {
                delay(1000)
                checkShizukuPermission()
            }
        } catch (e: Exception) {
            Log.e(TAG, "检查Shizuku权限异常: ${e.message}", e)
            Toast.makeText(applicationContext, "Shizuku权限检查失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 初始化生命周期观察者（修复协程逻辑，Shizuku监听移到ON_START）
     */
    private fun initObserver() {
        lifecycle.addObserver(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingsViewModel.uiState.collect { uiState ->
                    // 移除自动开启悬浮窗的不合理逻辑（避免强制修改用户设置）
                    if (!uiState.isAccessibilityEnabled && hasWriteSecureSettingsPermission(this@MainActivity)) {
                        try {
                            AccessibilityServiceHelper.ensureServiceEnabledViaSecureSettings(this@MainActivity)
                        } catch (e: Exception) {
                            Log.e(TAG, "启用辅助功能异常: ${e.message}", e)
                        }
                    }
                }
            }
        }
    }

    override fun onBinderReceived() {
        Log.i(TAG, "Shizuku Binder已接收")
        // Binder连接成功后再检查权限（核心修复点）
        checkShizukuPermission()
    }

    override fun onBinderDead() {
        Log.w(TAG, "Shizuku Binder已断开")
        Toast.makeText(applicationContext, "Shizuku服务已断开，部分功能将不可用", Toast.LENGTH_SHORT).show()
        userService = null
    }

    override fun onServiceConnected(p0: ComponentName?, binder: IBinder?) {
        try {
            Log.i(TAG, "Shizuku UserService已连接")
            if (binder != null && binder.pingBinder()) {
                userService = IUserService.Stub.asInterface(binder)

                // 授予WRITE_SECURE_SETTINGS权限（添加异常捕获）
                if (!hasWriteSecureSettingsPermission(this@MainActivity)) {
                    val packageName = packageName
                    val permission = "android.permission.WRITE_SECURE_SETTINGS"
                    val command = "pm grant $packageName $permission"

                    lifecycleScope.launch {
                        try {
                            val code = userService?.execArr(arrayOf("sh", "-c", command)) ?: -1
                            delay(500)
                            if (code != -1 && hasWriteSecureSettingsPermission(this@MainActivity)) {
                                Toast.makeText(applicationContext, "系统权限已授予，无感保活已开启", Toast.LENGTH_SHORT).show()
                                AccessibilityServiceHelper.ensureServiceEnabledViaSecureSettings(this@MainActivity)
                            } else {
                                Toast.makeText(applicationContext, "系统权限授予失败，请手动开启", Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "执行权限授予命令异常: ${e.message}", e)
                            Toast.makeText(applicationContext, "权限授予失败: ${e.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "连接Shizuku Service异常: ${e.message}", e)
            Toast.makeText(applicationContext, "Shizuku服务连接失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onServiceDisconnected(p0: ComponentName?) {
        Log.w(TAG, "Shizuku UserService已断开")
        userService = null
    }

    @Deprecated("Use Activity Result API instead")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                connectShizuku()
            } else {
                Toast.makeText(applicationContext, "Shizuku权限申请失败，系统级功能无法使用", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 连接Shizuku服务（添加异常捕获，避免连接失败闪退）
     */
    private fun connectShizuku() {
        try {
            if (userService != null) {
                Log.i(TAG, "Shizuku Service已连接，无需重复操作")
                return
            }
            // 直接尝试绑定Shizuku服务（去掉报错的状态判断）
            Shizuku.bindUserService(userServiceArgs, this)
        } catch (e: Exception) {
            Log.e(TAG, "绑定Shizuku Service异常: ${e.message}", e)
            Toast.makeText(applicationContext, "绑定Shizuku服务失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 生命周期状态变化（核心修复：正确注册/移除Shizuku监听）
     */
    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_START -> {
                Log.i(TAG, "Activity ON_START，注册Shizuku监听")
                // 注册Shizuku监听（Sticky模式：如果Binder已接收，会立即回调onBinderReceived）
                Shizuku.addRequestPermissionResultListener(this)
                Shizuku.addBinderReceivedListenerSticky(this)
                Shizuku.addBinderDeadListener(this)
            }
            Lifecycle.Event.ON_STOP -> {
                Log.i(TAG, "Activity ON_STOP，移除Shizuku监听")
                Shizuku.removeRequestPermissionResultListener(this)
                Shizuku.removeBinderReceivedListener(this)
                Shizuku.removeBinderDeadListener(this)
            }
            Lifecycle.Event.ON_DESTROY -> {
                Log.i(TAG, "Activity ON_DESTROY，解绑Shizuku Service")
                try {
                    if (userService != null && Shizuku.pingBinder()) {
                        Shizuku.unbindUserService(userServiceArgs, this, false)
                    }
                    userService = null
                    lifecycle.removeObserver(this)
                } catch (e: Exception) {
                    Log.e(TAG, "解绑Shizuku Service异常: ${e.message}", e)
                }
            }
            else -> {}
        }
    }

    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
        if (requestCode == PERMISSION_CODE) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                connectShizuku()
            } else {
                Toast.makeText(applicationContext, "Shizuku权限被拒绝，无法使用系统级功能", Toast.LENGTH_SHORT).show()
            }
        }
    }
}