package com.purequark.app.feature.popup

import com.purequark.app.compat.aot.AotPlan
import com.purequark.app.compat.aot.Arm64
import com.purequark.app.compat.aot.DartSnapshot

internal object MarketingPopupPatch {
    fun locate(s: DartSnapshot, rule: PopupRules.Rule): AotPlan.Group = when (rule) {
        PopupRules.Rule.DRIVE_HOME_88VIP -> vip(s)
        PopupRules.Rule.SCAN_COUPON -> scan(s)
        PopupRules.Rule.DRIVE_HOME_BACKUP -> homeBackup(s)
        PopupRules.Rule.DRIVE_ALBUM_BACKUP -> albumBackup(s)
        PopupRules.Rule.STORY_WIDGET_GUIDE -> story(s)
        else -> error("Not a Dart marketing popup")
    }
    private const val HOME_SOURCE = "package:clouddrive/clouddrive/pages/page_home/dialog/home_dialog_extension.dart"
    private const val BACKUP_SOURCE = "package:clouddrive/clouddrive/pages/page_home/dialog/auto_backup_sheet_manager.dart"
    private fun home(s: DartSnapshot) = s.find("", "HomeDialogExtension|showHomeDialog", source = HOME_SOURCE)
    private fun tracer(s: DartSnapshot, pc: Int) {
        s.expect(pc + 8, 0xaa0003ea.toInt())
        check(s.word(pc + 4) ushr 26 == 0x25)
        check(s.branch(pc + 20) == s.find("HomeDialogTracerModel", "updateIsShow").entry)
    }
    private fun vip(s: DartSnapshot): AotPlan.Group {
        val home = home(s)
        val target = s.find("", "HomeDialogExtension|showFreezeVipBenefitAlertFirst", source = HOME_SOURCE)
        val call = s.call(home, target); tracer(s,call.pc)
        // Only automatic dispatch is replaced; the separate manual callable remains intact.
        return PopupAotPatch.rule(s, PopupRules.Rule.DRIVE_HOME_88VIP, listOf(home,target),
            listOf(call.pc to Arm64.FALSE, call.pc + 4 to Arm64.NOP))
    }
    private fun scan(s: DartSnapshot): AotPlan.Group {
        val f = s.find("ActivityUtils", "showCouponPopupIfNeeded", source = "package:camera_assets/pages/home/home_page/utils.dart")
        val check = s.call(f,s.find("ActivityUtils","isShowCouponPopup"))
        val counter = s.call(f,s.find("ActivityUtils","_addCouponShowTimes"))
        val show = s.call(f,s.find("ActivityUtils","_showCouponPopupInner"))
        val exit = (f.entry until s.end(f.entry) - 4 step 4).single {
            s.word(it) == 0xaa1603e0.toInt() && s.word(it + 4) ushr 26 == 0x25
        }
        check(check.pc < counter.pc && counter.pc < show.pc && show.pc < exit)
        check(s.calls(f).first().pc == check.pc - 4 && s.word(check.pc + 4) ushr 26 == 0x25)
        return PopupAotPatch.rule(s,PopupRules.Rule.SCAN_COUPON,listOf(f),
            listOf(check.pc to Arm64.branch(check.pc,exit)))
    }
    private fun albumBackup(s: DartSnapshot): AotPlan.Group {
        val f = s.find("BackupGuideSheetManager","showBackupAlbumGuide",source=BACKUP_SOURCE)
        val init = s.calls(f).first()
        val space = s.call(f,s.find("BackupGuideSheetManager","isSpaceOverflowed"))
        val exit = space.pc + 8
        s.expect(exit,Arm64.FALSE); check(s.word(exit+4) ushr 26 == 0x25)
        check(exit < s.call(f,s.find("BackupGuideCommonVersionControl","increaseShowNum")).pc)
        check(exit < s.call(f,s.find("BackupGuideSheetManager","recordShowTimeAtThisScene")).pc)
        check(init.pc+4 < space.pc)
        return PopupAotPatch.rule(s,PopupRules.Rule.DRIVE_ALBUM_BACKUP,listOf(f),
            listOf(init.pc+4 to Arm64.branch(init.pc+4,exit)))
    }
    private fun homeBackup(s: DartSnapshot): AotPlan.Group {
        val f = s.find("BackupGuideSheetManager","checkShouldShowBackupGuide",source=BACKUP_SOURCE)
        val permission = s.call(f,s.find("BackupPermissionPauseGuide","checkShouldShow"))
        val scene = s.loads(f).single { it.pc < permission.pc && s.hasStringReference(it.ref,"home") }
        s.expect(scene.pc+4,0x6b09011f)
        check(s.conditional(scene.pc+8,1) == permission.pc+24)
        s.expect(permission.pc+8,0xaa0003ea.toInt())
        s.expect(permission.pc+12,0xaa0a03e8.toInt())
        s.expect(permission.pc+16,0x6b16015f)
        val permissionResult = s.conditional(permission.pc+20,1)
        s.expect(permissionResult+4,0x910082c8.toInt())
        s.expect(permissionResult+8,0xb8007008.toInt())
        s.expect(permissionResult+12,0xb800f00a.toInt())
        val switch = s.call(f,s.find("BackupManager","isBackupSwitch"))
        val branch = s.word(switch.pc+8)
        s.expect(switch.pc+8,0x37000000,0xff00001f.toInt())
        val exit = switch.pc+8 + (((branch ushr 5 and 0x3fff) shl 18) shr 18)*4
        s.expect(exit+4,0x1100c2c8); s.expect(exit+8,0xb8007008.toInt())
        check(s.branch(exit+12) == s.branch(permissionResult+16))
        // Non-home calls retain the original route. Home permission recovery is awaited
        // and its non-null result survives; only the ordinary promotional guide is skipped.
        return PopupAotPatch.rule(s,PopupRules.Rule.DRIVE_HOME_BACKUP,listOf(f),listOf(
            permission.pc+12 to 0x6b16015f,
            permission.pc+16 to Arm64.conditional(permission.pc+16,permissionResult,1),
            permission.pc+20 to Arm64.branch(permission.pc+20,exit),
        ))
    }
    private fun story(s: DartSnapshot): AotPlan.Group {
        val home = home(s)
        val display = s.find("MemoriesStoryLittleWidgetAddToDesktopGuideDialog",
            "showMemoriesStoryLittleWidgetAddToDesktopGuideDialog")
        val old = s.owned("").filter { it.name == "HomeDialogExtension|_showMemoriesStoryLittleWidgetAddToDesktopGuide" &&
                it.kind == 0 && it.source == HOME_SOURCE }
        if (old.isNotEmpty()) {
            val wrapper = old.single()
            val call = s.call(home,wrapper); tracer(s,call.pc)
            s.call(wrapper,display)
            return PopupAotPatch.rule(s,PopupRules.Rule.STORY_WIDGET_GUIDE,listOf(home,wrapper,display),
                listOf(call.pc to Arm64.FALSE, call.pc+4 to Arm64.NOP))
        }
        val returning = s.find("","HomeDialogExtension|showReturningAlbumWidgetGuide",source=HOME_SOURCE)
        val wrapper = s.find("","HomeDialogExtension|_showNewAlbumWidgetGuide",source=HOME_SOURCE)
        val guide = s.find("HomeAlbumWidgetGuide","showHomeDialog",source=
            "package:clouddrive/clouddrive/pages/page_home/dialog/home_album_widget_guide.dart")
        val should = s.find("HomeAlbumWidgetGuide","shouldShow")
        val cancel = s.find("HomeAlbumWidgetGuide","onCantShow")
        val homeCall = s.call(home,returning)
        val returned = s.find("HomeTabPageState","_checkReturnedAlbumGuides")
        s.call(returned,returning)
        s.call(s.find("HomeTabPageState","onAppearInnerTab"),returned)
        s.call(returning,wrapper); s.call(wrapper,guide); s.call(guide,display)
        val shouldCall = s.call(wrapper,should)
        val cancelCall = s.call(wrapper,cancel)
        val await = s.branch(shouldCall.pc+4)
        s.expect(shouldCall.pc+8,0x910082c8.toInt()); s.expect(shouldCall.pc+12,0x6b08001f)
        val ordinaryFalse = s.conditional(shouldCall.pc+20,1)
        s.expect(ordinaryFalse,Arm64.FALSE)
        val complete = s.branch(ordinaryFalse+4)
        val from = shouldCall.pc+24; val exit = cancelCall.pc-8
        s.expect(from,0xb84131c8.toInt())
        s.expect(shouldCall.pc-16,0xb848b188.toInt()); s.expect(shouldCall.pc-12,0xb3607f88.toInt())
        s.expect(shouldCall.pc-8,0xf90011e8.toInt()); s.expect(shouldCall.pc-4,0xa90021eb.toInt())
        s.expect(exit,0xf94011e8.toInt()); s.expect(exit+4,0xf90001e8.toInt())
        check(s.conditional(from+12,0) == exit && s.branch(cancelCall.pc+4) == await)
        s.expect(cancelCall.pc+8,Arm64.FALSE); check(s.branch(cancelCall.pc+12) == complete)
        val init = s.calls(cancel).first()
        s.expect(init.pc-8,0xf9400baa.toInt())
        s.expect(init.pc+4,0xb800f156.toInt()); s.expect(init.pc+8,0xaa1603e0.toInt())
        check(s.branch(init.pc+12) == complete && init.pc+16 == s.end(cancel.entry))
        // Verify both automatic callers and exclude a newly shared/tear-off entry.
        val targets = listOf(returning,wrapper,guide,display)
        val counts = targets.associate { it.entry to 0 }.toMutableMap()
        for (pc in s.textStart until s.textEnd step 4) {
            if (s.word(pc) ushr 26 != 0x25) continue
            val target = s.branch(pc)
            if (target in counts) counts[target] = counts.getValue(target)+1
        }
        check(targets.map { counts.getValue(it.entry) } == listOf(2,1,1,1))
        check(s.pool.none { ref -> targets.any { it.ref == ref } })
        val auth = s.find("MemoriesStoryLittleWidgetAddToDesktopAuthorizationDialog",
            "showMemoriesStoryLittleWidgetAddToDesktopAuthorizationDialog")
        s.call(s.find("AlbumHome3PageState","_handleHighlightsAddWidgetTap"),auth)
        s.call(s.find("_MemoriesStoryDetailPageState","_onWidgetGuideTap"),auth)
        val returnedCall = s.call(returned,returning)
        val permission = s.call(returned,s.find("HomeTabPageState","_checkBackupPermissionPauseOnHomeAppear"))
        val trueExit = s.conditional(returnedCall.pc+36,0)
        check(permission.pc in returnedCall.pc+40 until trueExit)
        check(s.branch(homeCall.pc+4) == await)
        // Reuse the original cancel/await/false path before displaying state is set.
        // It clears the prepared selection without writing the displayed record.
        return PopupAotPatch.rule(s,PopupRules.Rule.STORY_WIDGET_GUIDE,
            listOf(home,returning,wrapper,guide,should,cancel,returned,display),listOf(from to Arm64.branch(from,exit)))
    }
}
