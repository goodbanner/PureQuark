package com.purequark.app.feature.popup

import com.purequark.app.feature.popup.PopupAotPatch.Change
import com.purequark.app.feature.popup.PopupAotPatch.Guard
import com.purequark.app.feature.popup.PopupAotPatch.RulePatch

/**
 * Inspected Quark 10.22.5.1200 arm64 libapp.so, SHA-256 28ca05df...9fccd.
 * Addresses below are both virtual addresses and ELF file offsets.
 * No common Dialog, Navigator, transport queue or permission component is patched.
 */
internal object MarketingPopupPatch {
    private const val DART_FALSE = 0x9100c2c0.toInt() // ADD x0, x22, #0x30
    private const val NOP = 0xd503201f.toInt()

    val patches = listOf(
        // Homepage activity candidates are now filtered by PopupCmsFilter, allowing
        // independent 88vip/videostudy switches without a broad AOT branch overriding them.
        // Only the automatic showHomeDialog call/await is replaced with false.
        // The original showFreezeVipBenefitAlertFirst remains callable elsewhere,
        // including the separate HomeTabPageState callback at 0xbeb3f8.
        // Its CMS key is cms_quark_88vip_verify_modal; no benefit is redeemed here.
        RulePatch(
            PopupRules.Rule.DRIVE_HOME_88VIP,
            listOf(
                Guard(0x16d244c, 0xf90001ed.toInt()),
                Guard(0x16d2450, 0xf9405b64.toInt()),
                Guard(0x16d245c, 0xaa0003ea.toInt()),
                Guard(0x16d2468, 0x940018f2.toInt()), // updateIsShow(false)
            ),
            listOf(
                Change(0x16d2454, 0x97d463ee.toInt(), DART_FALSE),
                Change(0x16d2458, 0x97c9566b.toInt(), NOP),
            ),
        ),
        // camera_assets/pages/home/home_page/utils.dart:
        // ActivityUtils.showCouponPopupIfNeeded, called by _showActivityPopup.
        // Complete its Future<void> after InitAsync, using the original no-show
        // exit. Preserve showPayErrorPopupIfNeeded and all manual payment flows.
        // The inner path fetches coupons/products and emits scanking_coupon_show.
        RulePatch(
            PopupRules.Rule.SCAN_COUPON,
            listOf(
                Guard(0x2907758, 0x9780821d.toInt()),
                Guard(0x2907770, 0x940014ec.toInt()),
                Guard(0x2907780, 0xaa1603e0.toInt()),
                Guard(0x2907784, 0x975ef7dc.toInt()),
            ),
            listOf(Change(0x290775c, 0x94001ac3.toInt(), 0x14000009)),
        ),
        // Only showHomeDialog's desktop-guide call/await becomes false.
        // The separate AddToDesktopAuthorizationDialog and actual widget APIs stay intact.
        RulePatch(
            PopupRules.Rule.STORY_WIDGET_GUIDE,
            listOf(
                Guard(0x16d26f0, 0xf90001ed.toInt()),
                Guard(0x16d26fc, 0xaa0003ea.toInt()),
                Guard(0x16d2708, 0x9400184a.toInt()), // updateIsShow(false)
            ),
            listOf(
                Change(0x16d26f4, 0x94000ed7.toInt(), DART_FALSE),
                Change(0x16d26f8, 0x97c955c3.toInt(), NOP),
            ),
        ),
        // auto_backup_sheet_manager.dart: checkShouldShowBackupGuide (0x1430f8c).
        // The original home-scene comparison at 0x1430fe8/0x1430fec remains intact.
        // Non-home calls jump to 0x1431008. Home calls still await the permission-pause
        // check. A non-null result keeps its original true/result path at 0x14310a8;
        // otherwise complete BackupGuideCheckShowResult(false) before any show counters.
        RulePatch(
            PopupRules.Rule.DRIVE_HOME_BACKUP,
            listOf(
                Guard(0x1430fe4, 0xb94e2929.toInt()), // pool[207811]: BackupGuidePopScene.home
                Guard(0x1430fec, 0x540000e1), // non-home -> original path
                Guard(0x1430ff0, 0x94000073.toInt()), // BackupPermissionPauseGuide.checkShouldShow
                Guard(0x1430ff8, 0xaa0003ea.toInt()), // preserve result in x10
                Guard(0x1431098, 0x94000046.toInt()),
                Guard(0x143109c, 0x1100c2c8), // false
                Guard(0x14310a4, 0x97b25194.toInt()), // async completion
                Guard(0x14310b4, 0xb800f00a.toInt()), // permission result from x10
            ),
            listOf(
                Change(0x1430ffc, 0xaa0a03e8.toInt(), 0x6b16015f), // CMP w10, null
                Change(0x1431000, 0x6b16015f, 0x54000541), // B.NE permission result
                Change(0x1431004, 0x54000521, 0x14000025), // B false result
            ),
        ),
        // showBackupAlbumGuide: complete the original false path immediately after
        // InitAsync. Keep AlbumDialogExtension's subsequent privacy/album checks and
        // all user-initiated backup APIs. No shown/first-visit flag is written.
        RulePatch(
            PopupRules.Rule.DRIVE_ALBUM_BACKUP,
            listOf(
                Guard(0x14216b8, 0x97d41a45.toInt()),
                Guard(0x14216fc, DART_FALSE),
                Guard(0x1421700, 0x97b28ffd.toInt()),
            ),
            listOf(Change(0x14216bc, 0xf9402f78.toInt(), 0x14000010)),
        ),
    )
}
