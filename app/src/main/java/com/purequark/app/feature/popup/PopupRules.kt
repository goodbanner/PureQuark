package com.purequark.app.feature.popup

/** Stable preference keys; presentation and version-specific patches live separately. */
internal object PopupRules {
    const val SUPPORTED_VERSION = "10.22.5.1200"

    enum class Backend { AOT, CMS, WEB }

    enum class Rule(val key: String, val backend: Backend = Backend.AOT) {
        DRIVE_DEVICE_LIMIT("content.popup.drive_device_limit"),
        DRIVE_HOME_ACTIVITY("content.popup.drive_home_activity", Backend.CMS),
        DRIVE_HOME_OFFER("content.popup.drive_home_offer", Backend.CMS),
        DRIVE_HOME_UPGRADE("content.popup.drive_home_upgrade", Backend.CMS),
        DRIVE_HOME_STUDY("content.popup.drive_home_study", Backend.CMS),
        DRIVE_HOME_88VIP("content.popup.drive_home_88vip"),
        DRIVE_HOME_BACKUP("content.popup.drive_home_backup"),
        DRIVE_ALBUM_BACKUP("content.popup.drive_album_backup"),
        MEMBER_UPGRADE("content.popup.member_upgrade", Backend.WEB),
        MEMBER_RETURN_GIFT("content.popup.member_return_gift", Backend.WEB),
        MEMBER_COUPON_RETAIN("content.popup.member_coupon_retain", Backend.WEB),
        SCAN_COUPON("content.popup.scan_coupon"),
        STORY_WIDGET_GUIDE("content.popup.story_widget_guide"),
    }

    val keys: Set<String> = Rule.entries.mapTo(linkedSetOf()) { it.key }
}
