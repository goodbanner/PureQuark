<a id="top"></a>

<p align="center">
  <img src="docs/assets/purequark.svg" width="128" height="128" alt="PureQuark 图标">
</p>

<h1 align="center">PureQuark</h1>

<p align="center">
  <strong>让夸克更清爽，让下载、视频与网页浏览更顺手。</strong><br>
  基于现代 libxposed 的 Android 夸克增强模块。
</p>

<p align="center">
  <a href="#features">核心功能</a> •
  <a href="#extensions">浏览器扩展</a> •
  <a href="#subtitles">双语字幕</a> •
  <a href="#downloads">下载增强</a> •
  <a href="#quick-start">快速开始</a> •
  <a href="https://github.com/GoodJoe-2049/PureQuark/issues">问题反馈</a>
</p>

<p align="center">
  <a href="https://github.com/GoodJoe-2049/PureQuark/releases/latest"><img src="https://img.shields.io/github/v/release/GoodJoe-2049/PureQuark?style=flat-square&amp;label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC&amp;labelColor=334155&amp;color=3B82F6" height="20" alt="最新版本 — 下载 APK"></a>
  <a href="https://github.com/GoodJoe-2049/PureQuark/releases"><img src="https://img.shields.io/github/downloads/GoodJoe-2049/PureQuark/total?style=flat-square&amp;label=%E4%B8%8B%E8%BD%BD%E9%87%8F&amp;labelColor=334155&amp;color=0D9488" height="20" alt="版本附件总下载量"></a>
  <a href="https://github.com/GoodJoe-2049/PureQuark/commits/main/"><img src="https://img.shields.io/github/last-commit/GoodJoe-2049/PureQuark/main?style=flat-square&amp;label=%E6%9C%80%E8%BF%91%E6%8F%90%E4%BA%A4&amp;labelColor=334155&amp;color=8B5CF6" height="20" alt="主分支最近提交"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-16A34A?style=flat-square&amp;labelColor=334155&amp;logo=android&amp;logoColor=white" height="20" alt="Android 8.0 或更高版本">
  <img src="https://img.shields.io/badge/libxposed-API%20102-6366F1?style=flat-square&amp;labelColor=334155" height="20" alt="libxposed API 102">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-64748B?style=flat-square&amp;labelColor=334155" height="20" alt="arm64-v8a">
  <a href="LICENSE"><img src="https://img.shields.io/badge/%E8%AE%B8%E5%8F%AF%E8%AF%81-AGPL--3.0-0F766E?style=flat-square&amp;labelColor=334155" height="20" alt="AGPL-3.0 许可证"></a>
</p>

---

**PureQuark** 为 Android 版夸克提供弹窗屏蔽、外观模式锁定、外部下载器转交、内嵌双语字幕，以及实验性的浏览器扩展兼容能力。

启用模块后，打开 **夸克 → 设置 → PureQuark 模块设置**，即可管理模块功能。桌面上的 PureQuark 应用提供宿主设置入口和只读预览，实际配置在夸克内完成。

<a id="features"></a>

## ✨ 核心功能

| 功能 | 可以完成什么 |
| :--- | :--- |
| **弹窗屏蔽** | 按通用提示、运营推广、会员优惠和桌面引导分类，分别控制已适配的弹窗与推荐。 |
| **外观模式锁定** | 支持跟随系统、强制浅色和强制深色，阻止夸克覆盖所选模式。 |
| **下载增强** | 在原有下载流程中选择夸克下载、ABDM 或 Gopeed，转交文件地址及必要请求信息。 |
| **内嵌双语字幕** | 分别选择主字幕和副字幕，同时显示视频已有的两条内嵌文字字幕轨道。 |
| **视频选项** | 调整已适配的客户端画质选项限制，跳过播放前的引导等待。 |
| **伪装平板设备** | 修改宿主的平板设备判定，可能改变部分页面布局。 |
| **扩展程序管理（实验性）** | 导入本地 CRX／ZIP 扩展包，查看详情，管理启用状态、固定状态及网站访问权限。 |
| **扩展原版面板（实验性）** | 从快捷窗口或工具栏图标打开扩展自带的快捷面板，支持原有子菜单与动态内容。 |
| **用户脚本运行（实验性）** | 已打通篡改猴的原版控制台、脚本创建与安装，以及受支持脚本在授权网站上的执行流程。 |
| **设置管理** | 导出、导入和重置模块设置，提供“保存并重启”操作。 |
| **解析与诊断** | 后台定位宿主目标、缓存解析结果，查看解析状态，并导出详细日志。 |

依赖宿主内部实现的功能会先定位并校验目标。自动解析可以减少对固定混淆名称的依赖，但不代表所有夸克版本都已兼容。

<a id="extensions"></a>

## 🧩 浏览器扩展与用户脚本

扩展界面的布局与交互参考 Vivaldi，扩展本身的快捷面板和控制台使用扩展包提供的原版页面。

### 入口与管理

- 普通网页顶部提供**扩展程序**和**菜单**入口，两者进入同一套扩展管理流程。
- 扩展程序入口默认固定，允许取消固定；取消后仍可从右侧菜单进入。
- 管理页面以 **`quark://extensions/`** 在夸克标签页中打开，可以正常切换和返回。
- 支持导入本地 **CRX／ZIP** 包、搜索扩展、查看详情，以及启用、停用、移除和网站权限管理。
- 支持将扩展固定到顶部工具栏。点击扩展名称或已固定图标，打开同一个扩展快捷面板；右侧三点按钮用于管理操作。
- 未提供快捷面板的扩展按其工具栏操作处理，不会统一替换为篡改猴界面。

### 使用篡改猴

1. 准备可信来源的篡改猴测试版完整 **CRX 扩展包**。当前主要验证对象为 Chrome 商店版，扩展 ID 为 `gcalenpjmijncebpfijmoaglllgpjagf`。
2. 在夸克网页顶部打开扩展程序入口，进入**管理扩展**，开启**开发者模式**并导入扩展包。
3. 启用篡改猴，在详情页开启**允许运行用户脚本**，并按需要授予网站访问权限。
4. 从详情页的**打开原版管理控制台（验证）**入口进入篡改猴，创建、编辑或安装用户脚本。
5. 打开或重新加载目标网站。网页必须同时满足脚本匹配规则、扩展声明和你的授权设置。

已补齐相关导航与请求处理，在已验证的用户脚本链接上，可以进入篡改猴原版安装页面，完成安装及重新安装识别。普通 GitHub 文件查看页仍可能显示代码；是否触发安装取决于实际链接与扩展的识别规则。

### 当前兼容范围

**这是一套仍在完善的扩展兼容层，不是完整的 Chrome 扩展运行时。** 已打通篡改猴的部分核心流程，不代表所有扩展、所有用户脚本或全部浏览器 API 均可用。

- 当前主要支持部分 **Manifest V3** 扩展；可以读取 Manifest V2 包的信息，不代表能够运行它。
- 已实现部分消息传递、存储、标签页操作、工具栏操作和受权限约束的网络请求能力，具体行为仍需结合扩展验证。
- 后台采用兼容会话，并非 Chromium 原生的完整扩展 Service Worker 环境；暂不支持模块类型后台。
- 当前用户脚本执行主要覆盖顶层网页，并存在单扩展隔离环境限制；多扩展、子框架等场景仍需继续完善。
- **扩展商店直接安装、扩展自动更新、加载已解包扩展及扩展打包尚未实现。** 页面中出现相关入口，不代表对应能力已可用。
- 当前本地导入流程不提供完整的 CRX 签名认证，请自行确认扩展包来源。

<a id="subtitles"></a>

## 🎬 内嵌双语字幕

在 **模块设置 → 拓展功能 → 双语字幕** 中开启功能，点击**保存并重启**。该功能默认关闭。

1. 打开含至少两条可用内嵌文字字幕轨道的视频。
2. 打开播放器字幕设置，在**内嵌字幕**标题右侧开启**双语字幕**。
3. 分别点击**主字幕**和**副字幕**，选择需要的语言。

语言选择复用夸克原有组件，选择面板打开后直接显示全部轨道。两条字幕共用夸克原有的字号、颜色等样式设置，并包含拖动进度后的副字幕恢复处理。

双语字幕可以随当前视频持续使用，**没有两分钟使用限制**。它显示视频中已有的两条字幕，不负责翻译或自动生成字幕。

主字幕需要文字轨道，副字幕目前支持 **SubRip** 和 **mov_text**。标注为 **forced** 的轨道通常只包含少量特定对白或画面文字，选中后长时间没有内容不一定是故障。

<a id="downloads"></a>

## 📥 下载增强

在 **模块设置 → 拓展功能 → 下载增强** 中开启，保存并重启夸克。预先安装需要使用的外部下载器。

勾选网盘文件后，点击夸克原有的**下载**按钮，即可选择：

| 下载方式 | 行为 |
| :--- | :--- |
| **夸克下载** | 继续宿主原有下载流程。 |
| **ABDM 下载** | 将任务转交 ABDM，在下载器中确认。 |
| **Gopeed 下载** | 打开 Gopeed 的任务创建界面，无需另行启动接口服务。 |

模块负责转交任务，多线程与实际下载由所选下载器完成。目前不支持直接转交文件夹，一次最多转交 **100 个文件**；请求头不同或任务信息过大时需要分批处理。服务端限速、地址有效期及下载权限仍由对应服务决定。

<a id="appearance"></a>

## 🎨 弹窗、外观与视频选项

- **弹窗屏蔽**：开启总开关后，在分类列表中选择要屏蔽的项目，包括网盘备份引导、活动海报、会员优惠和桌面组件引导等。只处理已适配规则，不是全网页广告过滤器。
- **外观模式锁定**：开启后选择跟随系统、浅色或深色模式。
- **伪装平板设备**：改变部分宿主设备判定，实际布局取决于夸克当前版本。
- **解锁视频画质**：调整客户端已适配的播放选项限制；不会生成片源不存在的画质，也不能保证绕过服务端权限检查。
- **跳过播放等待**：跳过已适配的播放前引导等待。

模块设置会自动保存，按页面提示点击**保存并重启**应用修改。

<a id="quick-start"></a>

## 🚀 快速开始

### 环境要求

| 项目 | 要求 |
| :--- | :--- |
| Android | **Android 8.0 / API 26** 或更高版本，同时满足框架与夸克自身的要求。 |
| 架构 | **`arm64-v8a`**。 |
| 独立模块框架 | 核心支持现代 **libxposed API 102** 的 LSPosed 或兼容框架。 |
| 目标应用 | Android 版夸克：**`com.quark.browser`**。 |
| 当前主要验证版本 | 夸克 **10.23.5.1210**。其他版本的解析与功能可用情况需要分别验证。 |
| 可选软件 | 使用下载增强时安装 ABDM 或 Gopeed；使用扩展功能时准备对应扩展包。 |

### 版本下载

本 fork 的适配与变更记录见 [CHANGELOG.md](CHANGELOG.md)。

[GitHub Releases](https://github.com/GoodJoe-2049/PureQuark/releases/latest) 提供安装包与更新说明。**1.2.1** 版本包含：

| 文件 | 用途 |
| :--- | :--- |
| `PureQuark-v1.2.1-arm64-v8a.apk` | 独立模块，通过支持的 Xposed 框架启用。 |
| `Quark_10.22.5.1200-npatched.apk` | 经 NPatch 修补的夸克安装包，按对应版本发布说明使用。 |

### 通过框架安装

1. 下载并安装 **PureQuark 独立模块 APK**。
2. 在框架管理器中启用 **PureQuark**，作用域勾选**夸克**。
3. 在 Android 设置中**强行停止夸克，再重新打开**，让框架加载模块。
4. 进入夸克设置页顶部的 **PureQuark 模块设置**。
5. 首次启动等待后台解析完成，按需开启功能，然后点击**保存并重启**。

### 使用 NPatch 集成模式

可以使用发布页提供的修补包，也可以自行将模块集成到兼容的夸克安装包中。修补方式与签名处理请以对应发布说明及 NPatch 文档为准。

**更新独立模块 APK 不会更新已经嵌入夸克的集成模块。** 集成模式升级时，需要使用包含新版模块的修补包，或重新集成并修补。不同签名的安装包可能无法直接覆盖安装，操作前请备份需要保留的数据。

<a id="diagnostics"></a>

## 🔎 解析、日志与设置备份

模块通过 DexKit 在后台解析已适配功能的宿主目标，启动时优先读取并校验缓存，减少主线程阻塞和重复扫描。解析独立于功能开关进行，可以在 **模块设置 → 调试 → DexKit 解析** 中查看各项状态或手动全量解析。

遇到问题时：

1. 开启**输出详细日志**，按需要保存并重启夸克。
2. 重新操作一次，复现问题。
3. 在**管理日志**中导出日志，并记录复现步骤和时间。
4. 通过 [Issues](https://github.com/GoodJoe-2049/PureQuark/issues) 提交相关信息。

**管理模块设置**支持导出和导入功能配置。该备份不包含完整夸克数据、已导入扩展包或篡改猴脚本存储，不能替代应用数据及脚本备份。

<a id="faq"></a>

## 💬 常见问题

<details>
<summary><strong>为什么桌面上的模块界面不能修改设置？</strong></summary>

桌面应用中的预览是只读的，不表示模块已加载。请在夸克内打开 **PureQuark 模块设置**；桌面应用也提供打开宿主设置的入口。

</details>

<details>
<summary><strong>为什么看不到模块入口，或功能没有生效？</strong></summary>

先确认框架支持 API 102、模块已经启用且作用域勾选夸克，然后强行停止并重新打开夸克。使用 NPatch 集成模式时，确认当前安装包实际包含新版模块。

入口已出现但某项功能不可用时，查看 DexKit 解析状态。宿主更新、原生库变化或匹配失败可能需要重新解析或适配；无需首先清空夸克数据。

</details>

<details>
<summary><strong>有扩展管理页面，就代表可以运行所有 Chrome 扩展吗？</strong></summary>

不是。管理界面、扩展包保存和扩展运行是不同能力。当前已验证篡改猴的部分核心流程，其他扩展是否可用取决于所需 API、后台类型及页面执行方式。商店直接安装和自动更新也尚未完成。

</details>

<details>
<summary><strong>篡改猴已启用，为什么脚本没有执行？</strong></summary>

检查开发者模式、篡改猴启用状态、**允许运行用户脚本**和网站授权；再确认脚本自身已启用，且匹配当前网址。修改后重新加载目标网页。如果仍无效，请提供脚本链接、网址、扩展版本和复现日志。

</details>

<details>
<summary><strong>双语字幕会自动翻译吗？还存在两分钟限制吗？</strong></summary>

不会自动翻译。它同时显示视频中已有的主、副字幕轨道，需要视频提供相应字幕。两分钟验证限制已经移除；副字幕目前支持 SubRip 和 mov_text。

</details>

<details>
<summary><strong>下载增强可以直接下载整个文件夹或突破限速吗？</strong></summary>

目前需要展开文件夹后选择文件，一次最多转交 100 个文件。模块不提供独立下载引擎；实际速度与服务端、网络和外部下载器有关。

</details>

<details>
<summary><strong>清除夸克数据会影响模块配置和脚本吗？</strong></summary>

会。模块实际配置、扩展包及扩展存储位于夸克宿主的数据范围内。清除应用数据或不保留数据卸载前，请分别备份模块设置和需要保留的用户脚本；设置导出不包含脚本。

</details>

<a id="build"></a>

## 🛠️ 从源码构建

```bash
git clone https://github.com/GoodJoe-2049/PureQuark.git
cd PureQuark
```

在 Android Studio 中打开项目并同步 Gradle，使用仓库自带的 Gradle Wrapper。当前配置使用 **Android SDK 37.1**、**NDK 30.0.16248370**、**CMake 3.22.1** 和 **JDK 25 Gradle Daemon 工具链**；Java 源码与目标编译级别为 **11**。具体版本以构建配置及 `gradle/libs.versions.toml` 为准。

<details>
<summary><strong>构建命令与 APK 输出</strong></summary>

Windows / PowerShell：

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:assembleRelease
```

Linux / macOS：

```bash
chmod +x gradlew
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

产物分别位于 `app/build/outputs/apk/debug/` 和 `app/build/outputs/apk/release/`。Release 文件名遵循 `PureQuark-v<versionName>-<ABI>.apk`，例如 `PureQuark-v1.2.1-arm64-v8a.apk`。

Release 构建启用优化，请保留项目中的混淆与保留规则。未签名的 Release APK 需要签名后才能安装，也可通过 Android Studio 生成签名 APK。

</details>

<a id="contributing"></a>

## 🤝 反馈与贡献

欢迎通过 [Issues](https://github.com/GoodJoe-2049/PureQuark/issues) 报告问题或提出建议，通过 [Pull Requests](https://github.com/GoodJoe-2049/PureQuark/pulls) 贡献改进。

反馈时请提供：

- 设备型号、Android 版本、框架名称与版本。
- PureQuark 版本、夸克版本，以及使用独立模块还是 NPatch 集成模式。
- 复现步骤、预期结果、实际表现和导出的相关日志。
- 涉及扩展时，补充扩展来源、ID、版本、脚本链接和目标网址；涉及字幕时，补充字幕轨道格式。

公开分享前请检查日志、链接和截图中的账号、Cookie、令牌及临时下载凭据，不要提交未脱敏的扩展存储或完整宿主私有数据。

## 🙏 致谢

感谢以下项目提供的 API、实现思路和验证参考：

- [libxposed API](https://github.com/libxposed/api) — 现代 Xposed 模块 API。
- [PureDuPan](https://github.com/xiyunmn/PureDuPan) — 功能组织、分类设置及 DexKit 解析流程参考。
- [ChromeXt_all](https://github.com/YJ-Lazy/ChromeXt_all) — UC／U4 内核及夸克用户脚本注入思路参考。
- [LinkSwift](https://github.com/hmjz100/LinkSwift) — 用户脚本安装、运行及兼容性验证参考。
- [Chromium](https://github.com/chromium/chromium) — 浏览器扩展 API、生命周期、安装和更新机制参考。
- [DexKit](https://github.com/LuckyPray/DexKit) — 宿主 DEX 分析与目标定位。

## 📄 开源协议

PureQuark 采用 **[GNU Affero General Public License v3.0（AGPL-3.0）](LICENSE)**。第三方代码、依赖和资源分别遵循其原始许可证。

本项目由社区独立开发，与夸克、其运营方及上述参考项目无官方隶属关系。

---

<p align="center">
  <a href="https://github.com/GoodJoe-2049/PureQuark/releases">版本下载</a> •
  <a href="https://github.com/GoodJoe-2049/PureQuark/issues">问题反馈</a> •
  <a href="https://github.com/GoodJoe-2049/PureQuark/pulls">参与贡献</a> •
  <a href="#top">返回顶部 ↑</a>
</p>
