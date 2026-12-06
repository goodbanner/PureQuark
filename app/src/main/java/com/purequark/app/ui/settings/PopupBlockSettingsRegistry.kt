package com.purequark.app.ui.settings

import com.purequark.app.feature.popup.PopupRules

/** PureDuPan's category order and per-popup rows; only implemented rules are listed. */
internal object PopupBlockSettingsRegistry {
    enum class Section(val title: String) {
        GENERAL("通用提示"),
        MARKETING("运营推广"),
        MEMBERSHIP("会员优惠"),
        DESKTOP("桌面引导"),
    }

    data class Spec(
        val rule: PopupRules.Rule,
        val section: Section,
        val title: String,
        val description: String,
    )

    val specs = listOf(
        Spec(PopupRules.Rule.DRIVE_DEVICE_LIMIT, Section.GENERAL,
            "网盘设备上限提示", "屏蔽“该账号登录设备已达上限”弹窗。"),
        Spec(PopupRules.Rule.DRIVE_HOME_BACKUP, Section.GENERAL,
            "网盘首页备份引导", "屏蔽进入网盘首页时的自动备份推荐"),
        Spec(PopupRules.Rule.DRIVE_ALBUM_BACKUP, Section.GENERAL,
            "相册备份引导", "屏蔽相册内的欢迎备份弹窗"),
        Spec(PopupRules.Rule.DRIVE_HOME_ACTIVITY, Section.MARKETING,
            "网盘其他活动海报", "屏蔽网盘首页其余活动海报"),
        Spec(PopupRules.Rule.DRIVE_HOME_STUDY, Section.MARKETING,
            "学习福利推荐", "屏蔽网盘首页的学习专属福利弹窗"),
        Spec(PopupRules.Rule.DRIVE_HOME_OFFER, Section.MEMBERSHIP,
            "网盘首页商品推荐", "屏蔽网盘首页的动态价格商品推荐"),
        Spec(PopupRules.Rule.DRIVE_HOME_UPGRADE, Section.MEMBERSHIP,
            "首页 88VIP 升级推荐", "屏蔽网盘首页的 88VIP 升级 SVIP 海报"),
        Spec(PopupRules.Rule.DRIVE_HOME_88VIP, Section.MEMBERSHIP,
            "网盘 88VIP 权益推荐", "屏蔽网盘首页自动弹出的 88VIP 权益领取引导"),
        Spec(PopupRules.Rule.MEMBER_UPGRADE, Section.MEMBERSHIP,
            "会员中心升级福利", "屏蔽会员中心的 SVIP 升级福利弹窗"),
        Spec(PopupRules.Rule.MEMBER_RETURN_GIFT, Section.MEMBERSHIP,
            "老用户回归礼", "屏蔽会员中心的回归立减券推荐"),
        Spec(PopupRules.Rule.MEMBER_COUPON_RETAIN, Section.MEMBERSHIP,
            "红包失效挽留", "屏蔽会员中心的红包即将失效弹窗"),
        Spec(PopupRules.Rule.SCAN_COUPON, Section.MEMBERSHIP,
            "扫描王优惠券推荐", "屏蔽扫描王页面的优惠券推荐"),
        Spec(PopupRules.Rule.STORY_WIDGET_GUIDE, Section.DESKTOP,
            "相册故事桌面组件引导", "屏蔽网盘首页添加相册故事桌面组件的引导"),
    )
}
