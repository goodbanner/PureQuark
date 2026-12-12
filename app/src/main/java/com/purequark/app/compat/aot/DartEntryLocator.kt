package com.purequark.app.compat.aot

import com.purequark.app.compat.aot.AotPlan.Group
import com.purequark.app.compat.aot.AotPlan.Word

/** Relationship-based entry discovery. All code sites, pool indices and field offsets are derived. */
internal class DartEntryLocator(private val s: DartSnapshot, private val onRejected: (String, Exception) -> Unit = { _, _ -> }) {
    private val navigation = s.find("QkNavigation", "popPage")
    private val assetIndex = s.poolIndex(ASSET)
    private val groups = mutableListOf<Group>()
    private val rejected = linkedSetOf<String>()
    private lateinit var personal: DartSnapshot.Function
    private var personalPool = -1
    fun locate(): AotPlan {
        attempt(AotPlan.PERSONAL) { personal() }
        if (AotPlan.PERSONAL in rejected) {
            rejected += setOf(AotPlan.HOME, AotPlan.FILE, AotPlan.TRANSPORT)
        } else {
            attempt(AotPlan.HOME) { drive(AotPlan.HOME, "_CloudDriveHomeTopBarState", "build",
                "package:clouddrive/clouddrive/pages/page_home/widget/main_home_top_bar.dart") }
            attempt(AotPlan.TRANSPORT) { drive(AotPlan.TRANSPORT, "TransportEditorTitleBar", "buildNormalRightArea",
                "package:clouddrive/clouddrive/pages/transport_page/widget/transport_custom_titlebar.dart") }
            attempt(AotPlan.FILE) { file() }
        }
        return AotPlan(ASSET, groups, rejected)
    }
    private fun attempt(key: String, action: () -> Group) {
        try { groups += action() } catch (error: Exception) { rejected += key; onRejected(key,error) }
    }
    private fun callback(builder: DartSnapshot.Function): DartSnapshot.Load = s.loads(builder).filter {
        s.kind(it.ref) == 7
    }.single {
        val f = s.function(it.ref)
        f.owner == builder.owner && f.source == builder.source && f.entry != 0 && s.calls(f).any { c -> c.target == navigation.entry }
    }
    private fun guards(vararg functions: DartSnapshot.Function): List<Word> =
        functions.flatMap { f -> (f.entry until s.end(f.entry) step 4).map { Word(it, s.word(it)) } }.distinctBy { it.offset }
    private fun group(key: String, guards: List<Word>, changes: List<Pair<Int, Int>>, dependency: String = ""): Group {
        check(changes.map { it.first }.distinct().size == changes.size)
        val all = guards.associateBy { it.offset }.toMutableMap()
        for ((pc, replacement) in changes) all[pc] = Word(pc, s.word(pc), replacement)
        return Group(key, all.values.sortedBy { it.offset }, dependency).also { check(it.valid(s.bytes)) }
    }
    private fun personal(): Group {
        val builder = s.find("_UserCenterHeaderState", "_buildRightAreaWidget", source =
            "package:qkflutter/feature/usercenter/widgets/user_center_card_header.dart")
        val binding = callback(builder)
        personal = s.function(binding.ref); personalPool = binding.index
        check(personal.kind == 1 && s.end(personal.entry) - personal.entry == 136)
        // This compiler family produces a receiver-independent closure. Verify it before
        // sharing it with the Drive entries; no captured widget/context may be read.
        val shape = mapOf(
            0 to 0xd10101ef.toInt(), 4 to 0xa90229eb.toInt(), 8 to 0xa90379fd.toInt(), 12 to 0x9100c1fd.toInt(),
            16 to 0xf9455368.toInt(), 20 to 0xf90001e8.toInt(), 24 to 0xf9402b64.toInt(),
            36 to 0xaa0003ea.toInt(), 40 to 0xf9403748.toInt(), 52 to 0xf9402368.toInt(),
            56 to 0xeb08001f.toInt(), 60 to 0x54000081, 76 to 0xaa0003eb.toInt(),
            80 to 0xf9464368.toInt(), 84 to 0xf9404b49.toInt(), 88 to 0xa90021e9.toInt(),
            96 to 0xa900a9eb.toInt(), 100 to 0xf90001e0.toInt(), 108 to 0xf8686b64.toInt(),
            116 to 0xaa1603e0.toInt(), 120 to 0xa94379fd.toInt(), 124 to 0xa94229eb.toInt(),
            128 to 0x910101ef.toInt(), 132 to 0xd65f03c0.toInt(),
        )
        shape.forEach { (offset, expected) -> s.expect(personal.entry + offset, expected) }
        val pop = s.call(personal, navigation)
        check(pop.pc == personal.entry + 28)
        check(s.call(personal, s.find("UT", "_sharedInstance")).pc == pop.pc + 4)
        check(s.call(personal, s.find("UT", "clickControl")).pc == personal.entry + 112)
        val event = s.find("UserCenterStat", "init:homeClick", kind = 9)
        val loads = s.loads(event)
        for (literal in listOf(PAGE, MARKER, "return_click"))
            check(loads.count { s.string(it.ref) == literal } == 1)
        val old = loads.single { s.string(it.ref) == "return_click" }
        val marker = loads.single { s.string(it.ref) == MARKER }
        val w = s.word(old.pc)
        check(w and 0xffc00000.toInt() == 0xb9400000.toInt())
        val imm = (w ushr 10 and 4095) + (marker.index - old.index) * 2
        check(imm in 0..4095)
        val eventLoad = (w and (4095 shl 10).inv()) or (imm shl 10)
        val icon = icon(builder, "userCenterCancel")
        return group(AotPlan.PERSONAL, guards(builder, personal, event),
            listOf(pop.pc to Arm64.NOP, old.pc to eventLoad, icon.colorPc to 0xf90001f6.toInt()))
    }
    private data class Icon(val fieldPc: Int, val colorPc: Int, val pathRegister: Int, val pathMovePc: Int, val svgPc: Int)
    private fun icon(builder: DartSnapshot.Function, field: String): Icon {
        val svg = s.call(builder, s.find("SvgPicture", "SvgPicture.asset", kind = 5))
        val descriptor = s.loads(builder).last {
            it.pc < svg.pc && it.register == 4 && s.kind(it.ref) in 90..91 && "color" in s.values(it.ref)
        }
        val values = s.values(descriptor.ref)
        val total = values[1].toInt()
        val colorPosition = values[values.indexOf("color") + 1].toInt()
        val colorSlot = (total - 1 - colorPosition) * 8
        check(colorSlot == 0 && total in setOf(3,5))
        val pathSlot = (total - 2) * 8
        fun store(slot: Int): Pair<Int, Int> = (builder.entry until svg.pc step 4).mapNotNull { pc ->
            val m = Arm64.memory(s.word(pc)) ?: return@mapNotNull null
            if (m.load || m.base != 15) return@mapNotNull null
            m.items.singleOrNull { it.second == slot }?.let { pc to it.first }
        }.last()
        val color = store(colorSlot); check(color.second == 8)
        s.expect(color.first, 0xf90001e8.toInt())
        val path = store(pathSlot)
        val fieldOffset = s.field("UCThemeData", field)
        val fieldPc = (builder.entry until svg.pc step 4).single {
            s.word(it) == (0x91000008.toInt() or (fieldOffset shl 10)) && s.word(it + 4) == 0xb9400108.toInt()
        }
        val move = (fieldPc + 8 until minOf(fieldPc + 80, path.first) step 4).single {
            s.word(it) == (0xaa0803e0.toInt() or path.second)
        }
        // Verify the field's resource assignment, not just its numeric offset.
        val init = s.find("UCThemeData", "init")
        val destination = (init.entry until s.end(init.entry) step 4).single {
            s.word(it) == (0x91000029.toInt() or (fieldOffset shl 10))
        }
        var loadPc = destination + 4
        if (s.word(loadPc) and 0xff8003ff.toInt() == 0x91000368.toInt()) loadPc += 4
        s.expect(loadPc, 0xf9400100.toInt(), 0xffc003ff.toInt())
        s.expect(loadPc + 4, 0xb9000120.toInt())
        val basePc = (maxOf(init.entry, loadPc - 40) until loadPc step 4).last {
            s.word(it) and 0xff8003ff.toInt() == 0x91000368.toInt()
        }
        val baseWord = s.word(basePc)
        val base = (baseWord ushr 10 and 4095) * if (baseWord and (1 shl 22) != 0) 4096 else 1
        val index = (base + (s.word(loadPc) ushr 10 and 4095) * 8 - 16) / 8
        val expected = if (field == "userCenterCancel") ASSET else "assets/res/day/images/common/common_nav_close.svg"
        check(s.string(s.pool[index]) == expected)
        return Icon(fieldPc, color.first, path.second, move, svg.pc)
    }
    private fun bindingWords(load: DartSnapshot.Load, index: Int): List<Pair<Int, Int>> {
        check(load.register == 1)
        s.expect(load.pc - 4, 0x91000368.toInt(), 0xff8003ff.toInt())
        s.expect(load.pc, 0xf9400101.toInt(), 0xffc003ff.toInt())
        val replacement = Arm64.pool(index, 1)
        return listOf(load.pc - 4 to replacement[0], load.pc to replacement[1])
    }
    private fun drive(key: String, owner: String, method: String, source: String): Group {
        val builder = s.find(owner, method, source = source)
        val binding = callback(builder)
        val icon = icon(builder, "commonNavClose")
        val pool = Arm64.pool(assetIndex, 8, compressed = true)
        // Preserve the original compressed-reference reconstruction and path-register move.
        s.expect(icon.fieldPc + 4, 0xb9400108.toInt())
        return group(key, guards(builder, s.function(binding.ref)),
            bindingWords(binding, personalPool) + listOf(icon.fieldPc to pool[0], icon.fieldPc + 4 to pool[1],
                icon.colorPc to 0xf90001f6.toInt()), AotPlan.PERSONAL)
    }
    private fun file(): Group {
        val constructor = s.find("CategoryListEditorTitleBar", "CategoryListEditorTitleBar.", kind = 5)
        val builder = s.owned("FileTabPageState").single { f -> s.calls(f).any { it.target == constructor.entry } }
        check(builder.source == "package:clouddrive/clouddrive/pages/file_page/file_page.dart")
        val construction = s.call(builder, constructor)
        val loads = s.loads(builder)
        val descriptor = loads.single { s.kind(it.ref) in 90..91 && "onNotCloseTap" in s.values(it.ref) }
        val values = s.values(descriptor.ref)
        val position = values[values.indexOf("onNotCloseTap") + 1].toInt()
        val slot = (values[1].toInt() - 1 - position) * 8
        val instructions = (builder.entry until construction.pc step 4).toList()
        val argumentStore = instructions.last { pc ->
            Arm64.memory(s.word(pc))?.let { !it.load && it.base == 15 && it.items.any { v -> v.second == slot } } == true
        }
        val argReg = Arm64.memory(s.word(argumentStore))!!.items.single { it.second == slot }.first
        val reload = checkNotNull(Arm64.memory(s.word(argumentStore - 4)))
        check(reload.load && reload.base == 29)
        val spillOffset = reload.items.single { it.first == argReg }.second
        val spill = instructions.filter { it < argumentStore - 4 }.last { pc ->
            Arm64.memory(s.word(pc))?.let { !it.load && it.base == 29 && (0 to spillOffset) in it.items } == true
        }
        check(s.word(spill - 4) ushr 26 == 0x25)
        val binding = loads.single { it.pc == spill - 12 && it.register == 1 && s.kind(it.ref) == 7 }
        val close = s.function(binding.ref)
        check(close.owner == "FileTabPageState" && close.kind == 1 && close.source == builder.source)
        s.call(close, navigation)
        val parameter = s.loads(constructor).single { s.string(it.ref) == "onNotCloseTap" }
        val absent = s.conditional(parameter.pc + 8, 1)
        val default = s.word(absent)
        check(default and 0xffffffe0.toInt() == 0xaa1603e0.toInt())
        val reg = default and 31
        val join = absent + 4
        val joinWord = s.word(join)
        var definition = join
        val valueReg: Int
        if (joinWord and 0xffe0ffe0.toInt() == 0xaa0003e0.toInt()) {
            check(joinWord ushr 16 and 31 == reg); valueReg = joinWord and 31
        } else {
            val m = checkNotNull(Arm64.memory(joinWord))
            check(!m.load && m.base == 15 && m.items.size == 1 && m.items[0].first == reg)
            val storage = m.items[0].second
            val reads = (join + 4 until s.end(constructor.entry) step 4).mapNotNull { pc ->
                val use = Arm64.memory(s.word(pc)) ?: return@mapNotNull null
                if (use.base != 15 || use.items.none { it.second == storage }) return@mapNotNull null
                check(use.load)
                pc to use.items.single { it.second == storage }.first
            }
            val read = reads.single(); definition = read.first; valueReg = read.second
        }
        val stores = (definition + 4 until s.end(constructor.entry) step 4).filter { pc ->
            val w = s.word(pc)
            w and 0xffe00c00.toInt() == 0xb8000000.toInt() && w ushr 5 and 31 == 1 && w and 31 == valueReg
        }.let { if (definition == join) it else it.filter { pc -> pc == definition + 4 } }
        val fieldOffset = (s.word(stores.single()) shl 11) shr 23
        check(fieldOffset in 0..255)
        val renderer = s.find("CategoryListEditorTitleBar", "_buildRightArea")
        val reader = s.loads(renderer).filter { s.kind(it.ref) == 7 }.map { s.function(it.ref) }.single { f ->
            f.owner == renderer.owner && (f.entry until s.end(f.entry) step 4).any {
                s.word(it) == Arm64.ldurW(8,8,fieldOffset)
            }
        }
        s.call(reader, navigation)
        val icon = icon(renderer, "commonNavClose")
        check(icon.pathRegister == 10 && s.word(icon.pathMovePc) == 0xaa0803ea.toInt())
        // Enter after the renderer's original exact-class check. Folder subclasses
        // have a different field layout and must not enter our callback-field guard.
        val typeTag = s.classId("CategoryListEditorTitleBar") shl 12
        val exactType = (icon.pathMovePc + 4 until minOf(icon.pathMovePc + 128, icon.svgPc) step 4).single { pc ->
            s.word(pc) == (0x52800008 or ((typeTag and 65535) shl 5)) &&
                    s.word(pc+4) == (0x72a00008 or ((typeTag ushr 16) shl 5)) &&
                    s.word(pc+12) == 0x6b08013f
        }
        val typeMiss = s.conditional(exactType+16,1)
        val site = exactType+20
        s.expect(site,0xf94013a8.toInt())
        check(typeMiss > site)
        // Leaf guard in this now-unused close closure. No calls, stack changes or new GC maps.
        val guard = close.entry + 4
        val original = guard + 14 * 4
        check(original + 8 <= s.end(close.entry))
        val callbackPool = Arm64.pool(binding.index,9,base=9,compressed=true)
        val assetPool = Arm64.pool(assetIndex,10)
        val code = intArrayOf(
            0xf94013a8.toInt(), Arm64.ldurW(8,8,fieldOffset), 0x6b16011f,
            Arm64.conditional(guard+12,original,0), 0xb3607f88.toInt(), 0xb8413108.toInt(),
            callbackPool[0], callbackPool[1], 0x6b09011f,
            Arm64.conditional(guard+36,original,1), assetPool[0], assetPool[1], 0xaa1603e8.toInt(),
            Arm64.branch(guard+52,icon.colorPc-12), 0xf94013a8.toInt(), Arm64.branch(original+4,site+4),
        )
        s.expect(icon.colorPc-12,0xf952b769.toInt()) // shared width/height argument, before outgoing SVG arguments
        return group(AotPlan.FILE, guards(builder,constructor,renderer,reader,close),
            listOf(close.entry to Arm64.branch(close.entry,personal.entry), site to Arm64.branch(site,guard)) +
                    code.mapIndexed { i,w -> guard+i*4 to w }, AotPlan.PERSONAL)
    }
    companion object {
        const val PAGE = "Page_user_center"
        const val MARKER = "a2s0k.user_center.tool_bar.return"
        const val ASSET = "assets/res/day/images/usercenter/user_center_cancel.svg"
    }
}
