package com.tcrrry.artistradio

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.PlaybackState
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
 * When the user chooses "Play Next" (3) or "Play Last" (2) while Apple Music's queue is empty,
 * fall back cleanly to immediate playback (5) instead of rejecting the request.
 */
internal fun resolveEffectiveInsertionMode(requestedHow: Int, hasCurrentItem: Boolean): Int =
    if (requestedHow == 5 || !hasCurrentItem) 5 else requestedHow

/**
 * Pure JVM-testable asynchronous retry loop used while cold-booting `MediaPlaybackService`
 * via `MediaBrowser` before submitting a station queue.
 */
internal fun retryAsyncUntilReady(
    maxAttempts: Int,
    delayMs: Long,
    isActive: () -> Boolean,
    attemptOnce: (onNotReady: () -> Unit) -> Unit,
    scheduleNext: (Long, () -> Unit) -> Unit,
    onTimeout: () -> Unit,
    attempt: Int = 0,
) {
    if (!isActive()) return
    attemptOnce {
        if (!isActive()) return@attemptOnce
        if (attempt + 1 >= maxAttempts) {
            onTimeout()
        } else {
            scheduleNext(delayMs) {
                retryAsyncUntilReady(maxAttempts, delayMs, isActive, attemptOnce, scheduleNext, onTimeout, attempt + 1)
            }
        }
    }
}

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
    private val serviceName = "com.apple.android.music.player.MediaPlaybackService"
    private val pkg = "com.apple.android.music.playback."
    private val serviceType by lazy { loader.loadClass(serviceName) }
    private val localControllerType by lazy { loader.loadClass(pkg + "controller.LocalMediaPlayerController") }
    private val api by lazy { loader.loadClass(pkg + "controller.MediaPlayerController") }
    private val provider by lazy { loader.loadClass(pkg + "queue.PlaybackQueueItemProvider") }
    @Volatile private var service = WeakReference<Any>(null)
    @Volatile private var browser: MediaBrowser? = null
    @Volatile private var browserConnecting = false
    @Volatile private var mediaController: MediaController? = null
    @Volatile private var lastObservedPlaying = false
    private var passiveSampleScheduled = false
    private val trackerLock = Any()
    private val listeningTracker = ListeningTracker { tid, key, _, nowMs ->
        app.recordEffectiveListen(tid, key, nowMs)
    }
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

    private val passiveTick = object : Runnable {
        override fun run() {
            if (app.stopped) return
            sampleGlobalPlayback()
            if (lastObservedPlaying) {
                main.postDelayed(this, 2_500L)
            }
        }
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (app.stopped) return
            if (state?.state == PlaybackState.STATE_PLAYING) {
                lastObservedPlaying = true
            }
            schedulePassiveSample(0L)
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            if (app.stopped) return
            schedulePassiveSample(120L)
        }
    }

    private fun schedulePassiveSample(delayMs: Long) {
        if (app.stopped) return
        if (delayMs > 0L && passiveSampleScheduled) return
        passiveSampleScheduled = true
        main.postDelayed({
            passiveSampleScheduled = false
            if (app.stopped) return@postDelayed
            sampleGlobalPlayback()
            if (lastObservedPlaying) {
                main.removeCallbacks(passiveTick)
                main.postDelayed(passiveTick, 2_500L)
            }
        }, delayMs)
    }

    /**
     * Global passive effective-listening sampler: observes ANY song played anywhere in Apple Music
     * (albums, playlists, search, native stations, or Artist Radio) and commits only after genuine
     * continuous listening (>= 30s or >= 40% for short tracks).
     */
    private fun sampleGlobalPlayback() {
        if (app.stopped) return
        owner({ ctrl ->
            val s = findRunningService()
            val facade = s?.let { fieldOrNull(it, "L") }
            val queueItem = runCatching { api.getMethod("getCurrentItem").invoke(ctrl) }.getOrNull()
            val mediaItem = queueItem?.let { call(it, "getItem") }
            val qid = value(queueItem, "getPlaybackQueueId").toLongOrNull() ?: -1L
            val tid = sequenceOf("getSubscriptionStoreId", "getPlaybackStoreId", "getId", "getReportingAdamId")
                .map { value(mediaItem, it) }.firstOrNull(::valid)
                ?: value(mediaItem, "getPersistentId").takeIf { it.isNotEmpty() && it != "0" }?.let { "l:$it" }.orEmpty()
            var title = value(mediaItem, "getTitle")
            var artist = value(mediaItem, "getArtistName").ifBlank { value(mediaItem, "getSubTitle") }
            val isLive = (call(mediaItem, "isLiveRadio") == true) || (call(mediaItem, "isRadioEpisode") == true)
            var posMs = (runCatching { api.getMethod("getCurrentPosition").invoke(ctrl) as? Number }.getOrNull()?.toLong() ?: 0L).coerceAtLeast(0L)
            var durMs = (runCatching { api.getMethod("getDuration").invoke(ctrl) as? Number }.getOrNull()?.toLong()
                ?: value(mediaItem, "getDuration").toLongOrNull()
                ?: 0L).coerceAtLeast(0L)
            val buffering = runCatching { api.getMethod("isBuffering").invoke(ctrl) == true }.getOrDefault(false)
            val facadePlaying = facade?.let { call(it, "isPlaying") == true }
            val mcState = mediaController?.playbackState
            val sessionPlaying = mcState?.state == PlaybackState.STATE_PLAYING
            val playing = facadePlaying ?: sessionPlaying

            if (title.isEmpty() || artist.isEmpty()) {
                val md = mediaController?.metadata
                if (title.isEmpty()) title = md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty().trim()
                if (artist.isEmpty()) artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty().trim()
                if (durMs == 0L) durMs = (md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L).coerceAtLeast(0L)
                if (posMs == 0L && mcState != null) posMs = mcState.position.coerceAtLeast(0L)
            }

            val nowMs = System.currentTimeMillis()
            val sample = PlaybackSample(
                queueId = qid,
                trackId = tid,
                title = title,
                artist = artist,
                positionMs = posMs,
                durationMs = durMs,
                playing = playing,
                buffering = buffering,
                isLive = isLive,
                nowMs = nowMs,
            )
            synchronized(trackerLock) {
                listeningTracker.onSample(sample)
            }
            val active = playing && !isLive
            lastObservedPlaying = active
            if (active) {
                main.post {
                    if (!app.stopped && lastObservedPlaying) {
                        main.removeCallbacks(passiveTick)
                        main.postDelayed(passiveTick, 2_500L)
                    }
                }
            }
        }, fail = {
            // Fallback: if service isn't reachable yet, sample from MediaController directly if connected.
            val mc = mediaController ?: return@owner
            val md = mc.metadata ?: return@owner
            val st = mc.playbackState ?: return@owner
            val title = md.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty().trim()
            val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty().trim()
            val mediaId = md.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty().trim()
            val tid = if (valid(mediaId)) mediaId else ""
            val playing = st.state == PlaybackState.STATE_PLAYING
            val buffering = st.state == PlaybackState.STATE_BUFFERING
            val durMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0L)
            val posMs = st.position.coerceAtLeast(0L)
            synchronized(trackerLock) {
                listeningTracker.onSample(
                    PlaybackSample(
                        queueId = -1L,
                        trackId = tid,
                        title = title,
                        artist = artist,
                        positionMs = posMs,
                        durationMs = durMs,
                        playing = playing,
                        buffering = buffering,
                        isLive = false,
                        nowMs = System.currentTimeMillis(),
                    ),
                )
            }
            lastObservedPlaying = playing
            if (playing) {
                main.removeCallbacks(passiveTick)
                main.postDelayed(passiveTick, 2_500L)
            }
        })
    }

    fun attach(reg: MutableList<PluginRegistration>) {
        val type = serviceType
        for (m in type.declaredMethods.filter { it.name == "onCreate" || it.name == "handleMessage" }) {
            reg += app.host.hooks.observe(m, object : PluginObserver {
                override fun after(c: PluginObservation) {
                    if (service.get() !== c.receiver) {
                        service = WeakReference(c.receiver)
                        probeAccountContext(c.receiver)
                    }
                    schedulePassiveSample(400L)
                }
            })
        }
        runCatching {
            val onDestroy = type.getDeclaredMethod("onDestroy")
            reg += app.host.hooks.observe(onDestroy, object : PluginObserver {
                override fun after(c: PluginObservation) {
                    if (service.get() === c.receiver) {
                        service = WeakReference(null)
                    }
                }
            })
        }
        runCatching {
            val m = localControllerType.getDeclaredMethod("setContinuousPlaybackState", java.lang.Boolean.TYPE)
            reg += app.host.hooks.observe(m, object : PluginObserver {
                override fun before(c: PluginObservation) {
                    if (!autoWrite) {
                        restoreSeq++
                        restore = false
                    }
                }
            })
        }
        // Grab already-running service (hot-enable case) and attach MediaBrowser for cold-start & global passive recording.
        findRunningService()?.let {
            probeAccountContext(it)
            schedulePassiveSample(200L)
        }
        main.post { if (!app.stopped) wakeService() }
    }

    private fun findRunningService(): Any? {
        service.get()?.let { return it }
        return runCatching {
            val thread = Class.forName("android.app.ActivityThread")
            val current = thread.getDeclaredMethod("currentActivityThread").apply { isAccessible = true }.invoke(null) ?: return null
            val services = thread.getDeclaredField("mServices").apply { isAccessible = true }.get(current) as? Map<*, *> ?: return null
            services.values.firstOrNull { serviceType.isInstance(it) }?.also { found ->
                service = WeakReference(found)
            }
        }.getOrNull()
    }

    /**
     * Connects an Android `MediaBrowser` to Apple Music's `MediaPlaybackService` so tapping
     * a station immediately after cold-launching Apple Music boots the playback service cleanly
     * without requiring the user to manually play a song first.
     */
    private fun wakeService() {
        if (app.stopped) return
        val existing = browser
        if (existing != null && (existing.isConnected || browserConnecting)) return
        disconnectBrowser()
        browserConnecting = true
        runCatching {
            val connection = MediaBrowser(
                app.host.application,
                ComponentName(app.host.hostPackageName, serviceName),
                object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        browserConnecting = false
                        findRunningService()?.let(::probeAccountContext)
                        runCatching {
                            val token = browser?.takeIf { it.isConnected }?.sessionToken ?: return@runCatching
                            mediaController?.unregisterCallback(mediaCallback)
                            val mc = MediaController(app.host.application, token)
                            mc.registerCallback(mediaCallback, main)
                            mediaController = mc
                        }
                        schedulePassiveSample(150L)
                    }

                    override fun onConnectionSuspended() {
                        browserConnecting = false
                    }

                    override fun onConnectionFailed() {
                        browserConnecting = false
                        browser = null
                    }
                },
                null,
            )
            browser = connection
            connection.connect()
        }.onFailure {
            browserConnecting = false
            browser = null
        }
    }

    private fun disconnectBrowser() {
        browserConnecting = false
        lastObservedPlaying = false
        main.removeCallbacks(passiveTick)
        synchronized(trackerLock) { listeningTracker.resetSession() }
        val mc = mediaController
        mediaController = null
        if (mc != null) {
            runCatching { mc.unregisterCallback(mediaCallback) }
        }
        val active = browser
        browser = null
        if (active != null) {
            runCatching { active.disconnect() }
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
        val s = findRunningService() ?: return fail()
        val h = runCatching { field(s, "x") as Handler }.getOrNull() ?: return fail()
        if (!h.post {
                runCatching {
                    val manager = fieldOrNull(s, "M") ?: fieldOrNull(s, "Q") ?: fieldOrNull(s, "P") ?: error("No manager")
                    val ctrl = field(manager, "h")
                    require(localControllerType.isInstance(ctrl))
                    task(ctrl)
                }.onFailure { main.post { fail() } }
            }
        ) {
            fail()
        }
    }

    /**
     * Resolves `LocalMediaPlayerController` on the service's owner thread, waking
     * `MediaPlaybackService` via `MediaBrowser` and retrying briefly on cold start.
     */
    private fun ownerReadyForLaunch(ver: Int, task: (Any) -> Unit, fail: () -> Unit) {
        wakeService()
        retryAsyncUntilReady(
            maxAttempts = 24,
            delayMs = 150L,
            isActive = { !app.stopped && epoch == ver },
            attemptOnce = { onNotReady ->
                val s = findRunningService()
                val h = s?.let { runCatching { field(it, "x") as Handler }.getOrNull() }
                if (s == null || h == null) {
                    wakeService()
                    onNotReady()
                    return@retryAsyncUntilReady
                }
                val posted = h.post {
                    if (app.stopped || epoch != ver) return@post
                    val ctrl = runCatching {
                        val manager = fieldOrNull(s, "M") ?: fieldOrNull(s, "Q") ?: fieldOrNull(s, "P") ?: return@runCatching null
                        val c = fieldOrNull(manager, "h") ?: return@runCatching null
                        if (localControllerType.isInstance(c)) c else null
                    }.getOrNull()
                    if (ctrl == null) {
                        main.post { onNotReady() }
                        return@post
                    }
                    runCatching { task(ctrl) }.onFailure { main.post { fail() } }
                }
                if (!posted) {
                    onNotReady()
                }
            },
            scheduleNext = { delay, next -> main.postDelayed(next, delay) },
            onTimeout = fail,
        )
    }

    private fun ownerHandler(): Handler? {
        val s = findRunningService() ?: return null
        return runCatching { field(s, "x") as Handler }.getOrNull()
    }

    private fun item(o: Any?): Item = Item(
        q = value(o, "getPlaybackQueueId").toLongOrNull() ?: -1L,
        id = value(call(o, "getItem"), "getSubscriptionStoreId"),
    )

    private fun snapshot(ctrl: Any): Snap {
        val now = item(api.getMethod("getCurrentItem").invoke(ctrl))
        val items = (api.getMethod("getAllQueueItems").invoke(ctrl) as? List<*>).orEmpty().map(::item)
        val index = if (now.q < 0L) -1 else items.indexOfFirst { it.q == now.q }
        return Snap(now, items, index)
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
            val state = runCatching { api.getMethod("getContinuousPlaybackState").invoke(ctrl) as? Int }.getOrNull()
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

    fun close() {
        stop()
        main.post { disconnectBrowser() }
    }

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
            val expandCount = if (g.fresh >= 50 || g.freshMode != FreshMode.UNHEARD) 8 else 4
            val pick = ids.sortedByDescending { g.wt(it) }.take(expandCount).mapNotNull { app.people[it] }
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
                val ctx = app.buildFamiliarityContext(g)
                val ts = scheduler.next(
                    g = g,
                    pools = pools,
                    known = app.heardStore.allIds(),
                    queued = emptyList(),
                    n = if (how == 5) 21 else 20,
                    familiarity = ctx,
                )
                submit(g, ts, how, null)
            }
            pick.forEach { a -> app.expand(a) { waiting--; if (waiting == 0) begin() } }
            main.postDelayed({ if (app.pools(g).isNotEmpty()) begin() }, if (g.fresh >= 50) 2200 else 1600)
            main.postDelayed({ begin(true) }, 13000)
            if (waiting == 0) begin()
        }
        val startPrepare: () -> Unit = {
            val proceed = {
                app.preloadCachedCatalogs(g) {
                    if (epoch == ver) prepare()
                }
            }
            val refPid = g.freshPlaylistId.takeIf { g.freshMode == FreshMode.OUTSIDE_PLAYLIST && it.isNotBlank() }
            if (refPid != null && app.lists[refPid].isNullOrEmpty()) {
                val refPl = app.playlists.find { it.id == refPid }
                if (refPl != null) {
                    app.loadPlaylistTracks(refPl) { if (epoch == ver) proceed() }
                } else {
                    proceed()
                }
            } else {
                proceed()
            }
        }
        if ((g.links.isNotEmpty() || g.freshPlaylistId.isNotBlank()) && !app.loading) app.sync { startPrepare() } else startPrepare()
    }

    private fun submit(g: Group, ts: List<Track>, how: Int, old: Snap?, replaceFuture: Boolean = false) {
        if (ts.isEmpty() || !updating.compareAndSet(false, true)) return
        val ver = epoch
        val oldOwned = owned.toSet()
        val fail = {
            if (epoch == ver) {
                updating.set(false)
                if (old == null) stop()
                app.toast("播放服务启动超时或队列已变化，请重试")
            }
        }
        val runOnController: (Any) -> Unit = { ctrl ->
            if (ver == epoch) {
                val before = snapshot(ctrl)
                if (old != null) check(before.now == old.now && before.items == old.items)
                val effectiveHow = resolveEffectiveInsertionMode(how, hasCurrentItem = before.index >= 0)
                if (ver == epoch) {
                    val beforeIds = before.items.map { it.q }.filter { it >= 0L }.toSet()
                    val targetSongIds = ts.map { it.id }.toSet()
                    write(ctrl, ts, effectiveHow)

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
                                if (effectiveHow != 5) hosts += beforeIds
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
                }
            }
        }
        if (old == null) {
            ownerReadyForLaunch(ver, runOnController, fail)
        } else {
            owner(runOnController, fail)
        }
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
            // Record anti-repeat spacing for this station only; true "heard" recording is
            // handled strictly by ListeningTracker after >=30s / >=40% genuine listening.
            g.remember(track)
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
            known = app.heardStore.allIds(),
            queued = queued,
            n = (20 - queued.size).coerceAtLeast(1),
            currentTrack = current,
            familiarity = app.buildFamiliarityContext(g),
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
