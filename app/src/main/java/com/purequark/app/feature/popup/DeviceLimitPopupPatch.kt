package com.purequark.app.feature.popup

import com.purequark.app.compat.aot.AotPlan
import com.purequark.app.compat.aot.Arm64
import com.purequark.app.compat.aot.DartSnapshot

internal object DeviceLimitPopupPatch {
    fun locate(s: DartSnapshot): AotPlan.Group {
        val function = s.find("DeviceLimitHelper", "showDeviceLimitModal", source =
            "package:clouddrive/clouddrive/helper/device_limit_helper.dart")
        val onstage = s.call(function, s.find("QkNavigation", "getOnstageContext"))
        val hide = s.call(function, s.find("FooterHelper", "hideFooter"))
        val show = s.call(function, s.find("FooterHelper", "showFooter"))
        val modal = s.call(function, s.find("IconConfirmModal", "show"))
        val falseExit = (function.entry until s.end(function.entry) - 4 step 4).single {
            s.word(it) == Arm64.FALSE && s.word(it + 4) ushr 26 == 0x25
        }
        check(onstage.pc < hide.pc && hide.pc < modal.pc && modal.pc < show.pc && show.pc < falseExit)
        val provider = s.call(function, s.find("NonStoringObjectProvider", "exists"))
        check(s.calls(function).first().pc < provider.pc && provider.pc < onstage.pc)
        check(s.branch(provider.pc + 4) == s.branch(modal.pc + 4))
        // Original false-Future exit, before modal state/footer/navigation side effects.
        return PopupAotPatch.rule(s, PopupRules.Rule.DRIVE_DEVICE_LIMIT, listOf(function),
            listOf(onstage.pc to Arm64.branch(onstage.pc, falseExit)))
    }
}
