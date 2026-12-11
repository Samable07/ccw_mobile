# CCW Mobile

这是共创世界（[ccw.site](https://www.ccw.site/)）的非官方（第三方） Android 客户端，使用 Kotlin + 原生 View 体系开发。  
由Samable和ta的AI工具们创建并维护。

声明：
1. 本项目与 ccw.site 官方无关。接口来自站点公开请求与第三方社区脚本，仅供学习交流。
2. 本项目使用MIT协议分享。
3. 本项目使用了AI辅助开发。
4. 本仓库可能并不会一直同步最新开发进度。

## 主要功能

- 首页与发现
- 文章浏览与编辑
- 作品信息
- 基本社交功能
- KukeChat及常规动态
- MoDeck模拟器及自定义移动端按键
- 数据中心、时长记录等

## 技术栈

| 类别      | 方案                                                                                                 |
| ------- | -------------------------------------------------------------------------------------------------- |
| 语言 / UI | Kotlin，原生 XML + ViewBinding，无 Compose                                                              |
| 网络      | OkHttp 4.12、Retrofit 2.9、Gson 2.10                                                                 |
| 图片      | Glide 4.16                                                                                         |
| 基础组件    | AndroidX AppCompat、Material、ConstraintLayout、RecyclerView、ViewPager2、SwipeRefreshLayout、Navigation |
| 协程      | kotlinx-coroutines 1.7.3                                                                           |
| 投屏      | androidx.mediarouter，自研 DLNA / SSDP / TS Muxer                                                     |

## 构建环境

| 项目                    | 版本                                           |
| --------------------- | -------------------------------------------- |
| JDK                   | 21（`gradle/gradle-daemon-jvm.properties` 指定） |
| Gradle                | 9.7.1（Wrapper 已内置）                           |
| Android Gradle Plugin | 9.3.0                                        |
| compileSdk            | 36                                           |
| minSdk                | 24                                           |
| targetSdk             | 36                                           |
| versionName           | 0.8.3（versionCode 30）                        |

构建步骤：

```bash
# 1. 配置本地 SDK 路径（该文件不进版本控制）
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 2. 编译 Debug 包
./gradlew assembleDebug
```

`gradle.properties` 中的 `org.gradle.java.home` 指向本机 JDK 路径，换机器时请按需修改或注释掉，交给 Gradle 自动探测。

## 目录结构

```
app/src/main/java/com/samable/ccw_mobile/
├── MainActivity.kt        底部四 Tab 容器（首页 / 文章 / 动态 / 我的）
├── api/                   登录与站点接口
├── model/                 数据模型
├── network/               Retrofit + OkHttp 客户端
├── ui/                    各功能页面
│   ├── home/ featured/ online/ playtime/    首页与发现
│   ├── article/ comment/                    文章与评论
│   ├── feed/ message/                       KukeChat 动态与消息
│   ├── creation/ customkeys/                作品与自定义按键
│   ├── login/ profile/ personalinfo/        账号
│   └── coins/ search/ settings/             其他
├── modeck/                设备控制与投屏（bridge / cast / controller / mapping）
├── webview/               WebView 封装与页面桥接
└── utils/                 工具类（Cookie、KukeChat 客户端、Markdown 渲染等）
```

规模：155 个 Kotlin 文件、约 5 万行代码、80 个布局。

## 已知限制

**仓库缺少 `utils/UpdateManager.kt`。** 该文件包含个人云盘的应用凭证，已通过 `.gitignore` 排除，因此直接 clone 后无法编译。可自行创建一个空实现替代：

```kotlin
package com.samable.ccw_mobile.utils

object UpdateManager {
    /** 由「我的 → 检查更新」调用；空实现即关闭应用内更新 */
    fun checkOnLaunch() = Unit
    fun checkManually(/* 传入你的 Activity 或回调，与原实现签名保持一致 */) = Unit
}
```

具体函数签名请按调用处（`MainActivity`、`ui/settings`）补齐，或直接把相关调用注释掉。

## 说明

- 所有站点接口均为非官方抓取，可能随网站改版失效。
- 动态页的 KukeChat 数据来自自托管后端（`chat-api.kuke.ink`），签名算法参考社区用户脚本实现。
- 仓库不包含签名证书与密钥，release 包需自备 keystore。

## 鸣谢
- [KukeMC](https://github.com/kukemc)
- [白猫](https://github.com/little-starts)
- [ccw.site](https://www.ccw.site/)
- [tablericons.com](https://tablericons.com/)
- 以及所有支持、使用软件的伙伴们❤️包括你
