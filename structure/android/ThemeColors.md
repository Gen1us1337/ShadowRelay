# ThemeColors.java（Android 四主题的系统栏颜色）

- 路径：`android/app/src/main/java/org/shadowrelay/android/ThemeColors.java`
- 所属包：`org.shadowrelay.android`
- 角色：把 WebView 前端的四套主题映射到 Android 系统状态栏/导航栏底色与浅色图标标志；与 `assets/style.css` 的 CSS 变量、`assets/app.js` 的 `meta[name=theme-color]` 保持一致。

## 一、映射表

```java
static int background(String theme)
static boolean isLight(String theme)
```

| theme | 系统栏背景色（ARGB） | `isLight` | 主题名（CSS） |
| --- | --- | --- | --- |
| `"neon"`（默认/未知/null/其它） | `0xFF050A14`（深空蓝黑） | false | 01 霓虹玻璃 |
| `"frost"` | `0xFFEEF4FF`（霜白浅蓝） | true | 02 晴空霜光 |
| `"noir"` | `0xFFF5EBDD`（象牙暖纸） | true | 03 绯月典藏 |
| `"lilac"` | `0xFF120F2E`（暮紫） | false | 04 紫罗兰星轨 |

- `isLight(theme)`：`"frost".equals(theme) || "noir".equals(theme)`（只有这两套浅色主题为 true）。
- 未知值一律按 `neon`（深色）处理，与 `RelayConfig.isTheme`/`app.js` 的 `applyThemeDom` 缺省一致。

## 二、使用位置

- **`MainActivity.applySystemBars(String theme)`**：
  - `window.setStatusBarColor(bg)`、`window.setNavigationBarColor(bg)`；
  - `isLight(theme)` 为 true 时给 `DecorView` 的 `systemUiVisibility` 加上 `SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR`（深色图标），否则清除这两位；
  - 调用时机：`onCreate` 用 `app.config().theme` 初始化；`Bridge.setTheme(theme)` 在 `runOnUiThread` 中再次应用。
- **`assets/style.css`**：`body[data-theme="frost"|"noir"|"lilac"]` 的 CSS 变量、默认 `{neon}`；`app.js` 的 `applyThemeDom` 同步 `meta theme-color`（与上表色值相同：frost `#EEF4FF`、noir `#F5EBDD`、lilac `#120F2E`、neon `#050A14`）。
- **`res/values/styles.xml`**：`ShadowRelayTheme`（`Theme.Material.NoActionBar`）的静态默认背景/状态栏/导航栏 `#050A14`、`windowLightStatusBar=false`、`windowLightNavigationBar=false`、`colorAccent=#38BDF8`（启动时/未应用主题前的默认深色）。
- **`res/values` 仅含 strings/styles**；四主题系统栏颜色由本类动态设置，不放在资源里。

## 三、注意点

1. **三处必须同步**：`ThemeColors`（Java 常量）↔ `style.css` 的 `--bg`/`--bg-deep` 与主题块 ↔ `app.js` 的 `meta theme-color`/主题名映射。新增/改名主题时三处一起改，并更新 `RelayConfig.isTheme`、`Assets.md` 与本文档。
2. **未知主题回退**：Java 侧（`RelayConfig`/`app.js`）都回退 `neon`；`ThemeColors.background`/`isLight` 对未知值也按 neon/深色处理，不会崩。
3. **`isLight` 的图标标志**：仅对 frost/noir 设置 `LIGHT_*`；新增浅色主题必须同步更新 `isLight`，否则系统栏图标会是白色叠在浅色背景上。
4. **API 级别**：`setStatusBarColor`/`setNavigationBarColor` 自 API 21 可用；`SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR` 自 API 26/27?（Android O）；当前 `minSdk 29`，无兼容问题。`window.getDecorView().setSystemUiVisibility` 在 API 30+ 已废弃但 `minSdk 29` 仍可用；未迁移到 `WindowInsetsController`（与项目不使用 AndroidX 一致）。
5. **主题与 VPN**：切换主题只改 UI/系统栏，不影响 VPN、代理或规则（`RelayApp.setTheme` 只改 prefs）。
6. **与桌面原生 UI 区分**：桌面 Relay Air 只有 `light`/`dark` 两套（`RelayAirTheme`），Android 是四主题（neon/frost/noir/lilac）；不要把两套主题枚举混用。
