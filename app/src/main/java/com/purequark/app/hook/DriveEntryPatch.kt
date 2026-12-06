package com.purequark.app.hook

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Quark 10.22.5.1200 arm64 only; QuarkAotPatch checks the complete input digest.
 * The three close buttons have separate Dart implementations:
 *
 * - pages/page_home/widget/main_home_top_bar.dart: build 0x1d92df8 binds
 *   close closure 669695 at 0x1d93434; its original body is 0x1d947b8.
 * - pages/transport_page/widget/transport_custom_titlebar.dart:
 *   TransportEditorTitleBar.buildNormalRightArea 0x2826ba8 binds closure
 *   689116 at 0x2826fb0. Only TransportTabPage allocates this title bar.
 * - pages/file_page/file_page.dart: closure 617895 constructs
 *   CategoryListEditorTitleBar at 0xbb3b94, passing closure 617901
 *   (0xbb45ec, pool[485077]) as onNotCloseTap. This is distinct from
 *   onBackTap, folder navigation and the system-back handlers.
 *
 * Home/transport load the existing personal-entry closure (pool[36936])
 * and icon path (pool[256527]) at just those button sites, with color: null.
 * The personal-entry closure does not read its receiver or captured context.
 * File's onNotCloseTap tail-branches to that same patched entry closure.
 *
 * CategoryListEditorTitleBar also serves unrelated pages. Its icon guard
 * matches the Function of onNotCloseTap, not its title, coordinates or asset.
 * Only FileTabPage's callback gets the module icon and null tint. Otherwise
 * execution returns to the untouched asset/color path at 0x22e9f28.
 * The leaf guard occupies the now-unreachable old callback body. It makes
 * no calls, allocations or stack changes; code sizes and call-site GC maps
 * stay unchanged. The common close callback and theme assets stay intact.
 */
internal object DriveEntryPatch {
    private class Word(val offset: Int, val original: Int, val replacement: Int)

    private val words = arrayOf(
        // Home: closure, icon asset and tint for the right-hand close button.
        Word(0x1d93434, 0x9145d768.toInt(), 0x91412368.toInt()),
        Word(0x1d93438, 0xf945e501.toInt(), 0xf9412901.toInt()),
        Word(0x1d9352c, 0x911b9c08.toInt(), 0x9147d768.toInt()),
        Word(0x1d93530, 0xb9400108.toInt(), 0xb9408908.toInt()),
        Word(0x1d93620, 0xf90001e8.toInt(), 0xf90001f6.toInt()),
        // Transport: preserve the adjacent settings button and capsule.
        Word(0x2826fb0, 0x9147e368.toInt(), 0x91412368.toInt()),
        Word(0x2826fb4, 0xf9422101.toInt(), 0xf9412901.toInt()),
        Word(0x28270c4, 0x911b9c08.toInt(), 0x9147d768.toInt()),
        Word(0x28270c8, 0xb9400108.toInt(), 0xb9408908.toInt()),
        Word(0x28271a8, 0xf90001e8.toInt(), 0xf90001f6.toInt()),
        // File: redirect its dedicated callback, leaving other callbacks intact.
        Word(0xbb45ec, 0xd10081ef.toInt(), 0x14596234), // B 0x220cebc
        Word(0x22e9f24, 0xaa0803ea.toInt(), 0x17a329b3), // B guard
        // Guard entry 0xbb45f0: preserve the original asset in x10.
        Word(0xbb45f0, 0xa90179fd.toInt(), 0xaa0803ea.toInt()), // MOV x10, x8
        Word(0xbb45f4, 0x910041fd.toInt(), 0xf94013a8.toInt()), // LDR widget, [fp, 0x20]
        Word(0xbb45f8, 0xf9400ba8.toInt(), 0xb846f108.toInt()), // LDUR onNotCloseTap, +0x6f
        Word(0xbb45fc, 0xb8417108.toInt(), 0x6b16011f), // CMP w8, null
        Word(0xbb4600, 0xb3607f88.toInt(), 0x54000160), // B.EQ original
        Word(0xbb4604, 0xb840b108.toInt(), 0xb3607f88.toInt()), // decompress closure
        Word(0xbb4608, 0xb3607f88.toInt(), 0xb8413108.toInt()), // LDUR Function, +0x13
        Word(0xbb460c, 0xb840f108.toInt(), 0x914ecf69.toInt()), // pool[485077] base
        Word(0xbb4610, 0xb3607f88.toInt(), 0xb946b929.toInt()), // LDR expected Function
        Word(0xbb4614, 0xf90001e8.toInt(), 0x6b09011f), // CMP w8, w9
        Word(0xbb4618, 0x9472180d.toInt(), 0x540000a1), // B.NE original
        Word(0xbb461c, 0xf9455368.toInt(), 0x9147d768.toInt()), // pool[256527] base
        Word(0xbb4620, 0xf90001e8.toInt(), 0xf940450a.toInt()), // LDR module asset, x10
        Word(0xbb4624, 0xf9402b64.toInt(), 0xaa1603e8.toInt()), // MOV color, null
        Word(0xbb4628, 0x97e22ed4.toInt(), 0x145cd67f), // B SvgPicture arguments
        Word(0xbb462c, 0xaa1603e0.toInt(), 0x145cd63f), // original: B 0x22e9f28
    )

    fun apply(bytes: ByteArray) {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // Check all sites before writing; an incompatible APK keeps host behavior.
        for (word in words) {
            check(word.offset <= bytes.size - Int.SIZE_BYTES &&
                    buffer.getInt(word.offset) == word.original) {
                "Drive entry instruction mismatch at 0x${word.offset.toString(16)}"
            }
        }
        for (word in words) buffer.putInt(word.offset, word.replacement)
    }
}
