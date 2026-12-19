package com.tcrrry.artistradio

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class ArtistCellHolder(
    val isGrid: Boolean,
    val showWeightBtn: Boolean,
    val container: LinearLayout,
    val avatar: ImageView,
    val title: TextView,
    val info: TextView,
    val weightBar: WeightMiniBar?,
    val weightBtn: TextView?,
    val checkCircle: CheckCircleView?,
)

private val VERSION_SUBTITLES = listOf(
    "标准单曲与录音室专辑曲目",
    "Deluxe / Remastered / 特别版发行",
    "Instrumental / 伴奏 / 纯器乐曲",
    "Live / 演唱会 / 现场实录版本",
    "Remix / 混音 / 改编版本",
    "与其他歌手并列主唱的合作曲",
    "作为 feat. 客串参演的作品",
    "Intro / Outro / Skit / 过场音轨",
)

internal class Panel(
    val c: Context,
    val app: ArtistRadio,
    val dismiss: () -> Unit = {},
    private val windowProvider: () -> Window? = { null },
) {
    val colors: RadioColors = RadioTheme.colors(c)
    val dark: Boolean get() = colors.dark
    val ink: Int get() = colors.text
    val gray: Int get() = colors.secondary
    val muted: Int get() = colors.muted
    val bg: Int get() = colors.background
    val card: Int get() = colors.surface
    val tint: Int get() = colors.primary
    val red: Int get() = colors.filledAccent

    private val openDialogs = mutableListOf<Dialog>()
    private var bottomInsetPx = 0

    fun dp(n: Int): Int = RadioTheme.dp(c, n)
    fun dpF(n: Float): Float = RadioTheme.dpF(c, n)

    private fun trackDialog(dialog: Dialog) {
        openDialogs.removeAll { !it.isShowing }
        openDialogs += dialog
    }

    private fun currentWindow(): Window? = windowProvider() ?: RadioTheme.unwrapActivity(c)?.window

    fun shape(color: Int, r: Int = 14): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
    }

    fun box(horizontal: Boolean = false): LinearLayout = LinearLayout(c).apply {
        orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun LinearLayout.put(v: View, w: Int = -1, h: Int = -2, weight: Float = 0f, gap: Int = 0) {
        addView(v, LinearLayout.LayoutParams(w, h, weight).apply { bottomMargin = dp(gap) })
    }

    fun label(s: String, size: Float = 15f, col: Int = ink, weight: Int = 400, numeric: Boolean = false): TextView =
        TextView(c).apply {
            text = s
            if (numeric) {
                RadioType.applyNumeric(this, size, col, weight)
            } else {
                when {
                    weight >= 700 -> RadioType.applyTitle(this, size, col, strong = true)
                    weight >= 600 -> RadioType.applyTitle(this, size, col, strong = false)
                    weight >= 500 -> RadioType.applyMedium(this, size, col)
                    else -> RadioType.applyBody(this, size, col)
                }
            }
            gravity = Gravity.CENTER_VERTICAL
        }

    fun TextView.short() {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    fun textAction(s: String, color: Int = tint, f: (View) -> Unit): TextView =
        label(s, 15f, color, weight = 600).apply {
            gravity = Gravity.CENTER
            minHeight = dp(42)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(if (dark) 0x22FFFFFF else 0x12000000),
                null,
                RadioGlass.solid(c, Color.WHITE, 12f),
            )
            RadioGlass.attachPressScale(this, 0.96f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                f(it)
            }
        }

    fun primaryBtn(s: String, f: (View) -> Unit): TextView =
        label(s, 15.5f, colors.onPrimary, weight = 600).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(50)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = RadioGlass.button(c, colors, filled = true, radiusDp = 16f)
            RadioGlass.attachPressScale(this, 0.975f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                f(it)
            }
        }

    fun glassBtn(
        s: String,
        accent: Boolean = false,
        destructive: Boolean = false,
        compact: Boolean = false,
        f: (View) -> Unit,
    ): TextView =
        label(
            s,
            if (compact) 13f else 14.5f,
            when {
                destructive -> colors.destructive
                accent -> tint
                else -> ink
            },
            weight = 500,
        ).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(if (compact) 36 else 46)
            setPadding(
                dp(if (compact) 12 else 14),
                dp(if (compact) 6 else 10),
                dp(if (compact) 12 else 14),
                dp(if (compact) 6 else 10),
            )
            background = RadioGlass.button(
                c,
                colors,
                accent = accent,
                destructive = destructive,
                radiusDp = if (compact) 18f else 14f,
            )
            RadioGlass.attachPressScale(this, 0.97f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                f(it)
            }
        }

    fun chip(s: String, on: Boolean = false, f: (View) -> Unit): TextView =
        label(s, 13.5f, if (on) tint else ink, weight = 500).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(38)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = RadioGlass.button(c, colors, accent = on, radiusDp = 19f)
            RadioGlass.attachPressScale(this, 0.965f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                f(it)
            }
        }

    fun strip(views: List<View>): HorizontalScrollView = HorizontalScrollView(c).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        val row = box(true)
        for (v in views) row.addView(v, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
        addView(row)
    }

    val root: LinearLayout = box().apply {
        val topRadius = dpF(26f)
        background = GradientDrawable().apply {
            setColor(bg)
            cornerRadii = floatArrayOf(topRadius, topRadius, topRadius, topRadius, 0f, 0f, 0f, 0f)
            setStroke(dp(1).coerceAtLeast(1), if (dark) 0x26FFFFFF else 0x14000000)
        }
        clipToOutline = true
        gravity = Gravity.TOP
        setPadding(dp(16), dp(10), dp(16), dp(14))
    }

    fun setBottomInset(px: Int) {
        if (bottomInsetPx == px) return
        bottomInsetPx = px.coerceAtLeast(0)
        root.setPadding(dp(16), dp(10), dp(16), dp(14) + bottomInsetPx)
    }

    var page = "list"
    var tab = 0
    var q = ""
    var group = Group()
    var newGroup = true
    var selected = linkedSetOf<String>()
    var showChanged = false
    var weightSort = 0
    var syncPid = ""
    var subRows = listOf<Track>()
    var checkIds = linkedSetOf<String>()
    var threshold = 1
    var followAll = false
    var queryVersion = 0
    var gone = false
    var showing = listOf<Artist>()
    var online = listOf<Artist>()
    var catalogState = ""
    var resultsHost: LinearLayout? = null
    var count: TextView? = null
    var footer: TextView? = null
    var globalMode = false
    private var versionsPrior = 71
    private var activeAdapter: BaseAdapter? = null
    private var pickSearchBox: EditText? = null
    private var pickSearchClear: TextView? = null
    private var pickSegmented: AnimatedSegmentedControl? = null
    private var pickToolsHost: LinearLayout? = null
    private var weightFilterRow: LinearLayout? = null
    private var thresholdChipsHost: LinearLayout? = null

    private val change: () -> Unit = {
        if (!gone && page in listOf("list", "pick")) render()
    }
    private val playlistUpdated: () -> Unit = {
        if (!gone && page == "pick" && tab == 1) refreshResults()
    }
    private val portraitUpdated: () -> Unit = {
        if (!gone) {
            if (page == "list" || page == "edit") {
                render()
            } else {
                showing = showing.map { app.people[it.id] ?: it }
                activeAdapter?.notifyDataSetChanged()
            }
        }
    }

    init {
        app.refresh = change
        app.onPortraitUpdated = portraitUpdated
        app.onPlaylistUpdated = playlistUpdated
        render()
        if (!app.loading) app.sync()
    }

    fun close() {
        gone = true
        queryVersion++
        openDialogs.toList().forEach { runCatching { if (it.isShowing) it.dismiss() } }
        openDialogs.clear()
        if (app.refresh === change) app.refresh = null
        if (app.onPortraitUpdated === portraitUpdated) app.onPortraitUpdated = null
        if (app.onPlaylistUpdated === playlistUpdated) app.onPlaylistUpdated = null
    }

    fun back(): Boolean {
        when (page) {
            "list" -> {
                dismiss()
                return false
            }
            "pickerList" -> {
                syncPid = ""
                go("pick")
            }
            "pick" -> go(if (newGroup) "list" else "edit")
            "edit" -> go("list")
            "blocks" -> go(if (globalMode) "list" else "edit")
            "versions" -> {
                group.versions = versionsPrior
                go("edit")
            }
            else -> go("edit")
        }
        return true
    }

    fun go(p: String) {
        page = p
        q = ""
        online = emptyList()
        catalogState = ""
        queryVersion++
        selected.clear()
        // Never animate `root.alpha`: keep the sheet background 100% opaque so AM never flashes through!
        render()
    }

    private fun switchPickTab(newTab: Int) {
        if (tab == newTab) return
        tab = newTab
        q = ""
        online = emptyList()
        catalogState = ""
        queryVersion++
        pickSearchBox?.apply {
            hint = if (tab == 1) "搜索播放列表" else if (tab == 0) "搜索资料库或 Apple Music 歌手" else "搜索歌手"
            if (text.isNotEmpty()) setText("")
        }
        pickSearchClear?.visibility = View.GONE
        pickSegmented?.select(tab, notify = false, animated = true)
        rebuildPickerTools()
        refreshResults()
    }

    fun top(title: String, left: String = "‹ 返回", right: String = "", finish: (View) -> Unit = {}) {
        val r = box(true)
        r.put(textAction(left) { back() }, -2)
        r.put(label(title, 17.5f, ink, weight = 600).apply { gravity = Gravity.CENTER; short() }, 0, -2, 1f)
        if (right.isNotEmpty()) {
            r.put(textAction(right) { finish(it) }.apply { minWidth = dp(58) }, -2)
        } else {
            r.put(View(c), dp(58), dp(1))
        }
        root.put(r, gap = 8)
    }

    fun scroll(): LinearLayout {
        val b = box().apply { gravity = Gravity.TOP }
        root.put(
            ScrollView(c).apply {
                addView(b)
                isVerticalScrollBarEnabled = false
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(16))
            },
            -1,
            0,
            1f,
        )
        return b
    }

    fun menuCardRow(title: String, sub: String = "", end: String = "›", doIt: (View) -> Unit): LinearLayout {
        val r = box(true).apply {
            background = RadioGlass.button(c, colors, radiusDp = 16f)
            RadioGlass.attachPressScale(this, 0.985f)
            setPadding(dp(16), dp(13), dp(14), dp(13))
            minimumHeight = dp(60)
            isClickable = true
            isFocusable = true
        }
        val col = box()
        col.put(label(title, 15.5f, ink, weight = 600).apply { short() })
        if (sub.isNotEmpty()) {
            col.put(
                label(sub, 12.5f, gray).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                gap = 0,
            )
            (col.getChildAt(1).layoutParams as LinearLayout.LayoutParams).topMargin = dp(3)
        }
        r.put(col, 0, -2, 1f)
        val isChevron = end == "›"
        r.put(
            label(end, if (isChevron) 22f else 13.5f, if (isChevron) muted else tint, weight = if (isChevron) 400 else 600).apply {
                gravity = Gravity.CENTER
                if (!isChevron) {
                    background = RadioGlass.badge(c, colors, accent = true)
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                }
            },
            -2,
        )
        r.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            doIt(it)
        }
        return r
    }

    fun render() {
        if (gone) return
        root.removeAllViews()
        resultsHost = null
        count = null
        footer = null
        activeAdapter = null
        pickSearchBox = null
        pickSearchClear = null
        pickSegmented = null
        pickToolsHost = null
        weightFilterRow = null
        thresholdChipsHost = null

        val handle = View(c).apply {
            background = RadioGlass.solid(c, if (dark) 0x44FFFFFF else 0x26000000, 99f)
        }
        root.put(handle, dp(38), dp(4), gap = 8)
        (handle.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL

        when (page) {
            "list" -> list()
            "pick", "pickerList", "weight", "blocks" -> picker()
            "edit" -> edit()
            "versions" -> versions()
        }
    }

    fun launch(g: Group, kind: Int) {
        dismiss()
        app.player.launch(g, kind)
    }

    fun menu(g: Group, anchor: View? = null) {
        val ids = g.active(app.global)
        val coverHint = if (g.preferPortraitCover) "歌手写真封面" else "专辑拼图封面"
        val playing = app.player.group?.id == g.id
        val sub = "${ids.size} 位歌手 · $coverHint" + if (playing) " · 播放中" else ""
        RadioDialogMotion.from(anchor) {
            RadioDialogs.showActionBubble(
                context = c,
                title = g.name,
                subtitle = sub,
                items = listOf(
                    RadioDialogs.ActionItem("▶", "立即播放", "替换当前队列并开始连续补歌", emphasized = true) { launch(g, 5) },
                    RadioDialogs.ActionItem("⏭", "下一首开始", "插播到当前曲目之后") { launch(g, 3) },
                    RadioDialogs.ActionItem("☰", "添加到队尾", "追加到播放队列末尾") { launch(g, 2) },
                    RadioDialogs.ActionItem("✎", "编辑电台", "调整歌手、权重、新鲜度与封面") { open(g) },
                    RadioDialogs.ActionItem("✕", "删除电台", "仅移除此电台配置", destructive = true) { remove(g, anchor) },
                ),
                backdropWindow = currentWindow(),
                track = ::trackDialog,
            )
        }
    }

    fun open(g: Group) {
        group = Group(g.json())
        newGroup = false
        go("edit")
    }

    fun remove(g: Group, anchor: View? = null) {
        RadioDialogMotion.from(anchor) {
            RadioDialogs.showConfirmBubble(
                context = c,
                title = "删除「${g.name}」",
                message = "只删除这个电台的配置，不会影响 Apple Music 资料库或歌单。",
                confirmLabel = "删除",
                destructive = true,
                backdropWindow = currentWindow(),
                track = ::trackDialog,
            ) {
                app.groups.removeAll { it.id == g.id }
                if (app.player.group?.id == g.id) app.player.stop()
                app.save()
                go("list")
            }
        }
    }

    fun list() {
        val bar = box(true)
        bar.put(label("歌手电台", 26f, ink, weight = 700), 0, -2, 1f)
        bar.put(glassBtn("屏蔽", compact = true) { globalMode = true; go("blocks") }, -2)
        bar.put(View(c), dp(8), dp(1))
        bar.put(glassBtn("＋ 新建", accent = true, compact = true) { create() }, -2)
        root.put(bar, gap = 12)

        val b = scroll()
        if (app.groups.isEmpty()) {
            val hero = box().apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(0xFF962346.toInt(), 0xFF281A3B.toInt()),
                ).apply {
                    cornerRadius = dpF(22f)
                    setStroke(dp(1).coerceAtLeast(1), 0x40FFFFFF)
                }
                setPadding(dp(22), dp(28), dp(22), dp(22))
            }
            hero.put(label("♫   ♩   ♬", 30f, 0xFFFF9EBF.toInt(), weight = 700), gap = 18)
            hero.put(label("选几位歌手，一直听", 22f, Color.WHITE, weight = 700), gap = 8)
            hero.put(label("从资料库和歌单里挑人，展示歌手写真封面，也能延伸发现库外作品。", 14f, 0xFFEED7E4.toInt()), gap = 20)
            hero.put(primaryBtn("选择歌手") { create() })
            b.put(hero, gap = 16)
        }

        for (g in app.groups) {
            app.ensurePortraitsForGroup(g)
            val ids = g.active(app.global)
            val names = ids.sortedByDescending { g.wt(it) }.mapNotNull { app.people[it]?.name }.take(4)
            val playing = app.player.group?.id == g.id
            val r = box(true).apply {
                setPadding(dp(12), dp(12), dp(8), dp(12))
                background = RadioGlass.card(c, colors, radiusDp = 20f)
                RadioGlass.attachPressScale(this, 0.985f)
                isClickable = true
                isFocusable = true
            }
            val cover = ImageView(c).apply {
                elevation = dpF(2f)
            }
            r.put(cover, dp(82), dp(82))
            app.art.load(cover, app.covers(g), round = false, portraitCrop = g.preferPortraitCover) { color ->
                val baseSurface = if (dark) 0xFF1F1F25.toInt() else Color.WHITE
                val tinted = RadioTheme.blend(baseSurface, color, if (dark) 0.30f else 0.14f)
                val strokeColor = if (playing) RadioTheme.withAlpha(tint, 0x80) else if (dark) 0x2EFFFFFF else 0x18000000
                r.background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(tinted, baseSurface),
                ).apply {
                    cornerRadius = dpF(20f)
                    setStroke(dp(1).coerceAtLeast(1), strokeColor)
                }
            }

            val col = box().apply { setPadding(dp(13), 0, dp(6), 0) }
            col.put(label(g.name, 16.5f, ink, weight = 600).apply { short() }, gap = 4)
            col.put(label(names.joinToString(" · ").ifEmpty { "点击添加歌手" }, 13f, gray).apply { short() }, gap = 7)

            val metaRow = box(true)
            val statusBadge = label(
                (if (playing) "♫ 播放中 · " else "▶ ") + "${ids.size} 位歌手",
                12f,
                if (playing) colors.onPrimary else tint,
                weight = 600,
                numeric = true,
            ).apply {
                setPadding(dp(9), dp(3), dp(9), dp(3))
                background = if (playing) {
                    RadioGlass.solid(c, red, 99f)
                } else {
                    RadioGlass.badge(c, colors, accent = true)
                }
            }
            metaRow.put(statusBadge, -2)
            if (g.links.isNotEmpty()) {
                val followTag = label("跟随歌单", 11.5f, gray, weight = 500).apply {
                    setPadding(dp(7), dp(3), dp(7), dp(3))
                    background = RadioGlass.badge(c, colors)
                }
                metaRow.addView(followTag, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
            }
            col.put(metaRow)
            r.put(col, 0, -2, 1f)

            val moreBtn = label("•••", 15f, tint, weight = 700).apply {
                gravity = Gravity.CENTER
                background = RadioGlass.button(c, colors, radiusDp = 18f)
                RadioGlass.attachPressScale(this, 0.92f)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    menu(g, it)
                }
            }
            r.put(moreBtn, dp(38), dp(38))
            r.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                launch(g, 5)
            }
            r.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                menu(g, it)
                true
            }
            b.put(r, gap = 11)
        }

        if (app.groups.isNotEmpty()) {
            b.put(label("点卡片立即播放，长按或点右侧按钮展开菜单", 12.5f, muted), gap = 12)
        }
        val statusText = if (app.loading) "正在同步资料库…" else app.status
        b.put(menuCardRow("Apple Music 资料库", statusText, "刷新") { app.sync(); render() }, gap = 10)
        if (app.player.group != null) {
            b.put(
                glassBtn("停止当前自动补歌", destructive = true) {
                    app.player.stop()
                    render()
                },
                gap = 6,
            )
        }
    }

    fun create() {
        newGroup = true
        group = Group()
        tab = 0
        go("pick")
    }

    fun commit() {
        val ids = group.members()
        if (ids.isEmpty() && group.links.isEmpty()) {
            app.toast("请先选歌手")
            return
        }
        group.order.retainAll(ids)
        group.order.addAll(ids)
        if (group.name.isBlank()) {
            val s = ids.mapNotNull { app.people[it]?.name }
            group.name = if (s.isEmpty()) "我的歌手电台" else s.take(2).joinToString(" & ") + (if (s.size > 2) " 等" else "")
        }
        val old = app.groups.indexOfFirst { it.id == group.id }
        if (old < 0) app.groups.add(0, group) else app.groups[old] = group
        app.save()
        if (app.player.group?.id == group.id) app.player.update(group)
        app.ensurePortraitsForGroup(group)
        ids.take(4).mapNotNull { app.people[it] }.forEach { a ->
            app.expand(a) { if (!gone && page == "list") render() }
        }
        go("list")
    }

    fun edit() {
        top("编辑电台", "取消", "完成") { commit() }
        val b = scroll()
        app.ensurePortraitsForGroup(group)

        val iv = ImageView(c).apply {
            elevation = dpF(6f)
        }
        b.put(iv, dp(116), dp(116), gap = 12)
        (iv.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
        app.art.load(iv, app.covers(group), round = false, portraitCrop = group.preferPortraitCover)

        val name = EditText(c).apply {
            isSingleLine = true
            setText(group.name)
            gravity = Gravity.CENTER
            RadioType.applyTitle(this, 18f, ink)
            hint = "电台名称"
            setHintTextColor(muted)
            background = RadioGlass.field(c, colors, focused = false, radiusDp = 15f)
            setPadding(dp(16), dp(11), dp(16), dp(11))
            setOnFocusChangeListener { _, hasFocus ->
                background = RadioGlass.field(c, colors, focused = hasFocus, radiusDp = 15f)
            }
        }
        name.watch { group.name = it.trim() }
        b.put(name, gap = 14)

        b.put(menuCardRow("歌手与播放列表", "${group.members().size} 位歌手 · ${group.links.size} 张同步歌单") { tab = 3; go("pick") }, gap = 8)
        b.put(menuCardRow("歌手权重", "精细倍率滑块 · 占比可视化 · 批量设置") { go("weight") }, gap = 8)
        b.put(
            menuCardRow("作品范围", flags.indices.filter { group.has(it) }.joinToString("、") { flags[it] }) {
                versionsPrior = group.versions
                go("versions")
            },
            gap = 8,
        )
        lateinit var portraitSwitch: AnimatedGlassSwitchRow
        portraitSwitch = AnimatedGlassSwitchRow(
            context = c,
            title = "歌手头像封面优先",
            subtitle = if (group.preferPortraitCover) "优先拼合歌手官方写真，无头像自动回退专辑" else "使用代表专辑封面拼图",
            initialChecked = group.preferPortraitCover,
        ) { on ->
            group.preferPortraitCover = on
            portraitSwitch.updateSubtitle(
                if (on) "优先拼合歌手官方写真，无头像自动回退专辑" else "使用代表专辑封面拼图",
            )
            // Crisp spring scale bounce when toggling cover style without rebuilding the page!
            app.art.load(iv, app.covers(group), round = false, portraitCrop = on)
            iv.animate().cancel()
            iv.scaleX = 0.93f
            iv.scaleY = 0.93f
            iv.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(RadioGlass.springOvershoot)
                .start()
        }
        b.put(portraitSwitch, gap = 8)

        b.put(menuCardRow("本台屏蔽", "${group.blocked.size} 位 · 仅屏蔽主唱") { globalMode = false; go("blocks") }, gap = 14)

        // Freshness control glass card
        val freshCard = box().apply {
            background = RadioGlass.card(c, colors, radiusDp = 18f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val freshHeader = box(true)
        freshHeader.put(label("新鲜度", 15.5f, ink, weight = 600), 0, -2, 1f)
        val freshBadge = label("", 13f, tint, weight = 600, numeric = true).apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = RadioGlass.badge(c, colors, accent = true)
        }
        freshHeader.put(freshBadge, -2)
        freshCard.put(freshHeader, gap = 6)

        val freshPresets = listOf(0 to "熟悉", 50 to "均衡", 100 to "探索", -1 to "随机")
        val presetViews = mutableListOf<TextView>()
        fun updateFreshVisuals() {
            freshBadge.text = if (group.fresh < 0) "完全随机" else "${group.fresh}% 探索"
            presetViews.forEachIndexed { idx, tv ->
                val active = group.fresh == freshPresets[idx].first
                tv.setTextColor(if (active) tint else ink)
                tv.background = RadioGlass.button(c, colors, accent = active, radiusDp = 12f)
            }
        }

        val freshSlider = AnimatedCapsuleSlider(
            context = c,
            minValue = 0,
            maxValue = 100,
            initialValue = group.fresh.coerceAtLeast(0),
            detents = listOf(0, 50, 100),
            anchorValue = 50,
        ) { value, fromUser ->
            if (fromUser) {
                group.fresh = value
                updateFreshVisuals()
            }
        }
        freshCard.put(freshSlider, gap = 8)

        val presetRow = box(true)
        freshPresets.forEachIndexed { idx, (target, caption) ->
            val tv = label(caption, 13f, ink, weight = 500).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(38)
                setPadding(dp(4), dp(6), dp(4), dp(6))
                RadioGlass.attachPressScale(this, 0.96f)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    group.fresh = target
                    freshSlider.setValueAnimated(max(0, target), animated = true, notify = false)
                    updateFreshVisuals()
                }
            }
            presetViews += tv
            presetRow.addView(
                tv,
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                },
            )
        }
        freshCard.put(presetRow, gap = 10)
        freshCard.put(label("保留资料库真实播放次数，优先避免连续重复。", 12f, muted))
        updateFreshVisuals()
        b.put(freshCard, gap = 14)

        b.put(glassBtn("删除电台", destructive = true) { anchor -> remove(group, anchor) }, gap = 8)
    }

    fun versions() {
        val switchRows = mutableListOf<AnimatedGlassSwitchRow>()
        top("作品范围", "取消", "默认") {
            group.versions = 71
            // Smoothly animate every switch to its default state in unison!
            switchRows.forEachIndexed { idx, row ->
                row.setChecked(group.has(idx), animated = true)
            }
        }
        val b = scroll()
        flags.forEachIndexed { i, s ->
            val row = AnimatedGlassSwitchRow(
                context = c,
                title = s,
                subtitle = VERSION_SUBTITLES.getOrElse(i) { "" },
                initialChecked = group.has(i),
            ) { checked ->
                if (checked) {
                    group.versions = group.versions or (1 shl i)
                } else {
                    group.versions = group.versions and (1 shl i).inv()
                }
            }
            switchRows += row
            b.put(row, gap = 8)
        }
        b.put(label("按 Apple Music 曲目署名、标题与专辑版本识别。缺少版本或客串元数据时可能漏判。", 12.5f, muted), gap = 12)
        root.put(primaryBtn("完成") { go("edit") }, -1, dp(50))
    }

    fun EditText.watch(fn: (String) -> Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                fn(s?.toString().orEmpty())
            }
        })
    }

    private fun playlistSortButtonLabel(): String = when (app.playlistSort) {
        PlaylistSortMode.FOLLOW_AM -> "跟随 AM (${app.amPlaylistSortLabel}) ▾"
        else -> "${app.playlistSort.label} ▾"
    }

    fun picker() {
        val title = when (page) {
            "weight" -> "歌手权重"
            "blocks" -> if (globalMode) "全局屏蔽" else "本台屏蔽"
            "pickerList" -> "歌单歌手"
            else -> "选择歌手"
        }
        top(title, "‹ 返回", if (page == "weight") "等权" else "完成") { anchor ->
            when (page) {
                "pick" -> if (newGroup) commit() else go("edit")
                "weight" -> RadioDialogMotion.from(anchor) {
                    RadioDialogs.showConfirmBubble(
                        context = c,
                        title = "重置全部权重",
                        message = "所有歌手将恢复为默认 1× 等权分布。",
                        confirmLabel = "恢复 1×",
                        backdropWindow = currentWindow(),
                        track = ::trackDialog,
                    ) {
                        group.weights.clear()
                        refreshResults()
                    }
                }
                "pickerList" -> {
                    val p = app.playlists.find { it.id == syncPid } ?: return@top
                    if (checkIds.isEmpty()) {
                        group.links.remove(syncPid)
                    } else {
                        group.links[syncPid] = Follow(syncPid, p.title, followAll, checkIds.toMutableSet(), checkIds.toMutableSet())
                        group.removed.removeAll(checkIds)
                    }
                    tab = 1
                    go("pick")
                }
                else -> back()
            }
        }

        // Styled Lyrics-like glass search bar with search glyph & clear button
        val searchWrap = box(true).apply {
            background = RadioGlass.field(c, colors, focused = false, radiusDp = 14f)
            setPadding(dp(12), 0, dp(8), 0)
        }
        searchWrap.put(label("⌕", 18f, muted, weight = 500).apply { gravity = Gravity.CENTER }, dp(22), dp(22))
        val clearBtn = label("✕", 13f, muted, weight = 600).apply {
            gravity = Gravity.CENTER
            visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
            background = RadioGlass.badge(c, colors)
            RadioGlass.attachPressScale(this, 0.9f)
            isClickable = true
            isFocusable = true
        }
        val search = EditText(c).apply {
            background = null
            setPadding(dp(8), 0, dp(8), 0)
            RadioType.applyBody(this, 14.5f, ink)
            setHintTextColor(muted)
            isSingleLine = true
            hint = if (page == "pick" && tab == 1) "搜索播放列表" else if (page == "pick" && tab == 0) "搜索资料库或 Apple Music 歌手" else "搜索歌手"
            setText(q)
            setOnFocusChangeListener { _, hasFocus ->
                searchWrap.background = RadioGlass.field(c, colors, focused = hasFocus, radiusDp = 14f)
            }
        }
        clearBtn.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            search.setText("")
        }
        searchWrap.put(search, 0, dp(44), 1f)
        searchWrap.put(clearBtn, dp(24), dp(24))
        pickSearchBox = search
        pickSearchClear = clearBtn
        search.watch { text ->
            clearBtn.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            val trimmed = text.trim()
            if (trimmed == q && online.isEmpty() && catalogState.isEmpty()) return@watch
            q = trimmed
            online = emptyList()
            catalogState = ""
            val ver = ++queryVersion
            refreshResults()
            if (q.isNotEmpty() && ((page == "pick" && tab == 0) || page == "blocks")) {
                val term = q
                catalogState = "搜索 Apple Music…"
                updateCount()
                app.main.postDelayed({
                    if (ver == queryVersion && !gone) {
                        app.net.execute {
                            val r = runCatching { app.catalog.search(term) }
                            app.main.post {
                                if (ver == queryVersion && !gone) {
                                    online = r.getOrDefault(emptyList())
                                    online.forEach { a ->
                                        app.register(a)
                                        app.ensurePortrait(a)
                                    }
                                    catalogState = if (r.isFailure) "目录暂不可用" else "在线匹配 ${online.size} 位"
                                    refreshResults()
                                }
                            }
                        }
                    }
                }, 300)
            }
        }
        root.put(searchWrap, -1, dp(44), gap = 10)

        if (page == "pick") {
            val seg = AnimatedSegmentedControl(
                context = c,
                choices = listOf("资料库", "歌单", "常听", "已选"),
                initialSelected = tab,
                accentIndicator = true,
            ) { idx ->
                switchPickTab(idx)
            }
            pickSegmented = seg
            root.put(seg, gap = 8)
        }

        if (page == "pickerList") {
            val plCard = box().apply {
                background = RadioGlass.card(c, colors, radiusDp = 14f)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            plCard.put(label(app.playlists.find { it.id == syncPid }?.title.orEmpty(), 15.5f, ink, weight = 600).apply { short() }, gap = 8)
            val chipsHost = box(true)
            thresholdChipsHost = chipsHost
            fun rebuildThresholdChips() {
                chipsHost.removeAllViews()
                listOf(1, 3, 5, 10).forEachIndexed { idx, limit ->
                    val cView = chip(if (limit == 1) "全部" else "≥ $limit 首", threshold == limit) {
                        threshold = limit
                        rebuildThresholdChips()
                        refreshResults()
                    }.apply {
                        minimumHeight = dp(34)
                        setPadding(dp(10), dp(5), dp(10), dp(5))
                    }
                    chipsHost.addView(
                        cView,
                        LinearLayout.LayoutParams(0, -2, 1f).apply {
                            if (idx > 0) marginStart = dp(6)
                        },
                    )
                }
            }
            rebuildThresholdChips()
            plCard.put(chipsHost)
            root.put(plCard, gap = 8)
        }

        if (page == "weight") {
            val filterRow = box(true)
            weightFilterRow = filterRow
            val sortSeg = AnimatedSegmentedControl(
                context = c,
                choices = listOf("添加顺序", "按权重", "按名称"),
                initialSelected = weightSort,
                accentIndicator = false,
                compact = true,
            ) { idx ->
                weightSort = idx
                refreshResults()
            }
            filterRow.addView(sortSeg, LinearLayout.LayoutParams(0, -2, 1f))
            lateinit var changedChip: TextView
            changedChip = chip("只看调整过", showChanged) {
                showChanged = !showChanged
                changedChip.setTextColor(if (showChanged) tint else ink)
                changedChip.background = RadioGlass.button(c, colors, accent = showChanged, radiusDp = 16f)
                refreshResults()
            }.apply {
                minimumHeight = dp(40)
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }
            filterRow.addView(changedChip, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            root.put(filterRow, gap = 8)
        }

        val toolsHost = box(true)
        pickToolsHost = toolsHost
        root.put(toolsHost, gap = 4)
        rebuildPickerTools()

        count = label("", 12.5f, muted, numeric = true)
        root.put(count!!, gap = 6)

        resultsHost = box().apply { gravity = Gravity.TOP }
        root.put(resultsHost!!, -1, 0, 1f)

        footer = primaryBtn("") { anchor ->
            when (page) {
                "pick" -> if (newGroup) commit() else go("edit")
                "pickerList" -> {
                    val p = app.playlists.find { it.id == syncPid } ?: return@primaryBtn
                    if (checkIds.isEmpty()) {
                        group.links.remove(syncPid)
                    } else {
                        group.links[syncPid] = Follow(syncPid, p.title, followAll, checkIds.toMutableSet(), checkIds.toMutableSet())
                        group.removed.removeAll(checkIds)
                    }
                    tab = 1
                    go("pick")
                }
                "weight" -> if (selected.isNotEmpty()) adjust(selected.toSet(), anchor) else go("edit")
                else -> back()
            }
        }
        root.put(footer!!, -1, dp(50))
        (footer!!.layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
        refreshResults()
    }

    private fun rebuildPickerTools() {
        val tools = pickToolsHost ?: return
        tools.removeAllViews()
        if (page == "pick" && tab == 1) {
            tools.put(label("播放列表排序", 13f, gray, weight = 500), 0, -2, 1f)
            val modes = PlaylistSortMode.entries
            val choiceItems = modes.map { m ->
                when (m) {
                    PlaylistSortMode.FOLLOW_AM -> RadioDialogs.ChoiceItem(
                        title = "跟随 Apple Music",
                        subtitle = "当前同步外部排序：${app.amPlaylistSortLabel}",
                    )
                    PlaylistSortMode.RECENTLY_ADDED -> RadioDialogs.ChoiceItem(m.label, "按歌单加入时间倒序")
                    PlaylistSortMode.RECENTLY_UPDATED -> RadioDialogs.ChoiceItem(m.label, "按最近编辑或更新倒序")
                    PlaylistSortMode.TRACK_COUNT -> RadioDialogs.ChoiceItem(m.label, "按歌单曲目数从多到少")
                    PlaylistSortMode.TITLE -> RadioDialogs.ChoiceItem(m.label, "按名称字母顺序")
                }
            }
            tools.put(
                glassBtn(playlistSortButtonLabel(), accent = true, compact = true) { anchor ->
                    RadioDialogMotion.from(anchor) {
                        RadioDialogs.showChoiceBubble(
                            context = c,
                            title = "播放列表排序",
                            subtitle = "可跟随外部 Apple Music 歌单排序或手动指定",
                            choices = choiceItems,
                            selectedIndex = modes.indexOf(app.playlistSort),
                            backdropWindow = currentWindow(),
                            track = ::trackDialog,
                        ) { idx ->
                            app.playlistSort = modes[idx]
                            app.save()
                            rebuildPickerTools()
                            refreshResults()
                        }
                    }
                },
                -2,
            )
        } else {
            if (page != "blocks") {
                tools.put(textAction("全选") { bulk(true) }, -2)
                tools.put(textAction("反选") { bulk(false) }, -2)
            }
            tools.put(View(c), 0, 1, 1f)
            if (page != "weight") {
                val sortTitles = listOf("收录数", "听歌频率", "名称 A–Z", "最近添加")
                val sortChoices = listOf(
                    RadioDialogs.ChoiceItem("收录数", "按资料库或歌单收录曲目数降序"),
                    RadioDialogs.ChoiceItem("听歌频率", "按历史累计播放次数降序"),
                    RadioDialogs.ChoiceItem("名称 A–Z", "按歌手名称字母顺序"),
                    RadioDialogs.ChoiceItem(
                        "最近添加",
                        if (page == "pickerList") "按歌曲最近加入本歌单的顺序" else "按歌曲最近加入资料库的时间",
                    ),
                )
                tools.put(
                    glassBtn(sortTitles[app.sort] + " ▾", accent = true, compact = true) { anchor ->
                        RadioDialogMotion.from(anchor) {
                            RadioDialogs.showChoiceBubble(
                                context = c,
                                title = "歌手排序方式",
                                choices = sortChoices,
                                selectedIndex = app.sort,
                                backdropWindow = currentWindow(),
                                track = ::trackDialog,
                            ) { idx ->
                                app.sort = idx
                                app.save()
                                rebuildPickerTools()
                                refreshResults()
                            }
                        }
                    },
                    -2,
                )
                val gapView = View(c)
                tools.put(gapView, dp(6), dp(1))
                tools.put(
                    glassBtn(if (app.grid) "☰" else "▦", compact = true) {
                        app.grid = !app.grid
                        app.save()
                        rebuildPickerTools()
                        refreshResults()
                    }.apply {
                        textSize = 18f
                        minWidth = dp(38)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                    },
                    -2,
                )
            } else {
                tools.put(
                    glassBtn("批量调整", accent = true, compact = true) { anchor ->
                        adjust(selected.toSet(), anchor)
                    },
                    -2,
                )
            }
        }
    }

    fun bulk(all: Boolean) {
        val before = group.members()
        for (a in showing) choose(a, all || !picked(a.id, before))
        if (page == "pickerList") followAll = all && threshold == 1 && q.isEmpty()
        refreshResults()
    }

    fun picked(id: String, before: Set<String> = group.members()): Boolean = when (page) {
        "pickerList" -> id in checkIds
        "blocks" -> id in (if (globalMode) app.global else group.blocked)
        "weight" -> id in selected
        else -> id in before
    }

    fun choose(a: Artist, on: Boolean) {
        val id = a.id
        val target = when (page) {
            "pickerList" -> {
                followAll = false
                checkIds
            }
            "weight" -> selected
            "blocks" -> if (globalMode) app.global else group.blocked
            else -> {
                group.select(id, on)
                return
            }
        }
        if (on) target.add(id) else target.remove(id)
        if (page == "blocks" && globalMode) {
            app.save()
            app.player.group?.let { app.player.changed(it) }
        }
    }

    fun updateCount() {
        val size = group.members().size
        count?.text = when (page) {
            "pickerList" -> {
                val base = if (followAll) "跟随歌单全部增删" else "只同步勾选的歌手 · 已选 ${checkIds.size} 位"
                if (app.sort == 3) "$base · 按本歌单最近加入歌曲排序" else base
            }
            "weight" -> "点右侧倍率徽章精调 · 勾选多位可批量设置"
            "blocks" -> "勾选屏蔽主唱 · 客串演唱保留  $catalogState"
            else -> when {
                tab == 1 -> "点歌单挑选，点右侧全选并同步 · ${app.playlists.size} 张"
                app.loading -> "正在读取…"
                catalogState.isNotEmpty() -> catalogState
                else -> "显示 ${showing.size} 位 · 长按滑动连续选择"
            }
        }
        footer?.text = when (page) {
            "pickerList" -> if (checkIds.isEmpty()) "移除该来源" else "加入 ${checkIds.size} 位歌手"
            "weight" -> if (selected.isEmpty()) "完成调整" else "批量调整 ${selected.size} 位歌手"
            "blocks" -> "完成 · 已屏蔽 ${(if (globalMode) app.global else group.blocked).size} 位"
            else -> (if (newGroup) "创建电台" else "确认选择") + " · $size 位歌手"
        }
    }

    fun openPlaylist(p: Playlist, all: Boolean) {
        fun apply(t: List<Track>) {
            if (t.isEmpty()) {
                app.toast("该歌单暂未读到歌曲")
                return
            }
            val ids = t.map { it.aid }.toSet()
            if (all) {
                if (group.links[p.id]?.all == true) {
                    group.links.remove(p.id)
                } else {
                    group.links[p.id] = Follow(p.id, p.title, true, linkedSetOf(), ids.toMutableSet())
                    group.removed.removeAll(ids)
                }
                refreshResults()
            } else {
                syncPid = p.id
                subRows = t
                threshold = 1
                followAll = group.links[p.id]?.all == true
                checkIds = LinkedHashSet(group.links[p.id]?.last.orEmpty() - group.removed)
                go("pickerList")
            }
        }
        app.lists[p.id]?.let { apply(it); return }
        count?.text = "正在读取 ${p.title}…"
        val token = ++queryVersion
        app.loadPlaylistTracks(p) { data ->
            if (!gone && token == queryVersion) {
                data.onSuccess { apply(it) }
                    .onFailure { count?.text = "歌单读取失败 ${it.javaClass.simpleName}" }
            }
        }
    }

    fun refreshResults() {
        val host = resultsHost ?: return
        host.removeAllViews()
        activeAdapter = null
        if (page == "pick" && tab == 1) {
            val sc = ScrollView(c).apply {
                isVerticalScrollBarEnabled = false
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(14))
            }
            val b = box()
            sc.addView(b)
            host.put(sc, -1, -1)
            val orderedPlaylists = sortPlaylists(app.playlists, app.playlistSort, q) { pid, c -> app.lists[pid]?.size ?: c }
            for (p in orderedPlaylists) {
                app.ensurePlaylistHydrated(p)
                val link = group.links[p.id]
                val syncedAll = link?.all == true
                val row = box(true).apply {
                    background = RadioGlass.button(c, colors, accent = syncedAll, radiusDp = 15f)
                    RadioGlass.attachPressScale(this, 0.985f)
                    setPadding(dp(10), dp(9), dp(10), dp(9))
                    minimumHeight = dp(66)
                    isClickable = true
                    isFocusable = true
                }
                val iv = ImageView(c)
                row.put(iv, dp(48), dp(48))
                app.art.load(iv, p.effectiveCovers, round = false, portraitCrop = false)
                val name = label(p.title, 15f, ink, weight = 600).apply { short() }
                val col = box().apply { setPadding(dp(11), 0, dp(8), 0) }
                col.put(name, gap = 3)
                val trackCount = app.lists[p.id]?.size ?: p.count
                val countLabel = if (trackCount == 0 && p.globalId.startsWith("pl.") && app.isPlaylistHydrating(p.id)) {
                    "正在加载歌曲与封面…"
                } else {
                    "$trackCount 首"
                }
                col.put(
                    label(
                        countLabel + (link?.let { " · 已选 ${it.last.size} 位" } ?: ""),
                        12.5f,
                        if (syncedAll) tint else gray,
                        numeric = true,
                    ).apply { short() },
                )
                row.put(col, 0, -2, 1f)
                row.put(
                    glassBtn(if (syncedAll) "✓ 全部" else "全选", accent = syncedAll, compact = true) {
                        openPlaylist(p, true)
                    }.apply { minWidth = dp(62) },
                    -2,
                )
                row.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    openPlaylist(p, false)
                }
                b.put(row, gap = 7)
            }
            if (b.childCount == 0) {
                b.put(label(if (app.loading) "读取中…" else "未找到歌单 · ${app.status}", 14f, gray))
            }
            updateCount()
            return
        }

        val members = group.members()
        val raw = when (page) {
            "pickerList" -> artistsFromPlaylist(subRows)
                .filter { it.count >= threshold }
                .map { a ->
                    val known = app.people[a.id]
                    if (known != null) a.copy(portrait = known.portrait, plays = maxOf(a.plays, known.plays)) else a
                }
            "weight" -> (group.order + members).filter { it in members && (!showChanged || group.wt(it) != 100) }
                .mapNotNull { app.people[it] }
            "blocks" -> app.people.values.toList()
            else -> when (tab) {
                3 -> members.mapNotNull { app.people[it] }
                2 -> app.people.values.filter { it.plays > 0 || app.songs[it.id].orEmpty().any { t -> t.id in app.played } }
                else -> artists(app.lib).map { a ->
                    val known = app.people[a.id]
                    if (known != null) a.copy(portrait = known.portrait, added = maxOf(a.added, known.added), plays = maxOf(a.plays, known.plays)) else a
                }
            }
        }

        val sorted = sortArtistsList(
            raw = raw,
            sortMode = app.sort,
            query = q,
            weightMode = page == "weight",
            weightSort = weightSort,
            weightFn = { group.wt(it) },
            pinCheckedFirst = page == "blocks",
            isCheckedFn = { picked(it) },
        )
        showing = (sorted + online).distinctBy { it.id }
        updateCount()
        if (showing.isEmpty()) {
            host.put(
                label(
                    when {
                        app.loading -> "正在读取资料库…"
                        q.isNotEmpty() -> "没有匹配的歌手"
                        page == "weight" -> "没有符合条件的歌手"
                        tab == 0 -> "${app.status}\n也可在上方直接搜索歌手"
                        else -> "还没有记录"
                    },
                    14.5f,
                    gray,
                ).apply { setPadding(dp(4), dp(14), dp(4), dp(14)) },
            )
            return
        }

        val isGrid = app.grid && page != "weight"
        val showWeightBtn = !isGrid && page == "weight"
        val view = GridView(c).apply {
            numColumns = if (isGrid) 3 else 1
            verticalSpacing = dp(if (isGrid) 6 else 5)
            horizontalSpacing = dp(6)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(14))
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        }
        val sum = members.sumOf { group.wt(it) }.coerceAtLeast(1)
        val checked = members.toMutableSet()

        fun createCell(): ArtistCellHolder {
            val row = box(!isGrid).apply {
                gravity = if (isGrid) Gravity.CENTER else Gravity.CENTER_VERTICAL
                setPadding(dp(if (isGrid) 6 else 10), dp(8), dp(if (isGrid) 6 else 10), dp(8))
                minimumHeight = dp(if (isGrid) 108 else 64)
            }
            val image = ImageView(c)
            val size = dp(if (isGrid) 68 else 46)
            row.put(image, size, size)
            val col = box().apply {
                if (!isGrid) setPadding(dp(11), 0, dp(8), 0)
                else setPadding(0, dp(6), 0, 0)
            }
            val titleTv = label("", if (isGrid) 13f else 15f, ink, weight = 600).apply {
                short()
                if (isGrid) gravity = Gravity.CENTER
            }
            val infoTv = label("", 12f, gray, numeric = true).apply {
                short()
                if (isGrid) gravity = Gravity.CENTER
            }
            col.put(titleTv, gap = 2)
            col.put(infoTv)
            var wBar: WeightMiniBar? = null
            var wBtn: TextView? = null
            var markCircle: CheckCircleView? = null
            if (isGrid) {
                row.put(col)
            } else {
                if (showWeightBtn) {
                    wBar = WeightMiniBar(c)
                    col.addView(wBar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(5) })
                }
                row.put(col, 0, -2, 1f)
                if (showWeightBtn) {
                    wBtn = label("", 13.5f, tint, weight = 600, numeric = true).apply {
                        gravity = Gravity.CENTER
                        minWidth = dp(60)
                        minimumHeight = dp(36)
                        setPadding(dp(10), dp(5), dp(10), dp(5))
                        RadioGlass.attachPressScale(this, 0.94f)
                        isFocusable = false
                        isClickable = true
                    }
                    row.addView(wBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
                }
                markCircle = CheckCircleView(c)
                row.put(markCircle, dp(24), dp(24))
            }
            val holder = ArtistCellHolder(isGrid, showWeightBtn, row, image, titleTv, infoTv, wBar, wBtn, markCircle)
            row.tag = holder
            return holder
        }

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = showing.size
            override fun getItem(i: Int): Any = showing[i]
            override fun getItemId(i: Int): Long = i.toLong()
            override fun getView(i: Int, convertView: View?, p: ViewGroup): View {
                val existing = convertView?.tag as? ArtistCellHolder
                val holder = if (existing != null && existing.isGrid == isGrid && existing.showWeightBtn == showWeightBtn) {
                    existing
                } else {
                    createCell()
                }
                val a = app.people[showing[i].id] ?: showing[i]
                val yes = picked(a.id, checked)
                holder.container.background = if (yes) {
                    RadioGlass.solid(
                        c,
                        if (dark) 0x2AE8345C else 0x1AE0294E,
                        14f,
                        if (dark) 0x58FF7A93 else 0x3EC91D40,
                    )
                } else {
                    RadioGlass.solid(
                        c,
                        if (dark) 0x10FFFFFF else 0x80FFFFFF.toInt(),
                        14f,
                        if (dark) 0x14FFFFFF else 0x0E000000,
                    )
                }

                val imgUrl = a.displayArt
                if (a.portrait.isBlank()) app.ensurePortrait(a)
                app.art.load(holder.avatar, listOf(imgUrl), round = true, portraitCrop = a.portrait.isNotBlank())

                holder.title.text = (if (isGrid && yes) "✓ " else "") + a.name
                holder.title.setTextColor(if (isGrid && yes) tint else ink)
                val wt = group.wt(a.id)
                val sharePct = 100.0 * wt / sum
                holder.info.text = when {
                    page == "weight" -> "预计占比 ${String.format(Locale.US, "%.1f", sharePct)}%"
                    a.count > 0 -> "${a.count} 首" + (if (a.plays > 0) " · 播放 ${a.plays} 次" else "")
                    else -> "Apple Music"
                }
                holder.weightBar?.bind((sharePct / 100.0).toFloat(), weightTier(wt))
                holder.weightBtn?.apply {
                    val tier = weightTier(wt)
                    text = formatWeightMult(wt)
                    setTextColor(
                        when (tier) {
                            WeightTier.HIGH -> tint
                            WeightTier.LOW -> colors.coolAccent
                            WeightTier.NORMAL -> ink
                        },
                    )
                    background = RadioGlass.badge(c, colors, accent = tier == WeightTier.HIGH, cool = tier == WeightTier.LOW)
                    setOnClickListener { btnView ->
                        btnView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        adjust(setOf(a.id), btnView)
                    }
                }
                holder.checkCircle?.checked = yes
                return holder.container
            }
        }
        activeAdapter = adapter
        view.adapter = adapter
        fun mark(i: Int, on: Boolean) {
            if (i !in showing.indices) return
            val a = showing[i]
            choose(a, on)
            if (on) checked += a.id else checked -= a.id
            updateCount()
            adapter.notifyDataSetChanged()
        }
        view.setOnItemClickListener { _, v, i, _ ->
            v?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            mark(i, !picked(showing[i].id, checked))
        }
        var drag = -1
        var target = false
        view.setOnItemLongClickListener { _, v, i, _ ->
            if (page == "blocks") return@setOnItemLongClickListener false
            v?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            drag = i
            target = !picked(showing[i].id, checked)
            mark(i, target)
            true
        }
        view.setOnTouchListener { _, e ->
            if (drag < 0) {
                false
            } else {
                val i = view.pointToPosition(e.x.toInt(), e.y.toInt())
                if (i >= 0 && drag != i) {
                    for (j in min(drag, i)..max(drag, i)) mark(j, target)
                    drag = i
                }
                if (e.actionMasked == MotionEvent.ACTION_MOVE) {
                    if (e.y < dp(28)) view.smoothScrollBy(-dp(48), 130)
                    if (e.y > view.height - dp(28)) view.smoothScrollBy(dp(48), 130)
                }
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) drag = -1
                true
            }
        }
        host.put(view, -1, -1)
    }

    fun mult(v: Int): String = formatWeightMult(v)

    /**
     * Frosted Glass Weight Adjuster Bubble:
     * - Click-origin reveal & container-morph close from tapped weight badge or batch button
     * - Animated hero multiplier readout with scale pop, color shift, & smooth numeric roll
     * - Live animated `WeightShareBar` comparing selected artist(s) share vs other artists
     * - Logarithmic `AnimatedCapsuleSlider` with evenly spaced `0.25× / 0.5× / 1× / 2× / 4×` detents (`1×` dead-center!)
     * - Equal-width glass preset buttons synchronized smoothly with the slider
     */
    fun adjust(ids: Set<String>, anchor: View? = null) {
        if (ids.isEmpty()) {
            app.toast("先选择要调整的歌手")
            return
        }
        val other = (group.members() - ids).sumOf { group.wt(it) }
        var currentWeight = group.wt(ids.first())
        var displayedWeight = currentWeight
        var lastTier = weightTier(currentWeight)
        var rollAnimator: ValueAnimator? = null

        val body = RadioDialogs.bubbleBody(c)

        // Header row with circular artist portrait (for single artist) + title + subtitle
        val header = box(true)
        if (ids.size == 1) {
            val single = app.people[ids.first()]
            if (single != null) {
                val avatar = ImageView(c)
                header.addView(avatar, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(12) })
                app.art.load(avatar, listOf(single.displayArt), round = true, portraitCrop = single.portrait.isNotBlank())
            }
        }
        val titleCol = box()
        titleCol.put(
            label(
                if (ids.size == 1) app.people[ids.first()]?.name ?: "调整权重" else "批量调整 ${ids.size} 位歌手",
                18.5f,
                ink,
                weight = 700,
            ).apply { short() },
            gap = 2,
        )
        titleCol.put(
            label(
                if (ids.size == 1) "单独调节在电台中的出现频率" else "将统一设为相同的出现倍率",
                12.5f,
                gray,
            ),
        )
        header.put(titleCol, 0, -2, 1f)
        body.put(header, gap = 14)

        // Hero Multiplier + Live Proportion Card
        val heroCard = box().apply {
            background = RadioGlass.card(c, colors, radiusDp = 16f, onFrost = true)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val metricRow = box(true)
        val multHero = label(formatWeightMult(currentWeight), 34f, ink, weight = 700, numeric = true)
        val tierPill = label(lastTier.label, 12f, tint, weight = 600).apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        metricRow.put(multHero, 0, -2, 1f)
        metricRow.put(tierPill, -2)
        heroCard.put(metricRow, gap = 10)

        val shareBar = WeightShareBar(c, (weightSharePercent(currentWeight, ids.size, other) * ids.size / 100.0).toFloat())
        heroCard.put(shareBar, -1, dp(10), gap = 8)

        val shareRow = box(true)
        val shareLeft = label("", 12.5f, tint, weight = 600, numeric = true)
        val shareRight = label("", 12f, muted, weight = 500, numeric = true).apply { gravity = Gravity.END }
        shareRow.put(shareLeft, 0, -2, 1f)
        shareRow.put(shareRight, -2)
        heroCard.put(shareRow)
        body.put(heroCard, gap = 12)

        val presets = listOf(25, 50, 100, 200, 400)
        val presetViews = mutableListOf<TextView>()

        fun paintHero(w: Int, animatePop: Boolean, animateBar: Boolean) {
            displayedWeight = w
            val tier = weightTier(w)
            val perPct = weightSharePercent(w, ids.size, other)
            val totalSelectedPct = (perPct * ids.size).coerceAtMost(100.0)
            val restPct = (100.0 - totalSelectedPct).coerceAtLeast(0.0)
            val accentCol = when (tier) {
                WeightTier.LOW -> colors.coolAccent
                WeightTier.NORMAL -> ink
                WeightTier.HIGH -> tint
            }
            multHero.text = formatWeightMult(w)
            multHero.setTextColor(accentCol)
            tierPill.text = tier.label
            tierPill.setTextColor(when (tier) {
                WeightTier.LOW -> colors.coolAccent
                WeightTier.NORMAL -> gray
                WeightTier.HIGH -> tint
            })
            tierPill.background = RadioGlass.badge(c, colors, accent = tier == WeightTier.HIGH, cool = tier == WeightTier.LOW)
            shareLeft.setTextColor(if (tier == WeightTier.LOW) colors.coolAccent else tint)
            shareLeft.text = if (ids.size == 1) {
                "预计占比 ${String.format(Locale.US, "%.1f%%", perPct)}"
            } else {
                "每位 ${String.format(Locale.US, "%.1f%%", perPct)} · 共 ${String.format(Locale.US, "%.1f%%", totalSelectedPct)}"
            }
            shareRight.text = "其余 ${String.format(Locale.US, "%.1f%%", restPct)}"
            shareBar.setShare((totalSelectedPct / 100.0).toFloat(), tier, animated = animateBar)

            presetViews.forEachIndexed { idx, tv ->
                val active = currentWeight == presets[idx]
                tv.setTextColor(if (active) tint else ink)
                tv.background = RadioGlass.button(c, colors, accent = active, onFrost = true, radiusDp = 12f)
            }

            if (animatePop || tier != lastTier) {
                lastTier = tier
                multHero.animate().cancel()
                multHero.pivotX = 0f
                multHero.pivotY = multHero.height * 0.5f
                multHero.scaleX = 1.07f
                multHero.scaleY = 1.07f
                multHero.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(180L)
                    .setInterpolator(RadioGlass.springOvershoot)
                    .start()
            }
        }

        val weightSlider = AnimatedCapsuleSlider(
            context = c,
            minValue = 0,
            maxValue = 200,
            initialValue = logPosFromWeight(currentWeight),
            detents = listOf(0, 50, 100, 150, 200),
            anchorValue = 100,
        ) { pos, fromUser ->
            if (fromUser) {
                rollAnimator?.cancel()
                val nextW = weightFromLogPos(pos)
                if (nextW != currentWeight) {
                    val hitCenter = nextW == 100
                    currentWeight = nextW
                    paintHero(nextW, animatePop = hitCenter, animateBar = false)
                }
            }
        }
        body.put(weightSlider, gap = 2)

        // Evenly spaced scale ticks aligned with 0 / 25 / 50 / 75 / 100 detents
        val scaleLabels = box(true).apply { setPadding(dp(4), 0, dp(4), 0) }
        listOf("0.25×", "0.5×", "1×", "2×", "4×").forEachIndexed { idx, txt ->
            val tv = label(txt, 11f, if (idx == 2) tint else muted, weight = if (idx == 2) 600 else 500, numeric = true).apply {
                gravity = when (idx) {
                    0 -> Gravity.START
                    4 -> Gravity.END
                    else -> Gravity.CENTER
                }
            }
            scaleLabels.put(tv, 0, -2, 1f)
        }
        body.put(scaleLabels, gap = 12)

        // 5 equal-width preset pills with smooth rolling multiplier + slider glide
        val presetRow = box(true)
        presets.forEachIndexed { idx, presetWeight ->
            val tv = label(formatWeightMult(presetWeight), 13f, ink, weight = 600, numeric = true).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(40)
                setPadding(dp(2), dp(6), dp(2), dp(6))
                RadioGlass.attachPressScale(this, 0.94f)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(
                        if (presetWeight == 100) HapticFeedbackConstants.CONTEXT_CLICK else HapticFeedbackConstants.CLOCK_TICK,
                    )
                    val startW = displayedWeight
                    currentWeight = presetWeight
                    weightSlider.setValueAnimated(logPosFromWeight(presetWeight), animated = true, notify = false)
                    rollAnimator?.cancel()
                    if (ValueAnimator.areAnimatorsEnabled() && startW != presetWeight) {
                        rollAnimator = ValueAnimator.ofInt(startW, presetWeight).apply {
                            duration = 230L
                            interpolator = RadioGlass.easeOut
                            addUpdateListener { anim ->
                                val stepW = (((anim.animatedValue as Int) / 5.0).roundToInt() * 5).coerceIn(25, 400)
                                paintHero(stepW, animatePop = false, animateBar = false)
                            }
                            addListener(object : android.animation.AnimatorListenerAdapter() {
                                override fun onAnimationEnd(animation: android.animation.Animator) {
                                    paintHero(presetWeight, animatePop = true, animateBar = true)
                                }
                            })
                            start()
                        }
                    } else {
                        paintHero(presetWeight, animatePop = true, animateBar = true)
                    }
                }
            }
            presetViews += tv
            presetRow.addView(
                tv,
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                },
            )
        }
        body.put(presetRow, gap = 12)
        body.put(label("默认 1×。其余歌手倍率不变，实际出歌比例随曲目池微调。", 12f, muted), gap = 16)

        paintHero(currentWeight, animatePop = false, animateBar = false)

        RadioDialogMotion.from(anchor) {
            val dialog = RadioDialogs.createBubbleDialog(
                context = c,
                body = body,
                backdropWindow = currentWindow(),
                compact = false,
                track = ::trackDialog,
            )
            dialog.setOnDismissListener {
                rollAnimator?.cancel()
                rollAnimator = null
            }
            val cancelBtn = RadioDialogs.bubbleButton(c, "取消") { dialog.dismiss() }
            val applyBtn = RadioDialogs.bubbleButton(c, "应用", filled = true) {
                ids.forEach { group.weights[it] = currentWeight }
                selected.clear()
                dialog.dismiss()
                refreshResults()
            }
            body.put(RadioDialogs.pairedActions(c, cancelBtn, applyBtn))
            dialog.show()
        }
    }
}
