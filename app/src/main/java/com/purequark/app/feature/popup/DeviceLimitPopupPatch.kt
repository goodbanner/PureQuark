package com.purequark.app.feature.popup

import com.purequark.app.feature.popup.PopupAotPatch.Change
import com.purequark.app.feature.popup.PopupAotPatch.Guard
import com.purequark.app.feature.popup.PopupAotPatch.RulePatch

/**
 * Quark 10.22.5.1200 arm64: clouddrive/helper/device_limit_helper.dart,
 * DeviceLimitHelper.showDeviceLimitModal, 0x46a090..0x46a27c.
 * These virtual addresses equal the ELF file offsets in the inspected libapp.so.
 *
 * After the async setup/initial await, branch to the existing false-completion
 * path. This precedes the modal state write (0x46a10c), hideFooter (0x46a110)
 * and IconConfirmModal.show (0x46a260). No cancel callback or navigation runs.
 * Device checking, error codes and the separate offline modal are unchanged.
 * QuarkAotPatch must verify the whole original library digest before calling.
 */
internal object DeviceLimitPopupPatch {
    val patch = RulePatch(
        PopupRules.Rule.DRIVE_DEVICE_LIMIT,
        guards = listOf(
            Guard(0x46a0ac, 0x9412f7c8.toInt()),
            Guard(0x46a274, 0x9100c2c0.toInt()),
            Guard(0x46a278, 0x97f16d1f.toInt()),
        ),
        changes = listOf(Change(0x46a0cc, 0x940a02ed.toInt(), 0x1400006a)),
    )
}
