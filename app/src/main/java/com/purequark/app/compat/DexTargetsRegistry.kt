package com.purequark.app.compat

import com.purequark.app.feature.theme.ThemeTargets
import com.purequark.app.feature.video.VideoFeature
import com.purequark.app.feature.video.subtitle.SubtitleFeature
import com.purequark.app.hook.ModuleMain
import com.purequark.app.feature.browser.host.BrowserHostLocator
import com.purequark.app.feature.browser.internal.BrowserInternalTargets

/** Scan availability is independent of user feature switches; resolvers install no hooks. */
internal object DexTargetsRegistry {
    data class Target(val id: String, val feature: String, val target: String,
                      val resolve: (DexLocator, ClassLoader, ModuleMain) -> Unit)

    val targets = listOf(
        Target("browser.host", "浏览器扩展入口", "网页窗口、顶栏与内部标签路由") { dex, loader, _ ->
            BrowserHostLocator.resolve(dex, loader)
            BrowserInternalTargets.resolve(dex, loader)
        },
        Target("theme", "外观模式锁定", "主题设置读写方法") { dex, _, _ -> ThemeTargets.resolve(dex) },
        Target("tablet", "伪装平板设备", "设备判定、账号参数与字幕字号保护") { dex, _, _ ->
            val tablet = TabletTargets.resolve(dex)
            SubtitleSizeTargets.resolve(dex, tablet.contextual)
        },
        Target("popup.cms", "弹窗屏蔽", "网盘 CMS 数据读取") { dex, _, _ -> CmsTargets.resolve(dex) },
        Target("download", "下载增强", "下载请求、记录构造与链接初始化") { dex, _, _ -> DownloadTargets.resolve(dex) },
        Target("video.options", "解锁视频画质", "画质、音效、滤镜与标签") { _, loader, module ->
            VideoFeature(module, loader).resolveForScan(false)
        },
        Target("video.guide", "跳过播放等待", "播放引导等待") { dex, _, _ -> VideoGuideTargets.resolve(dex) },
        Target("video.diagnostics", "视频播放诊断", "选择、请求与播放器回调") { _, loader, module ->
            VideoFeature(module, loader).resolveForScan(true)
        },
        Target("video.subtitle", "内嵌双语字幕", "播放器、渲染回调与原生字幕面板") { dex, loader, _ ->
            SubtitleFeature.resolve(dex, loader)
        },
    )
}


