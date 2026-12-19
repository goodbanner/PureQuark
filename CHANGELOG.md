# 变更记录（Fork）

本文件记录本 fork 相对上游的适配改动，便于下一次夸克升级时快速对照。上游原有功能与发布说明仍以 [`README.md`](README.md) 为准。

## 2026-12-19 — 夸克 10.23.5.1210 兼容

用户反馈夸克 10.23.5.1210 启动黑屏、视频选项失效；修复后用户实测反馈「验证过没问题」。当前模块版本仍为 `1.2.2`（versionCode `14`）。

### 1. 启动黑屏：后台解析 UC core

- **根因**：`ModuleMain → HostStartup → NativeFeatureRuntime → BrowserFeature → BrowserStoreHost.register()` 在 `Application.onCreate` 主线程同步调用 `Sdk2CoreHost.impl()`。夸克 10.23.5 的 UC core 构造函数会等待 `Application.onCreate` 之后才到达的信号，主线程因此永久阻塞，系统报 `OplusWmBlackDetector uiTimeout` / Launch timeout，表现为黑屏。
- **修复**：`app/src/main/java/com/purequark/app/feature/browser/store/BrowserStoreHost.kt` 将 `Sdk2CoreHost.impl()` 移到私有 daemon 线程（延迟 1500ms）解析，core 就绪后再把脚本注册 post 回主线程；`close()` 对尚未就绪的 core 安全跳过。commit `a4f8109`。
- **CI**：新增 `.github/workflows/build.yml`（JDK 21 + Gradle + `assembleRelease` + artifact 上传）；修复 `gradlew` 可执行位，commit `681eaf7`。

### 2. 视频功能：适配新版混淆名与 baseline

- **现象**：`DexLocator` 的固定映射仍指向 10.22.5.1200，10.23.5 上视频画质/音效/角标相关 hook 解析失败。
- **baseline**：`app/src/main/java/com/purequark/app/compat/DexLocator.kt` 中将 `baseline` 从 `10.22.5.1200` 改为 `10.23.5.1210`。`baseline=true` 时 `pinned()` 用反射校验固定映射，不影响其他功能路径。
- **映射调整**（按字节码语义核对，不是只按位置照搬）：
  - `ItemSwitchResolutionMiddlewareAction` 画质预检：`h` → `i`（`preResolutionChangeCheck`；旧的 `h` 现在是 `handleSmoothSwitchResolution`）。
  - `ItemSwitchAudioMiddlewareAction` 音效预检：`c` → `e`（`preAudioEffectCheck`，且新增了 `Store` receiver 参数）。
  - ResolutionTrial 类：`mw2.b` → `iy2.b`（`a/b/c/d` 方法签名一致，调用链 `ExtendPanelHelper$b.b` 已核对）。
  - 续体类型：`kotlin.coroutines.e` → `kotlin.coroutines.Continuation`（新版 `e` 已变成 `ContinuationInterceptor`，真正的续体接口是 `Continuation`）。
  - `VideoOptionsHook.kt` 中的上述 owner/name/参数类型和 `VideoPlaybackDiagnostics.kt` 中的续体类型同步更新。
- **静态核对**：用新版 APK 的 DEX 重建 androguard 索引后，检查 31/31 个反射目标全部命中；诊断依赖的字段 `ExtendPanelHelper$b.b`、`stylefilter.k.b`、`MediaPlayerItemLayout.F`、`MediaPlayerItemLayout$initVideoViewListener$1.a`、`Resolution.accessAble` 均存在。
- **运行时验证**：用户在夸克 10.23.5.1210 上安装并实测，反馈验证通过。
- **产物**：CI run `50528451186`（commit `907a749`）成功；未签名 `arm64-v8a` APK，SHA256 `84815c9914dd870cd4c18e20e2092434598d92f270a6cd74a80d734c046216f6`。
- **遗留**：`PopupRules.SUPPORTED_VERSION` 常量仍为 `10.22.5.1200`；当前没有其他代码引用它，不影响功能，下次顺手同步即可。

### 下次适配夸克新版本时

1. 从新版夸克 APK 解出全部 `classes*.dex`，用 androguard（或其他 DEX 工具）建立 `类 → 方法名/描述符` 索引；新版通常需要重新查混淆名。
2. 核对 `DexLocator.kt` 的 `baseline` 版本号，以及 `feature/video/` 下每个 `pinned()` / `hooks.method()` / `hooks.type()` 使用的 owner、方法名、参数类型是否仍存在且语义一致。
3. 特别注意 suspend 方法的 `Continuation` 参数类型、顶层/实例方法可能多出的 receiver 参数、以及同名方法被挪到别的类的情况——要以调用链和字节码行为为准。
4. 更新映射后走 GitHub Actions 构建，下载 artifact，确认新 DEX 里能搜到新 baseline 字符串与目标类名，再做设备安装验证。
5. 新版可能同时引入新的启动期阻塞点；如再遇启动黑屏，优先抓主线程堆栈，参照本次思路排查模块是否在主线程提前调用了宿主 SDK。

## 相关文件

- 启动修复：`app/src/main/java/com/purequark/app/feature/browser/store/BrowserStoreHost.kt`
- 目标定位：`app/src/main/java/com/purequark/app/compat/DexLocator.kt`
- 视频钩子：`app/src/main/java/com/purequark/app/feature/video/VideoOptionsHook.kt`
- 诊断：`app/src/main/java/com/purequark/app/feature/video/diagnostics/VideoPlaybackDiagnostics.kt`
- 构建：`.github/workflows/build.yml`
