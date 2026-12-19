package com.tcrrry.artistradio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import dev.amenhancer.plugin.api.AmppPlugin
import dev.amenhancer.plugin.api.PluginContext
import dev.amenhancer.plugin.api.PluginRegistration
import dev.amenhancer.plugin.api.PluginSettingsSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class ArtistRadio : AmppPlugin() {
    internal val main = Handler(Looper.getMainLooper())
    internal val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "ArtistFM-Lib").apply { isDaemon = true } }
    internal val net = Executors.newFixedThreadPool(3) { r -> Thread(r, "ArtistFM-Net").apply { isDaemon = true } }
    internal val portraitNet = Executors.newFixedThreadPool(2) { r -> Thread(r, "ArtistFM-Portrait").apply { isDaemon = true } }
    internal val playlistNet = Executors.newFixedThreadPool(2) { r -> Thread(r, "ArtistFM-Playlist").apply { isDaemon = true } }
    internal val io = Executors.newSingleThreadExecutor { r -> Thread(r, "ArtistFM-IO").apply { isDaemon = true } }

    internal lateinit var host: PluginContext
    internal lateinit var catalog: Catalog
    internal lateinit var library: Library
    internal lateinit var player: Player
    internal val art = ArtManager()

    private var home: Home? = null
    private val hooks = mutableListOf<PluginRegistration>()
    internal var refresh: (() -> Unit)? = null
    internal var onPortraitUpdated: (() -> Unit)? = null
    internal var onPlaylistUpdated: (() -> Unit)? = null

    internal val groups = mutableListOf<Group>()
    internal val people = linkedMapOf<String, Artist>()
    internal val global = linkedSetOf<String>()
    internal val songs = ConcurrentHashMap<String, List<Track>>()
    internal val remote = ConcurrentHashMap<String, List<Track>>()
    internal var playlists = listOf<Playlist>()
    internal var amPlaylistSortLabel = "默认"
    internal var lib = listOf<Track>()
    internal val lists = linkedMapOf<String, List<Track>>()
    internal val played = linkedMapOf<String, Long>()
    internal var grid = false
    internal var sort = 0
    internal var playlistSort = PlaylistSortMode.FOLLOW_AM
    internal var loading = false
    internal var status = "等待读取资料库"
    internal var stopped = false
    internal var accountScope = "default"
    internal var accountGeneration = 0L

    internal val resolved = ConcurrentHashMap<String, String>()
    private val fetching = ConcurrentHashMap.newKeySet<String>()
    private val deepPending = ConcurrentHashMap.newKeySet<String>()
    private val expanded = ConcurrentHashMap.newKeySet<String>()
    private val portraitFetching = ConcurrentHashMap.newKeySet<String>()
    private val portraitTried = ConcurrentHashMap.newKeySet<String>()
    private val playlistHydrating = ConcurrentHashMap.newKeySet<String>()
    private val playlistHydrated = ConcurrentHashMap.newKeySet<String>()
    private var portraitSaveScheduled = false
    private var portraitNotifyScheduled = false
    private var playlistNotifyScheduled = false

    private fun stateFileFor(scope: String): File =
        if (scope == "default") File(host.dataDirectory, "stations.json")
        else File(host.dataDirectory, "stations_$scope.json")

    override fun onLoad(context: PluginContext) {
        require(context.hostVersionCode == 1635L && context.hostPackageName == "com.apple.android.music")
        host = context
        catalog = Catalog(File(context.cacheDirectory, "artists"))
        library = Library(context.hostClassLoader)
        player = Player(this)
        loadStateFromDisk(stateFileFor(accountScope))
        context.onClose { main.post { onStop() } }
    }

    private fun loadStateFromDisk(file: File) {
        groups.clear()
        people.clear()
        global.clear()
        played.clear()
        if (!file.exists()) return
        runCatching {
            val j = JSONObject(file.readText())
            j.optJSONArray("groups")?.let { a -> repeat(a.length()) { groups += Group(a.getJSONObject(it)) } }
            j.optJSONArray("people")?.let { b -> repeat(b.length()) { register(Artist.read(b.getJSONArray(it))) } }
            global += j.ids("global")
            grid = j.optBoolean("grid", false)
            sort = j.optInt("sort", 0).coerceIn(0, 3)
            playlistSort = PlaylistSortMode.fromCode(j.optInt("plSort", PlaylistSortMode.FOLLOW_AM.code))
            j.optJSONObject("heard")?.let { h -> h.keys().forEach { played[it] = h.optLong(it) } }
        }.onFailure {
            runCatching {
                val backup = File(file.parentFile, file.name + ".corrupt.${System.currentTimeMillis()}")
                file.renameTo(backup)
            }
        }
    }

    internal fun updateAccountContext(storefront: String, userToken: String) {
        val nextCountry = storefrontToCountry(storefront)
        catalog.country = nextCountry
        val nextScope = computeAccountScope(storefront, userToken)
        if (nextScope == accountScope) return
        save()
        accountScope = nextScope
        accountGeneration++
        player.stop()
        songs.clear()
        remote.clear()
        lists.clear()
        playlists = emptyList()
        lib = emptyList()
        resolved.clear()
        expanded.clear()
        deepPending.clear()
        portraitTried.clear()
        playlistHydrated.clear()
        playlistHydrating.clear()
        loadStateFromDisk(stateFileFor(accountScope))
        refresh?.invoke()
    }

    internal fun save() {
        if (stopped) return
        val used = groups.flatMap { it.members() + it.blocked + it.removed + it.weights.keys }.toSet() + global
        val j = JSONObject()
            .put("groups", JSONArray(groups.map { it.json() }))
            .put("people", JSONArray(used.mapNotNull { people[it]?.json() }))
            .put("global", JSONArray(global))
            .put("heard", JSONObject(played.toMap() as Map<*, *>))
            .put("grid", grid)
            .put("sort", sort)
            .put("plSort", playlistSort.code)
        val targetFile = stateFileFor(accountScope)
        val payload = j.toString()
        io.execute {
            runCatching {
                targetFile.parentFile?.mkdirs()
                val tmp = File(targetFile.parentFile, targetFile.name + ".tmp")
                tmp.writeText(payload)
                check(tmp.renameTo(targetFile))
            }.onFailure { toast("组合保存失败，请检查存储空间") }
        }
    }

    internal fun toast(s: String) {
        main.post { if (!stopped) Toast.makeText(host.application, s, Toast.LENGTH_SHORT).show() }
    }

    internal fun register(a: Artist) {
        val old = people[a.id]
        people[a.id] = if (old == null) {
            a
        } else {
            a.copy(
                art = a.art.ifBlank { old.art },
                portrait = a.portrait.ifBlank { old.portrait },
                count = maxOf(a.count, old.count),
                plays = maxOf(a.plays, old.plays),
                added = maxOf(a.added, old.added),
                example = a.example.ifBlank { old.example },
            )
        }
    }

    /**
     * Finds an existing registered Artist matching numeric ID, resolved alias, or normalized name
     * so SongMenu actions never split a single artist into duplicate `"n:..."` vs numeric ID records.
     */
    internal fun findArtistByIdOrName(candidateId: String, rawName: String): Artist? {
        if (candidateId.isNotEmpty()) {
            people[candidateId]?.let { return it }
            resolved[candidateId]?.let { mapped -> people[mapped]?.let { return it } }
        }
        val n = norm(rawName)
        if (n.isNotEmpty()) {
            people["n:$n"]?.let { return it }
            people.values.firstOrNull { norm(it.name) == n }?.let { return it }
        }
        return null
    }

    internal fun merge(ts: List<Track>) {
        artists(ts).forEach(::register)
        ts.groupBy { it.aid }.forEach { (id, part) ->
            songs[id] = mergeTrackPools(part, songs[id].orEmpty())
        }
    }

    private fun mergeLocalArtists(localArtists: List<Artist>) {
        if (localArtists.isEmpty()) return
        val byNormName = people.values.groupBy { norm(it.name) }
        for (la in localArtists) {
            if (people.containsKey(la.id)) {
                register(la)
            } else {
                val matches = byNormName[norm(la.name)].orEmpty()
                if (matches.isNotEmpty()) {
                    for (m in matches) {
                        register(
                            m.copy(
                                portrait = la.portrait.ifBlank { m.portrait },
                                added = maxOf(m.added, la.added),
                                plays = maxOf(m.plays, la.plays),
                            ),
                        )
                        if (!valid(m.id) && valid(la.id)) resolved[m.id] = la.id
                    }
                } else {
                    register(la)
                }
            }
        }
    }

    internal fun sync(after: (() -> Unit)? = null) {
        if (loading) return
        loading = true
        val expectedGen = accountGeneration
        val linked = groups.flatMap { it.links.keys }.distinct()
        worker.execute {
            val data = runCatching {
                val t = library.songs()
                val (p, sortLabel) = library.playlistsWithSort()
                val la = library.localArtists()
                Triple(t, p to sortLabel, la)
            }
            val linkedRows = linked.associateWith { pid -> runCatching { library.tracks(pid) }.getOrNull() }
            main.post {
                if (stopped || accountGeneration != expectedGen) {
                    loading = false
                    return@post
                }
                loading = false
                data.onSuccess { (t, pPair, la) ->
                    val (p, sortLabel) = pPair
                    lib = t
                    playlists = p
                    amPlaylistSortLabel = sortLabel
                    merge(t)
                    mergeLocalArtists(la)
                    val portraitCount = people.values.count { it.portrait.startsWith("https://") }
                    status = "${t.size} 首歌曲 · ${p.size} 张歌单" + if (portraitCount > 0) " · $portraitCount 位头像" else ""
                    linkedRows.forEach { (pid, rows) -> if (!rows.isNullOrEmpty()) applyList(pid, rows) }
                    save()
                    groups.take(6).forEach(::ensurePortraitsForGroup)
                    playlists.take(10).forEach(::ensurePlaylistHydrated)
                }.onFailure {
                    status = "读取失败 · " + it.javaClass.simpleName + " " + it.message.orEmpty().take(46)
                }
                refresh?.invoke()
                after?.invoke()
            }
        }
    }

    internal fun applyList(pid: String, rows: List<Track>, coverUrl: String = "") {
        lists[pid] = rows
        merge(rows)
        val songCovers = rows.map { it.art }.filter { it.startsWith("https://") }.distinct().take(4)
        playlists = playlists.map { pl ->
            if (pl.id != pid) pl
            else pl.copy(
                count = maxOf(pl.count, rows.size),
                art = pl.art.ifBlank { coverUrl },
                coverUrls = if (pl.coverUrls.isNotEmpty()) pl.coverUrls else songCovers,
            )
        }
        val ids = rows.map { it.aid }.toSet()
        for (g in groups) g.links[pid]?.sync(ids)
    }

    internal fun isPlaylistHydrating(pid: String): Boolean = pid in playlistHydrating

    internal fun ensurePlaylistHydrated(p: Playlist) {
        if (stopped) return
        val latest = playlists.find { it.id == p.id } ?: p
        val needsLocalCover = latest.count > 0 && latest.effectiveCovers.isEmpty() && lists[latest.id].isNullOrEmpty()
        val needsEditorial = (latest.count == 0 || latest.effectiveCovers.isEmpty()) &&
            latest.globalId.startsWith("pl.") &&
            lists[latest.id].isNullOrEmpty()
        if (!needsLocalCover && !needsEditorial) return
        if (latest.id in playlistHydrated || !playlistHydrating.add(latest.id)) return
        val expectedGen = accountGeneration

        if (needsLocalCover) {
            worker.execute {
                val localRows = runCatching { library.tracks(latest.id) }.getOrDefault(emptyList())
                main.post {
                    if (stopped || accountGeneration != expectedGen) {
                        playlistHydrating.remove(latest.id)
                        return@post
                    }
                    if (localRows.isNotEmpty()) {
                        applyList(latest.id, localRows)
                        playlistHydrated += latest.id
                        playlistHydrating.remove(latest.id)
                        schedulePlaylistUiRefresh()
                    } else if (latest.globalId.startsWith("pl.")) {
                        fetchEditorialAsync(latest, expectedGen)
                    } else {
                        playlistHydrated += latest.id
                        playlistHydrating.remove(latest.id)
                    }
                }
            }
        } else {
            fetchEditorialAsync(latest, expectedGen)
        }
    }

    private fun fetchEditorialAsync(p: Playlist, expectedGen: Long) {
        playlistNet.execute {
            try {
                val ed = catalog.fetchEditorialPlaylist(p.globalId)
                main.post {
                    if (stopped || accountGeneration != expectedGen) return@post
                    if (ed != null) {
                        if (ed.tracks.isNotEmpty()) {
                            applyList(p.id, ed.tracks, coverUrl = ed.coverUrl)
                        } else if (ed.coverUrl.isNotBlank()) {
                            playlists = playlists.map { if (it.id == p.id) it.copy(art = it.art.ifBlank { ed.coverUrl }) else it }
                        }
                        playlistHydrated += p.id
                        schedulePlaylistUiRefresh()
                    }
                }
            } finally {
                playlistHydrating.remove(p.id)
                main.post { if (!stopped && accountGeneration == expectedGen) schedulePlaylistUiRefresh() }
            }
        }
    }

    internal fun loadPlaylistTracks(p: Playlist, onDone: (Result<List<Track>>) -> Unit) {
        val cached = lists[p.id]
        if (!cached.isNullOrEmpty()) {
            onDone(Result.success(cached))
            return
        }
        val expectedGen = accountGeneration
        worker.execute {
            val local = runCatching { library.tracks(p.id) }.getOrDefault(emptyList())
            if (local.isNotEmpty()) {
                main.post {
                    if (stopped || accountGeneration != expectedGen) return@post
                    applyList(p.id, local)
                    playlistHydrated += p.id
                    onDone(Result.success(local))
                }
                return@execute
            }
            if (p.globalId.startsWith("pl.")) {
                playlistNet.execute {
                    val res = runCatching {
                        val ed = catalog.fetchEditorialPlaylist(p.globalId) ?: error("歌单内容暂不可用")
                        ed
                    }
                    main.post {
                        if (stopped || accountGeneration != expectedGen) return@post
                        res.onSuccess { ed ->
                            if (ed.tracks.isNotEmpty()) applyList(p.id, ed.tracks, coverUrl = ed.coverUrl)
                            playlistHydrated += p.id
                            schedulePlaylistUiRefresh()
                            onDone(Result.success(ed.tracks))
                        }.onFailure {
                            onDone(Result.failure(it))
                        }
                    }
                }
            } else {
                main.post {
                    if (!stopped && accountGeneration == expectedGen) onDone(Result.success(emptyList()))
                }
            }
        }
    }

    private fun schedulePlaylistUiRefresh() {
        if (playlistNotifyScheduled) return
        playlistNotifyScheduled = true
        main.postDelayed({
            playlistNotifyScheduled = false
            if (!stopped) onPlaylistUpdated?.invoke()
        }, 160L)
    }

    internal fun ensurePortraitsForGroup(g: Group) {
        if (!g.preferPortraitCover) return
        val top = g.active(global).sortedByDescending { g.wt(it) }.take(4)
        for (id in top) {
            people[id]?.let(::ensurePortrait)
        }
    }

    /**
     * Lazily fetches official Apple Music artist portrait (cached on disk for 14 days)
     * whenever an artist lacks a real portrait URL.
     */
    internal fun ensurePortrait(a: Artist) {
        if (stopped) return
        val cur = people[a.id] ?: a
        if (cur.portrait.startsWith("https://")) return
        val key = cur.id
        if (key in portraitTried || !portraitFetching.add(key)) return
        val expectedGen = accountGeneration
        portraitNet.execute {
            try {
                val resolvedId = resolved[key] ?: catalog.resolve(cur)
                if (resolvedId != null) {
                    resolved[key] = resolvedId
                    val portraitUrl = catalog.fetchArtistPortrait(resolvedId)
                    if (!portraitUrl.isNullOrBlank()) {
                        main.post {
                            if (stopped || accountGeneration != expectedGen) return@post
                            register(cur.copy(portrait = portraitUrl))
                            if (resolvedId != key && people.containsKey(resolvedId)) {
                                people[resolvedId]?.let { existing -> register(existing.copy(portrait = portraitUrl)) }
                            }
                            schedulePortraitUiRefresh()
                            schedulePortraitSave()
                        }
                    }
                }
                portraitTried += key
            } catch (_: Exception) {
                // Transient error: do not poison portraitTried so it can retry later.
            } finally {
                portraitFetching.remove(key)
            }
        }
    }

    private fun schedulePortraitUiRefresh() {
        if (portraitNotifyScheduled) return
        portraitNotifyScheduled = true
        main.postDelayed({
            portraitNotifyScheduled = false
            if (!stopped) onPortraitUpdated?.invoke()
        }, 180L)
    }

    private fun schedulePortraitSave() {
        if (portraitSaveScheduled) return
        portraitSaveScheduled = true
        main.postDelayed({
            portraitSaveScheduled = false
            if (!stopped) save()
        }, 1800L)
    }

    /**
     * Expands an artist's catalog tracks (with 7-day disk cache).
     * Fixes the `warm()` race: if `deep = true` arrives while `deep = false` is in flight,
     * queues `deepPending` so album expansion runs right after the fast fetch finishes.
     */
    internal fun expand(a: Artist, deep: Boolean = false, done: ((Boolean) -> Unit)? = null) {
        val key = a.id
        if (deep) deepPending += key
        if (!fetching.add(key)) {
            done?.invoke(false)
            return
        }
        val expectedGen = accountGeneration
        net.execute {
            var ok = false
            try {
                val id = resolved[key] ?: catalog.resolve(a) ?: return@execute
                resolved[key] = id
                var rows = remote[key] ?: catalog.cached(id)
                if (rows.isEmpty()) rows = catalog.songs(id)
                fun publish() {
                    val copy = rows.distinctBy { it.id }
                    if (accountGeneration != expectedGen) return
                    remote[key] = copy
                    catalog.save(id, copy)
                    main.post {
                        if (!stopped && accountGeneration == expectedGen && copy.isNotEmpty()) {
                            register(a.copy(art = copy.first().art))
                        }
                    }
                }
                publish()
                ensurePortrait(a)
                val shouldDeep = (deep || deepPending.remove(key)) && expanded.add(key)
                if (shouldDeep) {
                    val albums = catalog.albums(id).shuffled()
                    for (chunk in albums.chunked(6)) {
                        if (stopped || accountGeneration != expectedGen || Thread.currentThread().isInterrupted) break
                        Thread.sleep(1200)
                        rows = (rows + catalog.albumSongs(chunk)).distinctBy { it.id }
                        publish()
                    }
                }
                ok = true
            } catch (_: Exception) {
                expanded.remove(key)
            } finally {
                deepPending.remove(key)
                fetching.remove(key)
                main.post { if (!stopped) done?.invoke(ok) }
            }
        }
    }

    internal fun pools(g: Group): Map<String, List<Track>> {
        val bad = global + g.blocked
        val names = bad.mapNotNull { people[it]?.name?.let(::norm) }.toSet()
        val ids = bad + bad.mapNotNull { resolved[it] }
        return g.active(global).mapNotNull { id ->
            val a = people[id] ?: return@mapNotNull null
            val owner = a.copy(id = resolved[id] ?: id)
            // Local library tracks ALWAYS go first so real local `plays` & `date` are never clobbered to 0L!
            val rows = mergeTrackPools(songs[id].orEmpty(), remote[id].orEmpty())
            val ok = rows.filter { g.accept(it, owner, ids, names) }
            if (ok.isEmpty()) null else id to ok
        }.toMap()
    }

    override fun onStart() {
        player.attach(hooks)
        home = Home(host.application, this).also { it.attach() }
        runCatching { SongMenu(this).attach(hooks) }
    }

    override fun onStop() {
        if (stopped) return
        save()
        stopped = true
        player.close()
        home?.close()
        art.close()
        hooks.forEach { runCatching { it.close() } }
        hooks.clear()
        refresh = null
        onPortraitUpdated = null
        onPlaylistUpdated = null
        worker.shutdownNow()
        net.shutdownNow()
        portraitNet.shutdownNow()
        playlistNet.shutdownNow()
        io.shutdown()
    }

    override fun createSettings(context: Context): PluginSettingsSession {
        val ui = Panel(context, this)
        return object : PluginSettingsSession {
            override fun getView() = ui.root
            override fun close() {
                ui.close()
            }
        }
    }
}
