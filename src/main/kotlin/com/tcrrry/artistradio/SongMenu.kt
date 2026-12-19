package com.tcrrry.artistradio

import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.amenhancer.plugin.api.PluginObservation
import dev.amenhancer.plugin.api.PluginObserver
import dev.amenhancer.plugin.api.PluginRegistration

internal class SongMenu(val app: ArtistRadio) {
    fun attach(out: MutableList<PluginRegistration>) {
        val type = app.host.hostClassLoader.loadClass("com.apple.android.music.common.actionsheet.ActionSheetDialogFragment")
        val method = type.getDeclaredMethod("onViewCreated", View::class.java, Bundle::class.java)
        out += app.host.hooks.observe(method, object : PluginObserver {
            override fun after(c: PluginObservation) {
                runCatching {
                    val view = c.arguments?.firstOrNull() as? View ?: return
                    val id = view.resources.getIdentifier("action_sheet_coordinator", "id", app.host.hostPackageName)
                    val frame = view.findViewById<ViewGroup>(id) ?: return
                    fun field(o: Any?, k: String): Any? =
                        runCatching { o?.javaClass?.getDeclaredField(k)?.apply { isAccessible = true }?.get(o) }.getOrNull()
                    var song = field(field(field(c.receiver, "b"), "d"), "b") ?: return
                    repeat(3) { field(song, "item")?.let { song = it } }
                    val tid = sequenceOf("getSubscriptionStoreId", "getId", "getReportingAdamId")
                        .map { value(song, it) }.firstOrNull(::valid) ?: return
                    val artist = resolveArtistFromHostSong(song, tid) ?: return
                    if (frame.findViewWithTag<View>("tcrrry_artist_radio") != null) return
                    val ctx = view.context
                    val colors = RadioTheme.colors(ctx)
                    val dp = view.resources.displayMetrics.density
                    val pill = TextView(ctx).apply {
                        tag = "tcrrry_artist_radio"
                        text = "♫  歌手电台"
                        RadioType.applyMedium(this, 13.5f, colors.primary)
                        gravity = Gravity.CENTER
                        setPadding((18 * dp).toInt(), (9 * dp).toInt(), (18 * dp).toInt(), (9 * dp).toInt())
                        background = RadioGlass.button(ctx, colors, accent = true, onFrost = true, radiusDp = 22f)
                        elevation = 6f * dp
                        RadioGlass.attachPressScale(this, 0.95f)
                        isClickable = true
                        isFocusable = true
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            show(it, artist, tid)
                        }
                    }
                    frame.addView(
                        pill,
                        FrameLayout.LayoutParams(-2, (40 * dp).toInt(), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                            topMargin = (12 * dp).toInt()
                        },
                    )
                }
            }
        })
    }

    /**
     * Checks BOTH `getArtistId` and `getArtistSubscriptionStoreId` and matches existing
     * registered artists by ID / alias / normalized name so block/weight actions always hit
     * the exact group member without splitting into duplicate `"n:..."` entries.
     */
    private fun resolveArtistFromHostSong(song: Any, tid: String): Artist? {
        val row = app.player.current?.takeIf { it.id == tid }
            ?: app.songs.values.asSequence().flatten().find { it.id == tid }
        if (row != null) {
            app.findArtistByIdOrName(row.aid, row.name)?.let { return it }
        }
        val rawName = value(song, "getArtistName").ifBlank { value(song, "getSubTitle") }
        if (rawName.isBlank()) return null
        val numericAid = sequenceOf("getArtistId", "getArtistSubscriptionStoreId")
            .map { value(song, it) }.firstOrNull(::valid).orEmpty()
        app.findArtistByIdOrName(numericAid, rawName)?.let { return it }
        val finalId = numericAid.ifBlank { "n:" + norm(rawName) }
        return Artist(finalId, rawName, example = tid)
    }

    private fun show(anchor: View, a: Artist, tid: String) {
        val ctx = anchor.context
        val g = app.player.group
        app.register(a)
        app.ensurePortrait(a)

        val currentWeightLabel = g?.let { formatWeightMult(it.wt(a.id)) }
        val subtitle = if (g != null) {
            "当前电台「${g.name}」· 当前倍率 $currentWeightLabel"
        } else {
            "歌手电台 · 快捷操作"
        }

        val actions = mutableListOf<RadioDialogs.ActionItem>()
        actions += RadioDialogs.ActionItem("＋", "添加到其他电台", "加入已有组合或直接新建电台", emphasized = g == null) {
            val gs = app.groups.filter { it !== g }
            val choices = gs.map { station ->
                RadioDialogs.ChoiceItem(
                    title = station.name,
                    subtitle = "${station.active(app.global).size} 位歌手",
                )
            }
            RadioDialogs.showChoiceBubble(
                context = ctx,
                title = "加入电台",
                subtitle = "将「${a.name}」添加到以下电台",
                choices = choices,
                extraAction = "＋ 新建「${a.name}」电台" to {
                    val created = Group().also {
                        it.name = a.name
                        it.select(a.id, true)
                        app.groups.add(0, it)
                    }
                    app.save()
                    app.toast("已创建并加入 ${created.name}")
                },
            ) { idx ->
                val dst = gs.getOrNull(idx) ?: return@showChoiceBubble
                dst.select(a.id, true)
                app.save()
                app.toast("已加入 ${dst.name}")
            }
        }

        if (g != null) {
            val upWeight = (g.wt(a.id) * 2.0).toInt().coerceIn(25, 400)
            val downWeight = (g.wt(a.id) * 0.5).toInt().coerceIn(25, 400)
            actions += RadioDialogs.ActionItem("↑", "提高出现频率", "调整至 ${formatWeightMult(upWeight)}", emphasized = true) {
                g.weights[a.id] = upWeight
                app.save()
                app.player.changed(g)
                app.toast("${a.name} 已提升至 ${formatWeightMult(upWeight)}")
            }
            actions += RadioDialogs.ActionItem("↓", "降低出现频率", "调整至 ${formatWeightMult(downWeight)}") {
                g.weights[a.id] = downWeight
                app.save()
                app.player.changed(g)
                app.toast("${a.name} 已降至 ${formatWeightMult(downWeight)}")
            }
            actions += RadioDialogs.ActionItem("✎", "编辑当前电台", "调整全部歌手、权重与新鲜度") {
                RadioDialogs.presentRadioSheet(ctx, app, editGroup = g)
            }
            actions += RadioDialogs.ActionItem("−", "从当前组合移除", "移出「${g.name}」", destructive = true) {
                g.select(a.id, false)
                app.save()
                app.player.changed(g)
                app.toast("已从 ${g.name} 移除 ${a.name}")
            }
            actions += RadioDialogs.ActionItem("⊘", "仅在本台屏蔽", "「${g.name}」不再播放该主唱", destructive = true) {
                g.blocked.add(a.id)
                app.save()
                app.player.changed(g)
                if (app.player.current?.id == tid) app.player.skip()
                app.toast("已在本台屏蔽 ${a.name}")
            }
        }

        actions += RadioDialogs.ActionItem("✕", "全局屏蔽", "所有歌手电台均屏蔽该主唱", destructive = true) {
            app.global += a.id
            app.save()
            if (g != null) {
                app.player.changed(g)
                if (app.player.current?.id == tid) app.player.skip()
            }
            app.toast("已全局屏蔽 ${a.name}")
        }

        RadioDialogMotion.from(anchor) {
            RadioDialogs.showActionBubble(
                context = ctx,
                title = a.name,
                subtitle = subtitle,
                items = actions,
            )
        }
    }
}
