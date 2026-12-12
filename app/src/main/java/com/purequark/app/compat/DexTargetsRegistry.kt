package com.purequark.app.compat

import android.content.Context
import com.purequark.app.feature.theme.ThemeTargets
import com.purequark.app.feature.video.VideoFeature
import com.purequark.app.hook.ModuleMain
import com.purequark.app.config.ModuleSettings
import com.purequark.app.feature.popup.PopupRules

internal object DexTargetsRegistry {
    data class Target(val id: String, val feature: String, val target: String,
                      val enabled: (ModuleSettings.Snapshot) -> Boolean,
                      val resolve: (DexLocator, Context, ClassLoader, ModuleMain) -> Unit)
    val targets = listOf(
        Target("theme", "外观模式锁定", "主题设置读写方法", { it.themeLocking }) { dex, _, _, _ -> ThemeTargets.resolve(dex) },
        Target("tablet", "伪装平板设备", "平板判定和账号设备参数", { it.tabletIdentity }) { dex, _, _, _ -> TabletTargets.resolve(dex) },
        Target("popup.cms", "弹窗屏蔽", "网盘 CMS 数据读取", { settings ->
            PopupRules.Rule.entries.any { it.backend == PopupRules.Backend.CMS && settings.blocks(it) }
        }) { dex, _, _, _ -> CmsTargets.resolve(dex) },
        Target("download", "下载增强", "下载请求、记录构造与链接初始化", { it.downloadEnhance }) { dex, _, _, _ -> DownloadTargets.resolve(dex) },
        Target("video.options", "解锁视频画质", "画质、音效、滤镜与标签", { it.videoOptions }) { _, _, loader, module ->
            VideoFeature(module,loader).resolveForScan(false)
        },
        Target("video.guide", "跳过播放等待", "播放引导等待", { it.skipVideoGuide }) { dex, _, _, _ -> VideoGuideTargets.resolve(dex) },
        Target("video.diagnostics", "视频播放诊断", "选择、请求与播放器回调", { it.detailedLogging }) { _, _, loader, module ->
            VideoFeature(module,loader).resolveForScan(true)
        },
    )
}
