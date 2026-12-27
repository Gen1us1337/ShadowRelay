# Android 构建配置与资源说明

- 覆盖文件/目录：`android/build.gradle`、`android/settings.gradle`、`android/gradle.properties`、`android/app/build.gradle`、`android/gradle/wrapper/gradle-wrapper.properties` + `gradle-wrapper.jar`、`android/gradlew`、`android/gradlew.bat`、`android/app/src/main/AndroidManifest.xml`、`android/app/src/main/res/**`、`android/rules.example.json`、`android/README.md`。
- 版本：`versionName 0.2.1-android`、`versionCode 2`（`app/build.gradle`）；与根 Maven 工程（0.3.0，Java release 25）无关。**Android 仍是旧协议/旧规则模型**；本次交付只编译/打包，不迁移。

## 一、Gradle 工程配置

### `android/build.gradle`（根）

```groovy
plugins {
    id 'com.android.application' version '8.7.3' apply false
}
```

### `android/settings.gradle`

- `pluginManagement.repositories`：`google()`、`mavenCentral()`、`gradlePluginPortal()`；
- `dependencyResolutionManagement.repositoriesMode = FAIL_ON_PROJECT_REPOS`；`repositories`：`google()`、`mavenCentral()`；
- `rootProject.name = "ShadowRelayAndroid"`；`include ':app'`。

### `android/gradle.properties`

- `org.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8`；
- `android.useAndroidX=false`（**不使用 AndroidX/AppCompat**；`MainActivity extends android.app.Activity`）；
- `android.nonTransitiveRClass=true`。

### Gradle Wrapper（`gradlew` / `gradlew.bat` / `gradle/wrapper/`）

- `gradle-wrapper.properties`：`distributionUrl=https\://mirrors.cloud.tencent.com/gradle/gradle-8.9-bin.zip`、`distributionSha256Sum=d725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab`、`networkTimeout=60000`、`validateDistributionUrl=true`、`distributionBase=GRADLE_USER_HOME`、`distributionPath=wrapper/dists`。
- `gradle-wrapper.jar` 已提交（`.gitignore` 规则 `*.jar` 有例外 `!android/gradle/wrapper/gradle-wrapper.jar`）。
- 本机 `.tools/gradle-8.9` 为本地 Gradle 发行目录；无网络或不想走镜像时可直接用本地 `gradle` 可执行文件（效果等同 `./gradlew`）。默认构建需要 JDK 17。

### `android/app/build.gradle`

```groovy
plugins { id 'com.android.application' }
android {
    namespace 'org.shadowrelay.android'
    compileSdk 35
    defaultConfig {
        applicationId 'org.shadowrelay.android'
        minSdk 29; targetSdk 35; versionCode 2; versionName '0.2.1-android'
    }
    compileOptions { sourceCompatibility JavaVersion.VERSION_17; targetCompatibility JavaVersion.VERSION_17 }
    buildTypes {
        debug { applicationIdSuffix '.debug'; versionNameSuffix '-debug' }
        release { minifyEnabled false; signingConfig signingConfigs.debug }
    }
    packaging { resources.excludes += ['META-INF/*.SF', 'META-INF/*.DSA', 'META-INF/*.RSA'] }
}
```

- 无第三方依赖块（只用 Android SDK 与 JDK/org.json；Gradle 插件为 AGP 8.7.3）。
- **release 用 Android Debug 签名（`signingConfigs.debug`）自签名**，仅供测试侧载；正式分发需替换为自己的 release keystore 与 `signingConfig`。
- `debug` 的 `applicationIdSuffix ".debug"`、`versionNameSuffix "-debug"` → 可与 release 同时安装（包名不同）。
- `packaging.resources.excludes` 排除 META-INF 签名文件（避免依赖冲突；当前无三方依赖）。

## 二、`AndroidManifest.xml`（`android/app/src/main/AndroidManifest.xml`）

- 权限：`INTERNET`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS`。
- `<application android:allowBackup="false" android:icon="@mipmap/ic_launcher" android:roundIcon="@mipmap/ic_launcher" android:label="@string/app_name" android:supportsRtl="true" android:theme="@style/ShadowRelayTheme">`。
- `MainActivity`：`android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|uiMode"`、`exported="true"`、`label="@string/app_name"`、`intent-filter MAIN + LAUNCHER`。
- `ShadowVpnService`：`exported="true"`、`foregroundServiceType="specialUse"`、`permission="android.permission.BIND_VPN_SERVICE"`、`intent-filter action android.net.VpnService`、`<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="VPN HTTP proxy for user-configured domain rules" />`。
- 需求：`minSdk 29` 才支持 `VpnService.Builder.setHttpProxy`（方案 A 前提）。

## 三、资源（`android/app/src/main/res/`）

| 文件 | 用途 |
| --- | --- |
| `mipmap-mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi/ic_launcher.png` | 各密度启动器图标（龙娘头像） |
| `drawable/ic_notification.xml` | 前台通知小图标（`ShadowVpnService.buildNotification`） |
| `values/strings.xml` | `app_name=ShadowRelay` |
| `values/styles.xml` | `ShadowRelayTheme`（`@android:style/Theme.Material.NoActionBar`；背景/状态栏/导航栏 `#050A14`，`windowLightStatusBar=false`、`windowLightNavigationBar=false`，`colorAccent=#38BDF8`，`fontFamily=sans`） |

- 四主题系统栏颜色由 `ThemeColors` + `MainActivity.applySystemBars` 动态设置；`styles.xml` 是启动/默认深色外观。
- `assets/`（`index.html`、`style.css`、`app.js`、图标、看板娘）见 `structure/android/Assets.md`。

## 四、`rules.example.json`（`android/rules.example.json`）

```json
{
  "schemaVersion": 1,
  "kind": "shadowrelay-rules",
  "domains": ["pixiv.net", "pixiv.org", "pximg.net", "youtube.com", "googlevideo.com", "example.com"],
  "ports": [443, 80]
}
```

可作为“分流规则 → 导入规则 JSON”的示例；解析规则见 `structure/android/RulesFile.md`。

## 五、`android/README.md`（Android 用户/开发文档）

- 实测记录/说明（截至本次交付前）：`./gradlew assembleDebug` / `assembleRelease` 曾 `BUILD SUCCESSFUL`；APK `aapt2 dump badging`（包名、`targetSdkVersion 35`、权限/服务声明）与 `apksigner verify`（v2 签名，Android Debug 自签名）通过；与桌面 `ControlPayloads.java`/`Protocol.java` 逐字段核对（帧头、OPEN/OPEN_RESULT、PING/PONG、RULE_SYNC/RULE_SYNC_RESULT）；Chromium 390×844 手机视口四主题截图无横向溢出、无 JS 错误。**未做**：实体 Android 设备安装、VPN 授权、系统代理是否被特定浏览器采纳、真机 TLS/热同步端到端。
- README 包含：方案 A 原理、Android 10 原因、功能、安装（侧载）、首次使用、在线修改规则（RULE_SYNC）、独立 `rules.json` 与导入/导出、手机特色化与四主题、已知限制、构建、目录结构、改服务端了吗（没有；兼容旧协议）、本机已验证项、真机测试清单、故障排查、许可。
- README 中部分发布说明（如“已发布的侧载 APK 请查看 v0.2.3”“Android APK 与 v0.2.1 相同”）是历史记录；当前发布以 lead 最终上传的 Release 资产与 `SHA256SUMS` 为准。
- README 与源码的边界（重要）：Android **不迁移**到 0.3.0 控制 API/服务器权威规则/全局模式；`RULE_SYNC` 整表覆盖会改变服务器规则（见 `structure/android/README.md`）。

## 六、构建命令（本机环境）

```bash
# 本机工具（workspace 根 .tools；不在仓库内）：
#   .tools/jdk17            JDK 17（AGP 8.7.3 最低 JDK 17）
#   .tools/android-sdk      Android SDK（Platform 35 / Build-Tools 35.0.0）
#   .tools/gradle-8.9       本地 Gradle 8.9（可替代下载镜像）
# Windows PowerShell 示例：
$env:JAVA_HOME = 'C:\Users\Administrator\Documents\deepseek-harness\default-workspace\.tools\jdk17'
$env:ANDROID_HOME = 'C:\Users\Administrator\Documents\deepseek-harness\default-workspace\.tools\android-sdk'
cd android
.\gradlew.bat assembleDebug
.\gradlew.bat assembleRelease
# 或在 android/local.properties 写 sdk.dir=...（不提交）
# 输出：
#   android/app/build/outputs/apk/debug/app-debug.apk
#   android/app/build/outputs/apk/release/app-release.apk
```

- 需网络（下载 Gradle 8.9 镜像与 Maven 依赖）或已有 Gradle/Maven 缓存（本机 `android/.gradle`、`~/.gradle`）；离线时用 `.tools/gradle-8.9/bin/gradle` 执行 `assembleDebug/assembleRelease` 并确保依赖缓存存在。
- 本次交付只要求编译/打包 Android；不改 Android 协议/UI。
- 发布命名：最终 Release 的 Android 资产名由 lead 发布流程确定（旧资产名为 `ShadowRelay-0.2.1-android-debug.apk`、`ShadowRelay-0.2.1-android-release-selfsigned.apk`，位于 `dist/android/` 旧产物）；`SHA256SUMS` 与其它平台资产一起生成。

## 七、注意点

1. **JDK 版本**：Android 需 **JDK 17**；根 Maven 工程需 **JDK 25+**（本机 JDK 27）。不要用同一个 JDK 同时满足两者（JDK 27 上 AGP 8.7.3 可能不兼容，README 指定 JDK 17）。
2. **`release` 不是正式签名**：`signingConfig signingConfigs.debug`；APK 可侧载但不应发布到应用商店；`versionCode 2`/`0.2.1-android` 与根工程版本 0.3.0 不同步。
3. **`android.useAndroidX=false`**：不要引入 AndroidX 依赖/AppCompat 迁移（需同时改 Manifest 主题、Activity 等；本次未做）。
4. **`local.properties` 与 build 输出**：`android/local.properties`、`android/.gradle/`、`android/app/build/`、`android/build/` 在 `.gitignore` 中（Gradle Wrapper 的 jar 例外已提交）；不要提交本机 SDK 路径。
5. **Gradle Wrapper 下载源**：腾讯云镜像 + SHA-256 校验；若镜像不可用，改 `gradle-wrapper.properties` 的 `distributionUrl` 为官方 `https://services.gradle.org/distributions/gradle-8.9-bin.zip`（并保留/更新校验和）。
6. **清单权限与前台服务**：Android 14+ 需要 `FOREGROUND_SERVICE_SPECIAL_USE` 及 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`；`POST_NOTIFICATIONS` 仅 13+ 运行时请求（拒绝不影响 VPN）。
7. **四主题资源同步**：`styles.xml` 固定默认深色；主题动态色在 `ThemeColors`/`style.css`/`app.js`/`index.html`（见 `Assets.md`、`ThemeColors.md`）。
8. **无自动化测试/无 Instrumentation 测试**：`android/app/src/test`/`androidTest` 不存在；验证依赖编译 + APK 检查 + 手工真机清单（README）。
9. **不与根 Maven 多模块混编**：Android 独立 Gradle 工程，根 `mvn` 不会编译 Android；发布需要额外执行 `gradlew`。
10. **旧协议兼容性**：Android 的 `RelayClient` 只实现旧帧类型 1–9；服务端 0.3.0 保留兼容。Android 不读取/理解新控制 API 帧；若服务端未来移除 `RULE_SYNC` 兼容，Android 将失效（本次未改）。
