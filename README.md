# MH HealthConnect

> 为**小米运动健康（中国区）**补回 **Health Connect** 数据同步能力，并支持自动周期同步。

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-LSPosed%20%7C%20Xposed-blue)](https://github.com/LSPosed/LSPosed)
[![Android](https://img.shields.io/badge/Android-5.0%2B-green)](https://developer.android.com)

---

## 📖 项目简介

小米运动健康（Mi Fitness）在中国区版本中，**默认不接入 Health Connect**。即使你手动授予了 HC 写入权限，数据也永远不会真正写入——因为 App 内部有一段硬编码的地区判断，中国区直接跳过整个同步流程。

本项目是一个 Xposed / LSPosed 模块，在**保持中国区**（不影响手环连接、配网、账号等功能）的前提下：

- ✅ 让"三方数据管理"页面显示 Health Connect 入口
- ✅ 放行 HC 同步链路，数据真正写入 Health Connect
- ✅ 自动周期同步，无需手动打开 App
- ✅ 可视化管理界面，可调同步频率、数据类型

---

## 🔍 问题根因

### 为什么国区永远不同步？

反编译 `com.mi.health` 3.59.2 后，可以在 `classes12.dex` 找到完整的 HC 同步实现（`StepSyncBiz`、`HrSyncBiz`、`SleepSyncBiz`、`CalorieSyncBiz`、`Spo2SyncBiz`、`HealthConnectSyncUtils`、`HealthConnectDBTriggerUtils`）。

**代码没有阉割，但启动条件被写死了。** 入口在：

```
com.xiaomi.fitness.repo.healthconnect.HealthConnectComponent.checkAndStartSync
      @ComponentTask(processName = ":device")
```

其内部协程 `HealthConnectComponent$checkAndStartSync$1` 的逻辑：

```java
boolean isInland     = RegionExtKt.isInland(RegionManager.getInstance());
boolean isHcInstalled = AccessManager.isHealthConnectInstalled(context);

if (!isInland && isHcInstalled) {
    HealthConnectDBTriggerUtils.INSTANCE.updateTriggersIfNeeded();   // 安装 DB 触发器
    HealthConnectSyncUtils.INSTANCE.syncDailyRecords(
        listOf("step", "hr", "spo2", "calorie", "sleep"));
    HealthConnectSyncUtils.INSTANCE.syncReport();
    HealthConnectDataSyncedReceiver.Companion.register();
} else {
    Logger.i("HealthConnectComponent", "main land do not use health connect!!");
}
```

国区 `isInland == true`，所以**永远走 else 分支**——连数据库触发器都不会安装。这就是为什么权限给了也白给：整条链路压根没启动。

### 为什么必须手动打开 App？

App 原生有一个自动同步机制：`HealthConnectDataSyncedReceiver` 监听三个广播来触发同步。

但发送方 `SummarySyncManager` 用的是 **`LocalBroadcastManager`**（混淆名 `Ljzf`）：

```java
Ljzf.sendBroadcast(intent);  // 进程内本地广播，出不了进程
```

所以进程一旦被回收，或者 App 没在前台，广播根本收不到 —— 必须点开 App 才能触发。

---

## ✨ 解决方案

### 1. 只放行 HC 链路，不伪造地区

直接改 `isInland` 全局返回 `false` 会带来灾难性后果：手环配对、账号区域、NFC、隐私设置全部出问题。

本模块的做法是 **hook `RegionExtKt.isInland`，但用调用栈前缀做精准过滤**：

```java
if (cn.startsWith("com.xiaomi.fitness.repo.healthconnect")
        || cn.startsWith("com.xiaomi.fit.fitness.remote.FitnessDataRemoteImpl")) {
    param.setResult(Boolean.FALSE);   // 只有 HC 链路看到"外区"
}
```

整个 APK 里 `isInland` 共有 **38 个调用点**（`mine` 15 个、`about` 6 个、`nfc` 4 个……），其余 37 处全部保持国区语义不变。

验证方式：hook 生效后 App 自己的日志会打印

```
init hc info:false - cn - true
              ↑         ↑
        被 hook 放行   地区仍然是 cn
```

地区是 `cn`，手环连接正常，只有 HC 那条路径"看起来像外区"。

### 2. 主动轮询替代失效的广播

在 `:device` 进程里起一个独立的 `HandlerThread` 定时器，绕过 `LocalBroadcastManager` 直接调用：

```java
HealthConnectSyncUtils.INSTANCE.syncDailyRecords(types);
HealthConnectSyncUtils.INSTANCE.syncReport();
```

这些方法内部自己切 `Dispatchers.IO` 起协程，不阻塞我们自己的线程。

`BaseSyncBiz` 的查询时间窗口是 **7 天**（`0x93a80` 秒），所以每轮轮询都会把最近 7 天内所有未同步记录补齐，偶发漏一次也能自动补上。

### 3. 触发器的时间阈值

有一个细节值得说明。App 安装触发器时生成的 SQL 带时间条件：

```sql
CREATE TRIGGER _trigger_health_connect_step_insert
AFTER INSERT ON step_record
FOR EACH ROW
WHEN new.isDeleted = 0 AND new.time >= 1796119881   -- 安装那一刻的时间戳
BEGIN
  INSERT INTO health_connect_sync_info (...) VALUES (...);
END
```

这是 App 自己的设计——避免首次启用时一次性灌入几万条历史数据。

**结果是：历史数据不会自动回填，但从触发器安装之后的新数据都会被捕获。** 你戴着手环产生的新步数、心率、血氧、睡眠会正常同步。

---

## 📱 功能

### 主界面

- **运行状态**：实时显示自动同步是否运行、同步间隔、上次同步时间
- **同步设置**
  - 自动同步开关
  - 同步间隔（1 / 2 / 5 / 10 / 15 / 30 / 60 分钟）
  - 运动记录同步开关
- **数据类型开关**：步数、心率、血氧、卡路里、睡眠，可单独开关
- **版本更新**
  - 更新源可自定义为任意 GitHub 仓库（`owner/repo` 或完整 URL）
  - 检查更新、打开发布页
- **关于**：模块版本、支持版本、工作方式

### 开发者页面

展示开发者信息、个人博客、个人主页、GitHub 仓库等链接。

---

## 🔧 技术实现细节

### 跨进程配置传递

UI 运行在 `com.operit.mhconnector` 进程，hook 运行在 `com.mi.health:device` 进程，两个应用 uid 不同，无法直接读对方的 `SharedPreferences`。

传统做法是 `XSharedPreferences` + `MODE_WORLD_READABLE`，但**从 Android 7.0 (API 24) 起该 mode 已被彻底禁用**，调用直接抛异常：

```
java.lang.SecurityException: MODE_WORLD_READABLE no longer supported
```

所以本模块改用 **ContentProvider** 的 `call()` 做跨进程配置读取：

```
content://com.operit.mhconnector.config
  ├─ call("get_config")           → Bundle 全部配置
  └─ call("set_last_sync", ts)    → hook 回写同步时间给 UI
```

hook 端通过 `createPackageContext` 拿到模块 Context 后调用。每轮同步前都会刷新一次配置，所以**改完设置无需重启进程**。

### 模块不需要重启即可改设置

因为配置是每轮同步时重新拉的：

```java
refreshConfig(ctx);                    // 每轮先刷新
int interval = getInt(KEY_INTERVAL, 5); // 读到最新值
if (getBool(KEY_ENABLED, true)) {
    doAutoSync(ctx, cl, interval);
}
```

---

## 📦 安装

### 前置要求

- 已 root 的 Android 设备（推荐 KernelSU / Magisk）
- 已安装 [LSPosed](https://github.com/LSPosed/LSPosed)（Xposed API 82+）
- 小米运动健康 **中国区** 版本（测试于 3.59.2）

### 步骤

1. 下载 `MHConnector-x.x.x.apk` 并安装
2. 打开 **LSPosed 管理器** → 模块 → 启用 **MH HealthConnect**
3. 在作用域中勾选 **小米运动健康**（`com.mi.health`）
4. 强制停止小米运动健康（或重启手机）
5. 打开小米运动健康 → 我的 → 三方数据管理 → 应能看到 **Health Connect** 条目
6. 进入并授予写入权限
7. 打开本模块的 App 图标，按需要调整同步设置

### 验证是否生效

查看 logcat：

```bash
adb logcat | grep MHConnector
```

正常应该看到：

```
MHConnector isInland -> false (health connect path)
HealthConnectComponent: init hc info:false - cn - true
HealthConnectDBTriggerUtils: add trigger: _trigger_health_connect_step_insert
MHConnector autoSync triggered: types=[step, hr, spo2, calorie, sleep] report=true interval=5min
```

---

## 🏗️ 从源码构建

本项目**不使用 Gradle**，用一套极简的 `build.sh` 直接调用 Android SDK 工具链，方便在手机端 proot 环境构建。

```bash
# 依赖：aapt2 / javac / d8 / zipalign / apksigner
# 以及 android.jar（修改 build.sh 里的 SDK 路径）
./build.sh
# 输出：out/MHConnector-x.x.x.apk
```

构建流程：

```
aapt2 compile → aapt2 link → javac → d8 → 打包 assets/xposed_init → zipalign → apksigner
```

**依赖文件准备：**

| 文件 | 说明 |
|------|------|
| `libs/api-82.jar` | 已随仓库提供，Xposed API |
| `libs/r8.jar` | **未随仓库提供**（体积约 15MB）。从 [R8 releases](https://r8.googlesource.com/r8) 或 Android SDK 的 `build-tools/*/lib/d8.jar` 获取后放入 `libs/` |
| `android.jar` | 来自 Android SDK `platforms/android-XX/android.jar`，修改 `build.sh` 顶部的 `ANDROID_JAR` 路径 |

> ⚠️ **注意**：`assets/xposed_init` 必须位于 APK 的 `assets/` 目录下，否则 LSPosed 无法识别模块入口类。如果打包后 LSPosed 列表里看不到模块，优先检查这一点。

---

## 📂 项目结构

```
mhconnector/
├── AndroidManifest.xml
├── build.sh                          # 无 Gradle 构建脚本
├── assets/
│   └── xposed_init                   # Xposed 入口声明
├── res/
│   ├── values/strings.xml
│   └── mipmap-hdpi/ic_launcher.png
├── libs/
│   ├── api-82.jar                    # Xposed API
│   └── r8.jar                        # d8
└── src/com/operit/mhconnector/
    ├── MainHook.java                 # 核心 Hook 逻辑
    ├── MainActivity.java             # 主界面
    ├── DeveloperActivity.java        # 开发者页面
    ├── ConfigProvider.java           # 跨进程配置 Provider
    ├── UpdateChecker.java            # GitHub 更新检查
    └── Prefs.java                    # 配置常量
```

---

## ⚠️ 已知限制

| 限制 | 说明 |
|------|------|
| **历史数据不回填** | 触发器带时间阈值，只有安装后的新数据会同步 |
| **进程死亡时停止** | `:device` 进程被杀后定时器停止；手环蓝牙服务通常会重新拉起进程并自动恢复 |
| **仅测试 3.59.2** | 其他版本的类名/方法名可能不同，需自行适配 |
| **不是官方功能** | 通过 Hook 实现，App 更新后可能失效 |

---

## 🔐 隐私说明

- 本模块**不收集任何数据**，不上传任何信息
- 唯一的网络请求是**检查更新**时访问 GitHub API（`api.github.com`），且仅在你手动点击"检查更新"时触发
- 所有健康数据始终留在你的设备和 Health Connect 中

---

## 🙏 致谢

- [LSPosed](https://github.com/LSPosed/LSPosed) — 优秀的 Xposed 框架实现
- Android 逆向工具链：`apktool`、`jadx`、`d8`

---

## 📄 License

[MIT](LICENSE)

---

## 👤 作者

**小新**

- 博客：[blog.xincloud.top](https://blog.xincloud.top)
- 主页：[www.xincloud.top](https://www.xincloud.top)
- GitHub：[@xinger12](https://github.com/xinger12)

---

<p align="center">
  <sub>如果这个项目帮到了你，欢迎点个 ⭐ Star</sub>
</p>