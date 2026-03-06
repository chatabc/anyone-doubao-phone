<div align="center">

# 🤖 Open-AutoGLM-Android

**人人都能拥有的 AI 手机助手**

基于 Android 无障碍服务的智能手机自动化助手，使用 AutoGLM 视觉语言模型实现自然语言指令的手机操作

[![GitHub release](https://img.shields.io/github/release/chatabc/anyone-doubao-phone.svg)](https://github.com/chatabc/anyone-doubao-phone/releases)
[![GitHub downloads](https://img.shields.io/github/downloads/chatabc/anyone-doubao-phone/total.svg)](https://github.com/chatabc/anyone-doubao-phone/releases)
[![License](https://img.shields.io/github/license/chatabc/anyone-doubao-phone.svg)](LICENSE)
[![Stars](https://img.shields.io/github/stars/chatabc/anyone-doubao-phone.svg)](https://github.com/chatabc/anyone-doubao-phone/stargazers)

[English](README_EN.md) | 中文

</div>

---

## 🎬 视频演示

<div align="center">

### 📺 有了这个软件，人人都能拥有豆包手机！

[![有了这个软件，人人都能拥有豆包手机！](https://i0.hdslb.com/bfs/archive/placeholder.jpg)](https://b23.tv/miK0AHs)

**👆 点击观看完整演示视频**

[哔哩哔哩观看](https://b23.tv/miK0AHs) | [Bilibili](https://b23.tv/miK0AHs)

</div>

---

## ✨ 功能特点

| 特性 | 描述 |
|------|------|
| 🤖 **AI 驱动** | 使用 AutoGLM 视觉语言模型理解屏幕内容并执行操作 |
| 📱 **无需 ADB** | 完全基于 Android 无障碍服务，无需连接电脑 |
| 🎯 **自然语言** | 使用自然语言描述任务，AI 自动规划并执行 |
| 🔄 **对话交互** | 支持多步骤任务，AI 会记住上下文并继续执行 |
| 🎤 **语音控制** | 支持语音输入，解放双手 |
| 🛠️ **易于使用** | 简洁的界面，只需输入任务描述即可 |

---

## 📸 界面演示

<div align="center">

![界面演示](interface.jpg)

</div>

---

## 📋 系统要求

- **Android 版本**：Android 11 (API 30) 或更高版本
- **设备要求**：支持无障碍服务的 Android 设备
- **网络要求**：需要网络连接以访问 AutoGLM API
- **权限要求**：
  - 无障碍服务权限（必需）
  - 网络访问权限（必需）
  - 查询所有应用权限（用于启动应用）

---

## 🚀 快速开始

### 1️⃣ 安装应用

从 [Release 页面](https://github.com/chatabc/anyone-doubao-phone/releases) 下载最新的 APK 文件并安装到您的 Android 设备上。

### 2️⃣ 配置 API

1. 打开应用，进入"设置"页面
2. 在智谱平台申请 API Key（访问 https://open.bigmodel.cn/）
3. 填写以下信息：
   - **API Key**：您的智谱 API Key
   - **Base URL**：默认为 `https://open.bigmodel.cn/api/paas/v4`
   - **Model Name**：默认为 `autoglm-phone`
4. 点击"保存设置"

### 3️⃣ 启用无障碍服务

1. 在设置页面，点击"前往设置"按钮
2. 在系统无障碍设置中找到"AutoGLM Android"
3. 开启无障碍服务
4. 返回应用，确认状态显示为"已启用"
5. ⚠️ **重要**：在系统设置中将本应用的 **电量消耗/电池策略** 设置为 **无限制/不受限制**，防止切到后台后任务被系统终止

### 4️⃣ 开始使用

返回"对话"页面，在输入框中输入您的任务描述：

```
💬 示例指令：
• "打开QQ"
• "打开QQ后打开xxx群"
• "在美团上搜索奶茶"
• "打开微信，给张三发消息"
• "帮我搜索附近的咖啡店"
```

点击"发送"按钮，AI 会自动分析屏幕并执行操作！

---

## 🎮 支持的操作

| 操作 | 描述 |
|------|------|
| **Launch** | 启动应用 |
| **Tap** | 点击屏幕坐标 |
| **Type** | 输入文本 |
| **Swipe** | 滑动屏幕 |
| **Back** | 返回上一页 |
| **Home** | 返回桌面 |
| **Long Press** | 长按 |
| **Double Tap** | 双击 |
| **Wait** | 等待 |

---

## ⚠️ 注意事项

| 注意项 | 说明 |
|--------|------|
| 无障碍服务 | 应用需要无障碍服务权限才能正常工作，请务必开启 |
| 截图功能 | 需要 Android 11 或更高版本，低版本设备可能无法使用 |
| 模拟器限制 | 在 Android 模拟器上运行时，截图功能可能无法正常工作，建议在真机上测试 |
| 网络连接 | 需要稳定的网络连接以访问 AutoGLM API |
| API 费用 | 使用 AutoGLM API 可能会产生费用，请查看智谱平台的定价信息 |

---

## ❓ 常见问题

<details>
<summary><b>Q: 为什么无法获取屏幕截图？</b></summary>

请确保：
- Android 版本为 11 (API 30) 或更高
- 无障碍服务已启用
- 如果是在模拟器上，截图功能可能无法正常工作

</details>

<details>
<summary><b>Q: 为什么任务执行失败？</b></summary>

可能的原因：
- 无障碍服务未启用
- API Key 配置错误
- 网络连接问题
- 任务描述不够清晰
- 系统对本应用的电量/电池策略未设置为「无限制」，导致后台执行时被系统杀死

</details>

<details>
<summary><b>Q: 如何查看 AI 的思考过程？</b></summary>

在对话界面中，点击助手消息中的"展开思考过程"按钮即可查看。

</details>

---

## 🏗️ 技术架构

```
┌─────────────────────────────────────────────────────────────┐
│                        UI Layer                              │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐         │
│  │ ChatScreen  │  │SettingsScreen│  │ AppsScreen  │         │
│  └─────────────┘  └─────────────┘  └─────────────┘         │
│                      Jetpack Compose                         │
├─────────────────────────────────────────────────────────────┤
│                      ViewModel Layer                         │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐         │
│  │ChatViewModel│  │SettingsVM   │  │ AppsViewModel│         │
│  └─────────────┘  └─────────────┘  └─────────────┘         │
├─────────────────────────────────────────────────────────────┤
│                      Domain Layer                            │
│  ┌─────────────────┐  ┌─────────────────┐                  │
│  │ ActionExecutor  │  │   AppRegistry   │                  │
│  └─────────────────┘  └─────────────────┘                  │
├─────────────────────────────────────────────────────────────┤
│                      Data Layer                              │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐         │
│  │ ModelClient │  │ Preferences │  │   Room DB   │         │
│  └─────────────┘  └─────────────┘  └─────────────┘         │
├─────────────────────────────────────────────────────────────┤
│                    Service Layer                             │
│  ┌─────────────────────────────────────────────┐           │
│  │        AutoGLMAccessibilityService          │           │
│  │  • Screen Capture  • Gesture Execution      │           │
│  │  • Node Traversal  • App Launch             │           │
│  └─────────────────────────────────────────────┘           │
└─────────────────────────────────────────────────────────────┘
```

| 组件 | 技术 |
|------|------|
| UI 框架 | Jetpack Compose |
| 架构模式 | MVVM (Model-View-ViewModel) |
| 网络请求 | Retrofit + OkHttp |
| 数据存储 | DataStore Preferences + Room |
| 异步处理 | Kotlin Coroutines + Flow |
| 无障碍服务 | Android AccessibilityService API |

---

## 👨‍💻 开发

### 构建要求

- Android Studio Hedgehog 或更高版本
- JDK 11 或更高版本
- Android SDK API 30 或更高

### 构建步骤

```bash
# 克隆项目
git clone https://github.com/chatabc/anyone-doubao-phone.git

# 打开项目
cd anyone-doubao-phone

# 构建 APK
./gradlew assembleRelease
```

---

## 📄 许可证

本项目采用 MIT 许可证。详情请参阅 [LICENSE](LICENSE) 文件。

---

## 🙏 致谢

- 感谢 [Open-AutoGLM](https://github.com/zai-org/Open-AutoGLM) 项目提供的灵感
- 感谢智谱 AI 提供的 AutoGLM 模型
- 感谢 [xinzezhu/Open-AutoGLM-Android](https://github.com/xinzezhu/Open-AutoGLM-Android) 提供的基础框架

---

## 💝 支持作者

如果这个项目对您有帮助，欢迎请我喝杯咖啡 ☕

<div align="center">

![Pay](pay.jpg)

</div>

---

## 💬 交流群

QQ 交流群：**734202636**

---

<div align="center">

**⚠️ 注意：本项目仅供学习和研究使用。使用本应用时，请遵守相关法律法规和平台使用条款。**

---

**[⬆ 返回顶部](#-open-autoglm-android)**

</div>
