package com.tcrrry.artistradio

import android.os.Handler
import dev.amenhancer.plugin.api.PluginObservation
import dev.amenhancer.plugin.api.PluginObserver
import dev.amenhancer.plugin.api.PluginRegistration
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

internal data class QueueIdCollection(
    val confirmedIds: List<Long>,
    val idsPending: Boolean,
)

/**
 * Pure JVM-testable before/after set-difference queue ID collector.
 * Never adopts pre-existing queue IDs or unrelated external tracks by songId alone.
 */
internal fun collectNewQueueIds(
    expectedCount: Int,
    maxAttempts: Int = 12,
    pollDelayMs: Long = 60L,
    readNow: () -> List<Long>,
    scheduleNext: (Long, () -> Unit) -> Unit,
    done: (QueueIdCollection) -> Unit,
    attempt: Int = 0,
) {
    val found = readNow().filter { it >= 0L }.distinct()
    if (expectedCount <= 0 || found.size >= expectedCount || attempt >= maxAttempts) {
        done(QueueIdCollection(found, idsPending = found.size < expectedCount))
        return
    }
    scheduleNext(pollDelayMs) {
        collectNewQueueIds(expectedCount, maxAttempts, pollDelayMs, readNow, scheduleNext, done, attempt + 1)
    }
}

internal class Player(val app: ArtistRadio) {
    private val loader get() = app.host.hostClassLoader
    private val pkg = "com.apple.android.music.playback."
    private val api by lazy { loader.loadClass(pkg + "controller.MediaPlayerController") }
    private val provider by lazy { loader.loadClass(pkg + "queue.PlaybackQueueItemProvider") }
    @Volatile private var service = WeakReference<Any>(null)
    private val main = app.main
    @Volatile private var epoch = 0
    private var scheduler = Scheduler()
    var group: Group? = null
        private set
    var current: Track? = null
        private set

    private val offered = mutableMapOf<String, Track>()
    private val owned = mutableSetOf<Long>()
    private val hosts = mutableSetOf<Long>()
    private var pendingExpectedSongIds = setOf<String>()
    private var pendingBeforeIds = setOf<Long>()
    private var pendingCount = 0
    private var last = -1L
    private var acquiring = false
    private var editing = false
    @Volatile private var restore = false
    @Volatile private var restoreSeq = 0L
    @Volatile private var autoWrite = false
    private val updating = AtomicBoolean()
    private val warmedIds = mutableSetOf<String>()

    data class Item(val q: Long, val id: String)
    data class Snap(val now: Item, val items: List<Item>, val index: Int)

    fun attach(reg: MutableList<PluginRegistration>) {
        val type = loader.loadClass("com.apple.android.music.player.MediaPlaybackService")
        for (m in type.declaredMethods.filter { it.name == "onCreate" || it.name == "handleMessage" }) {
            reg += app.host.hooks.observe(m, object : PluginObserver {
                override fun after(c: PluginObservation) {
                    if (service.get() !== c.receiver) {
                        service = WeakReference(c.receiver)
                        probeAccountContext(c.receiver)
                    }
                }
            })
        }
        runCatching {
            val m = loader.loadClass(pkg + "controller.LocalMediaPlayerController")
                .getDeclaredMethod("setContinuousPlaybackState", java.lang.Boolean.TYPE)
            reg += app.host.hooks.observe(m, object : PluginObserver {
                override fun before(c: PluginObservation) {
                    if (!autoWrite) {
                        restoreSeq++
                        restore = false
                    }
                }
            })
        }
    }

    private fun probeAccountContext(svc: Any?) {
        if (svc == null) return
        owner({ ctrl ->
            val ctx = runCatching { call(ctrl, "getMediaPlayerContext") }.getOrNull()
                ?: runCatching { fieldOrNull(ctrl, "mediaPlayerContext") }.getOrNull()
            if (ctx != null) {
                val sf = value(ctx, "getStoreFront")
                val tok = value(ctx, "getMusicUserToken")
                if (sf.isNotEmpty() || tok.isNotEmpty()) {
                    main.post { app.updateAccountContext(sf, tok) }
                }
            }
        })
    }

    private fun field(o: Any, k: String): Any = o.javaClass.getDeclaredField(k).apply { isAccessible = true }.get(o)!!
    private fun fieldOrNull(o: Any, k: String): Any? =
        runCatching { o.javaClass.getDeclaredField(k).apply { isAccessible = true }.get(o) }.getOrNull()

    private fun owner(task: (Any) -> Unit, fail: () -> Unit = {}) {
        val s = service.get() ?: return fail()
        val h = runCatching { field(s, "x") as Handler }.getOrNull() ?: return fail()
        if (!h.post {
                runCatching {
                    val manager = fieldOrNull(s, "M") ?: fieldOrNull(s, "Q") ?: fieldOrNull(s, "P") ?: error("No manager")
                    val ctrl = field(manager, "h")
                    require(loader.loadClass(pkg + "controller.LocalMediaPlayerController").isInstance(ctrl))
                    task(ctrl)
                }.onFailure { main.post { fail() } }
            }
        ) {
            fail()
        }
    }

    private fun ownerHandler(): Handler? {
        val s = service.get() ?: return null
        return runCatching { field(s, "x") as Handler }.getOrNull()
    }

    private fun item(o: Any?): Item = Item(
        q = value(o, "getPlaybackQueueId").toLongOrNull() ?: -1L,
        id = value(call(o, "getItem"), "getSubscriptionStoreId"),
    )

    private fun snapshot(ctrl: Any): Snap {
        val now = item(api.getMethod("getCurrentItem").invoke(ctrl))
        val items = (api.getMethod("getAllQueueItems").invoke(ctrl) as List<*>).map(::item)
        return Snap(now, items, items.indexOfFirst { it.q == now.q })
    }

    private fun auto(ctrl: Any, on: Boolean) {
        autoWrite = true
        try {
            api.getMethod("setContinuousPlaybackState", java.lang.Boolean.TYPE).invoke(ctrl, on)
        } finally {
            autoWrite = false
        }
    }

    private fun write(ctrl: Any, ts: List<Track>, how: Int) {
        val b = loader.loadClass(pkg + "queue.StorePlaybackQueueItemProvider\$Builder")
        val obj = b.getConstructor(Array<String>::class.java).newInstance(ts.map { it.id }.toTypedArray() as Any)
        b.getMethod("startItemIndex", Integer.TYPE).invoke(obj, 0)
        val p = b.getMethod("build").invoke(obj)
        if (how == 5) {
            val state = api.getMethod("getContinuousPlaybackState").invoke(ctrl) as Int
            val on = runCatching {
                loader.loadClass(pkg + "model.ContinuousPlaybackState").getField("ON").getInt(null)
            }.getOrDefault(2)
            if (state == on) {
                auto(ctrl, false)
                restore = true
            }
            api.getMethod("prepare", provider, Integer.TYPE, java.lang.Boolean.TYPE).invoke(ctrl, p, 5, true)
        } else {
            api.getMethod("addQueueItems", provider, Integer.TYPE).invoke(ctrl, p, how)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (group == null || app.stopped) return
            main.postDelayed(this, 2100)
            if (updating.get()) return
            val ver = epoch
            owner({ ctrl ->
                val s = snapshot(ctrl)
                main.post { if (ver == epoch && !updating.get()) checkQueue(s) }
            })
        }
    }

    fun stop() {
        epoch++
        group = null
        current = null
        pendingCount = 0
        pendingExpectedSongIds = emptySet()
        pendingBeforeIds = emptySet()
        main.removeCallbacks(tick)
        updating.set(false)
        acquiring = false
        editing = false
        val expectedSeq = restoreSeq
        if (restore) {
            owner({ ctrl ->
                if (restore && restoreSeq == expectedSeq) {
                    restore = false
                    auto(ctrl, true)
                }
            })
        }
    }

    fun close() = stop()

    fun launch(g: Group, how: Int = 5) {
        if (g.active(app.global).isEmpty()) return app.toast("请先选择未屏蔽的歌手")
        val ver = ++epoch
        updating.set(false)
        editing = false
        acquiring = false
        warmedIds.clear()
        app.toast("正在准备「${g.name}」")
        fun prepare() {
            if (epoch != ver) return
            val ids = g.active(app.global).shuffled()
            val pick = ids.sortedByDescending { g.wt(it) }.take(4).mapNotNull { app.people[it] }
            var waiting = pick.size
            var sent = false
            fun begin(deadline: Boolean = false) {
                if (ver != epoch || sent) return
                val pools = app.pools(g)
                if (pools.isEmpty()) {
                    if (!deadline && waiting > 0) return
                    sent = true
                    app.toast("没有匹配的可播歌曲，请检查网络或作品范围")
                    return
                }
                sent = true
                scheduler = Scheduler()
                val ts = scheduler.next(g, pools, app.played.keys, emptyList(), if (how == 5) 21 else 20)
                submit(g, ts, how, null)
            }
            pick.forEach { a -> app.expand(a) { waiting--; if (waiting == 0) begin() } }
            main.postDelayed({ if (app.pools(g).isNotEmpty()) begin() }, 1600)
            main.postDelayed({ begin(true) }, 13000)
            if (waiting == 0) begin()
        }
        if (g.links.isNotEmpty() && !app.loading) app.sync { prepare() } else prepare()
    }

    private fun submit(g: Group, ts: List<Track>, how: Int, old: Snap?, replaceFuture: Boolean = false) {
        if (ts.isEmpty() || !updating.compareAndSet(false, true)) return
        val ver = epoch
        val oldOwned = owned.toSet()
        val fail = {
            if (epoch == ver) {
                updating.set(false)
                if (old == null) stop()
                app.toast("队列已变化或播放服务未就绪，请先在 AM 播放一首歌")
            }
        }
        owner({ ctrl ->
            if (ver != epoch) return@owner
            val before = snapshot(ctrl)
            if (old != null) check(before.now == old.now && before.items == old.items)
            if (how != 5) check(before.index >= 0)
            if (ver != epoch) return@owner

            val beforeIds = before.items.map { it.q }.filter { it >= 0L }.toSet()
            val targetSongIds = ts.map { it.id }.toSet()
            write(ctrl, ts, how)

            val removedOldIds = mutableSetOf<Long>()
            if (replaceFuture && ver == epoch) {
                val remove = api.getMethod("removeQueueItemWithId", java.lang.Long.TYPE)
                for (i in before.items.drop(before.index + 1).asReversed()) {
                    if (i.q in oldOwned && epoch == ver && item(api.getMethod("getCurrentItem").invoke(ctrl)) == before.now) {
                        remove.invoke(ctrl, i.q)
                        removedOldIds += i.q
                    }
                }
            }

            val h = ownerHandler()
            val finishCommit: (QueueIdCollection) -> Unit = { collected ->
                main.post {
                    if (epoch != ver) return@post
                    if (old == null) {
                        hosts.clear()
                        owned.clear()
                        offered.clear()
                        current = null
                        last = -1L
                        if (how != 5) hosts += beforeIds
                        group = g
                        app.toast("已送入 AM · ${ts.size} 首")
                    } else {
                        owned.removeAll(removedOldIds)
                    }
                    if (replaceFuture) editing = false
                    offered.putAll(ts.associateBy { it.id })
                    owned += collected.confirmedIds
                    pendingBeforeIds = beforeIds + hosts
                    pendingExpectedSongIds = if (collected.idsPending) targetSongIds else emptySet()
                    pendingCount = if (collected.idsPending) (ts.size - collected.confirmedIds.size).coerceAtLeast(0) else 0
                    main.removeCallbacks(tick)
                    main.postDelayed(tick, 950)
                    updating.set(false)
                    if (old == null) warm(g)
                }
            }
            if (h != null) {
                collectNewQueueIds(
                    expectedCount = ts.size,
                    maxAttempts = 12,
                    pollDelayMs = 60L,
                    readNow = {
                        if (ver != epoch) emptyList()
                        else snapshot(ctrl).items.filter { it.q >= 0L && it.q !in beforeIds && it.id in targetSongIds }.map { it.q }
                    },
                    scheduleNext = { delayMs, block -> h.postDelayed(block, delayMs) },
                    done = finishCommit,
                )
            } else {
                val nowFound = snapshot(ctrl).items.filter { it.q >= 0L && it.q !in beforeIds && it.id in targetSongIds }.map { it.q }
                finishCommit(QueueIdCollection(nowFound, nowFound.size < ts.size))
            }
        }, fail)
    }

    private fun warm(g: Group) {
        if (acquiring || group !== g) return
        val nextId = g.active(app.global).firstOrNull { it !in warmedIds } ?: return
        val a = app.people[nextId] ?: run {
            warmedIds += nextId
            return
        }
        acquiring = true
        app.expand(a, deep = true) { ok ->
            acquiring = false
            if (ok) warmedIds += nextId
        }
    }

    fun update(g: Group) {
        if (group?.id == g.id) {
            group = g
            changed(g)
        }
    }

    fun changed(g: Group) {
        if (group !== g) return
        epoch++
        updating.set(false)
        editing = true
        scheduler = Scheduler()
        main.removeCallbacks(tick)
        main.post(tick)
    }

    private fun checkQueue(s: Snap) {
        val g = group ?: return
        if (s.index < 0) {
            if (pendingCount <= 0) stop()
            return
        }
        // Bounded late materialization: ONLY collect remaining expected count from items absent before submit.
        if (pendingCount > 0 && pendingExpectedSongIds.isNotEmpty()) {
            val late = s.items.filter {
                it.q >= 0L && it.q !in owned && it.q !in pendingBeforeIds && it.q !in hosts && it.id in pendingExpectedSongIds
            }
            for (item in late.take(pendingCount)) {
                owned += item.q
                pendingCount = (pendingCount - 1).coerceAtLeast(0)
            }
            if (pendingCount == 0) pendingExpectedSongIds = emptySet()
        }
        if (s.now.q !in owned) {
            if (s.now.q in hosts) {
                current = null
                return
            }
            if (pendingCount <= 0) stop()
            return
        }
        val track = offered[s.now.id] ?: return
        if (!acquiring && g.active(app.global).any { it !in warmedIds }) warm(g)
        if (last != s.now.q) {
            last = s.now.q
            current = track
            g.remember(track)
            app.played[track.id] = System.currentTimeMillis()
            while (app.played.size > 4000) app.played.remove(app.played.keys.first())
            app.save()
        }
        val tail = s.items.drop(s.index + 1)
        val ours = tail.filter { it.q in owned }
        if (!editing && ours.size >= 10) return
        val pools = app.pools(g)
        if (pools.isEmpty()) {
            if (editing) app.toast("当前没有符合新条件的歌曲")
            editing = false
            return
        }
        val queued = if (editing) emptyList() else ours.mapNotNull { offered[it.id] }
        val ts = scheduler.next(
            g = g,
            pools = pools,
            known = app.played.keys,
            queued = queued,
            n = (20 - queued.size).coerceAtLeast(1),
            currentTrack = current,
        )
        submit(g, ts, if (editing) 3 else 2, s, editing)
    }

    fun skip() {
        val qid = last
        owner({ ctrl ->
            if (item(api.getMethod("getCurrentItem").invoke(ctrl)).q == qid) {
                api.getMethod("skipToNextItem").invoke(ctrl)
            }
        })
    }
}
