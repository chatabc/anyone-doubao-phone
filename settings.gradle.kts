pluginManagement {
    repositories {
        // 阿里云镜像（优先）
        maven { url = uri("https://artifact.bytedance.com/repository/Volcengine/") }
        // 阿里云镜像（加速国内依赖）
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/central") }
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        // JetBrains仓库（Compose需要）
        maven { url = uri("https://maven.pkg.jetbrains.space/kotlin/p/kotlin/dev") }// 原有仓库
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // 火山引擎Maven仓库（豆包SDK必需，优先）
        maven { url = uri("https://artifact.bytedance.com/repository/Volcengine/") }
        // 阿里云镜像（加速）
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/central") }
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        // 保留原有 Google 和 Maven 仓库
        google()
        mavenCentral()
    }
}

rootProject.name = "Open-AutoGLM-Android"
include(":app")