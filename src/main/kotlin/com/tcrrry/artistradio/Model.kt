package com.tcrrry.artistradio

import org.json.JSONArray
import org.json.JSONObject
import java.text.Collator
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

internal fun norm(v: String): String = v.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
internal fun valid(v: String): Boolean = v.length in 5..18 && v.all { it in '0'..'9' }
internal fun JSONArray.strings(): MutableSet<String> = List(length()) { optString(it) }.toMutableSet()
internal fun JSONObject.ids(k: String): MutableSet<String> = optJSONArray(k)?.strings() ?: linkedSetOf()

internal data class Artist(
    val id: String,
    val name: String,
    val art: String = "",
    val count: Int = 0,
    val plays: Long = 0,
    val added: Long = 0,
    val example: String = "",
    val portrait: String = "",
) {
    /** Always prefers real Apple Music artist portrait over fallback album cover. */
    val displayArt: String get() = portrait.ifBlank { art }

    fun json(): JSONArray = JSONArray(listOf(id, name, art, count, plays, added, example, portrait))

    companion object {
        fun read(j: JSONArray): Artist = Artist(
            id = j.getString(0),
            name = j.getString(1),
            art = j.optString(2),
            count = j.optInt(3),
            plays = j.optLong(4),
            added = j.optLong(5),
            example = j.optString(6),
            portrait = j.optString(7),
        )
    }
}

internal data class Track(
    val id: String,
    val title: String,
    val aid: String,
    val name: String,
    val album: String = "",
    val art: String = "",
    val plays: Long = 0,
    val date: Long = 0,
    val playlistOrder: Long = 0L,
) {
    fun json(): JSONArray = JSONArray(listOf(id, title, aid, name, album, art, plays, date, playlistOrder))

    val key: String by lazy {
        norm(title).replace(
            Regex("""\s*[\[(（-]\s*(?:\d{4}\s*)?(?:remaster(?:ed)?|version remaster).*"""),
            "",
        ) + "|" + norm(name)
    }

    companion object {
        fun read(a: JSONArray): Track = Track(
            id = a.getString(0),
            title = a.getString(1),
            aid = a.getString(2),
            name = a.getString(3),
            album = a.optString(4),
            art = a.optString(5),
            plays = a.optLong(6),
            date = a.optLong(7),
            playlistOrder = a.optLong(8, 0L),
        )
    }
}

internal data class Playlist(
    val id: String,
    val title: String,
    val count: Int,
    val art: String,
    val addedMs: Long = 0L,
    val modifiedMs: Long = 0L,
    val playedMs: Long = 0L,
    val amOrderIndex: Int = 0,
    val globalId: String = "",
    val coverUrls: List<String> = emptyList(),
) {
    val effectiveCovers: List<String>
        get() = when {
            art.startsWith("https://") -> listOf(art)
            coverUrls.isNotEmpty() -> coverUrls.filter { it.startsWith("https://") }.distinct().take(4)
            else -> emptyList()
        }
}

internal enum class PlaylistSortMode(val code: Int, val label: String) {
    FOLLOW_AM(0, "跟随 AM"),
    RECENTLY_ADDED(1, "最近添加"),
    RECENTLY_UPDATED(2, "最近更新"),
    TRACK_COUNT(3, "曲目数量"),
    TITLE(4, "名称 A–Z");

    companion object {
        fun fromCode(code: Int): PlaylistSortMode = entries.firstOrNull { it.code == code } ?: FOLLOW_AM
    }
}

internal fun sortPlaylists(
    playlists: List<Playlist>,
    mode: PlaylistSortMode,
    query: String = "",
    trackCountOverride: (String, Int) -> Int = { _, c -> c },
): List<Playlist> {
    val q = query.trim()
    val filtered = if (q.isEmpty()) playlists else playlists.filter { it.title.contains(q, ignoreCase = true) }
    val coll = Collator.getInstance(Locale.CHINA)
    return when (mode) {
        PlaylistSortMode.FOLLOW_AM -> filtered.sortedBy { it.amOrderIndex }
        PlaylistSortMode.RECENTLY_ADDED -> filtered.sortedWith(
            compareByDescending<Playlist> { it.addedMs.takeIf { ts -> ts > 0L } ?: it.modifiedMs }
                .thenBy { it.amOrderIndex },
        )
        PlaylistSortMode.RECENTLY_UPDATED -> filtered.sortedWith(
            compareByDescending<Playlist> { it.modifiedMs.takeIf { ts -> ts > 0L } ?: it.addedMs }
                .thenBy { it.amOrderIndex },
        )
        PlaylistSortMode.TRACK_COUNT -> filtered.sortedWith(
            compareByDescending<Playlist> { trackCountOverride(it.id, it.count) }
                .thenBy { it.amOrderIndex },
        )
        PlaylistSortMode.TITLE -> filtered.sortedWith { a, b -> coll.compare(a.title, b.title) }
    }
}

internal fun sortArtistsList(
    raw: List<Artist>,
    sortMode: Int,
    query: String = "",
    weightMode: Boolean = false,
    weightSort: Int = 0,
    weightFn: (String) -> Int = { 100 },
    pinCheckedFirst: Boolean = false,
    isCheckedFn: (String) -> Boolean = { false },
): List<Artist> {
    val q = query.trim()
    val filtered = if (q.isEmpty()) raw else raw.filter { it.name.contains(q, ignoreCase = true) }
    val coll = Collator.getInstance(Locale.CHINA)
    val baseComparator = when {
        weightMode -> when (weightSort) {
            1 -> compareByDescending<Artist> { weightFn(it.id) }.thenComparator { a, b -> coll.compare(a.name, b.name) }
            2 -> Comparator { a, b -> coll.compare(a.name, b.name) }
            else -> return filtered // preserve explicit add order
        }
        else -> when (sortMode) {
            0 -> compareByDescending<Artist> { it.count }.thenByDescending { it.plays }
            1 -> compareByDescending<Artist> { it.plays }.thenByDescending { it.count }
            2 -> Comparator { a, b -> coll.compare(a.name, b.name) }
            3 -> compareByDescending<Artist> { it.added }.thenByDescending { it.count }
            else -> compareByDescending<Artist> { it.count }
        }
    }
    return if (pinCheckedFirst) {
        filtered.sortedWith(compareByDescending<Artist> { isCheckedFn(it.id) }.then(baseComparator))
    } else {
        filtered.sortedWith(baseComparator)
    }
}

/**
 * Merges local library tracks and remote catalog tracks WITHOUT letting remote `plays = 0L`
 * overwrite genuine local play counts or local `dateAdded` timestamps!
 */
internal fun mergeTrackPools(local: List<Track>, remote: List<Track>): List<Track> {
    if (local.isEmpty()) return remote.distinctBy { it.id }
    if (remote.isEmpty()) return local.distinctBy { it.id }
    val mergedById = linkedMapOf<String, Track>()
    val localByKey = mutableMapOf<String, Track>()
    for (t in local) {
        val prev = mergedById[t.id]
        val kept = if (prev == null) t else prev.copy(
            plays = max(prev.plays, t.plays),
            date = max(prev.date, t.date),
            art = prev.art.ifBlank { t.art },
            album = prev.album.ifBlank { t.album },
        )
        mergedById[t.id] = kept
        val prevKey = localByKey[kept.key]
        if (prevKey == null || kept.plays > prevKey.plays) localByKey[kept.key] = kept
    }
    for (r in remote) {
        val existing = mergedById[r.id]
        if (existing != null) {
            mergedById[r.id] = existing.copy(
                plays = max(existing.plays, r.plays),
                date = max(existing.date, r.date),
                art = existing.art.ifBlank { r.art },
                album = existing.album.ifBlank { r.album },
            )
        } else {
            val sameKeyLocal = localByKey[r.key]
            mergedById[r.id] = if (sameKeyLocal != null) {
                r.copy(plays = max(r.plays, sameKeyLocal.plays), date = max(r.date, sameKeyLocal.date))
            } else {
                r
            }
        }
    }
    return mergedById.values.toList()
}

internal fun artists(ts: List<Track>): List<Artist> = ts.groupBy { it.aid }.map { (id, rows) ->
    val t = rows.first()
    val validExample = rows.firstOrNull { valid(it.id) }?.id ?: t.id
    Artist(
        id = id,
        name = t.name,
        art = rows.firstOrNull { it.art.startsWith("https") }?.art.orEmpty(),
        count = rows.distinctBy { it.id }.size,
        plays = rows.sumOf { it.plays },
        added = rows.maxOf { it.date },
        example = validExample,
    )
}.sortedByDescending { it.count }

/**
 * Extracts artists from a SINGLE playlist, computing `added` strictly from when tracks
 * were most recently added to THIS playlist (`playlistOrder` from AM native BY_DATE_ADDED DESC
 * or playlist position, falling back to track `date` only when `playlistOrder == 0L`).
 */
internal fun artistsFromPlaylist(ts: List<Track>): List<Artist> = ts.groupBy { it.aid }.map { (id, rows) ->
    val t = rows.first()
    val validExample = rows.firstOrNull { valid(it.id) }?.id ?: t.id
    val playlistRecency = rows.maxOf { if (it.playlistOrder > 0L) it.playlistOrder else it.date }
    Artist(
        id = id,
        name = t.name,
        art = rows.firstOrNull { it.art.startsWith("https") }?.art.orEmpty(),
        count = rows.distinctBy { it.id }.size,
        plays = rows.sumOf { it.plays },
        added = playlistRecency,
        example = validExample,
    )
}.sortedByDescending { it.count }

internal data class Follow(
    val id: String,
    val title: String,
    var all: Boolean,
    var allow: MutableSet<String>,
    var last: MutableSet<String>,
) {
    fun sync(now: Set<String>) {
        last = now.filterTo(linkedSetOf()) { all || it in allow }
    }

    fun json(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("all", all)
        .put("allow", JSONArray(allow))
        .put("last", JSONArray(last))
}

internal val flags = listOf("正式专辑、EP 和单曲", "合作演唱", "客串演唱", "现场版 Live", "重混 Remix", "伴奏与纯音乐", "合并重复发行")

internal class Group(j: JSONObject = JSONObject()) {
    val id: String = j.optString("id").ifBlank { java.util.UUID.randomUUID().toString() }
    var name: String = j.optString("name")
    val manual: MutableSet<String> = j.ids("manual")
    val removed: MutableSet<String> = j.ids("removed")
    val blocked: MutableSet<String> = j.ids("blocked")
    val links: MutableMap<String, Follow> = linkedMapOf()
    val weights: MutableMap<String, Int> = linkedMapOf()
    val order: MutableSet<String> = j.ids("order")
    var fresh: Int = j.optInt("fresh", 50)
    var versions: Int = j.optInt("versions", 71)
    var preferPortraitCover: Boolean = j.optBoolean("portraitCover", true)
    val recent: MutableList<String> = (
        j.optJSONArray("recent")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
    ).toMutableList()

    init {
        j.optJSONObject("w")?.let { w -> w.keys().forEach { weights[it] = w.getInt(it) } }
        j.optJSONArray("links")?.let { a ->
            repeat(a.length()) {
                val t = a.getJSONObject(it)
                val f = Follow(t.getString("id"), t.getString("title"), t.optBoolean("all"), t.ids("allow"), t.ids("last"))
                links[f.id] = f
            }
        }
    }

    fun json(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("manual", JSONArray(manual))
        .put("removed", JSONArray(removed))
        .put("blocked", JSONArray(blocked))
        .put("links", JSONArray(links.values.map { it.json() }))
        .put("w", JSONObject(weights as Map<*, *>))
        .put("fresh", fresh)
        .put("versions", versions)
        .put("portraitCover", preferPortraitCover)
        .put("recent", JSONArray(recent))
        .put("order", JSONArray(order))

    fun members(): Set<String> = (manual + links.values.flatMap { it.last }) - removed
    fun active(global: Set<String>): Set<String> = members() - blocked - global

    fun select(a: String, on: Boolean) {
        if (on) {
            manual += a
            removed -= a
            order += a
        } else {
            manual -= a
            removed += a
            order -= a
        }
    }

    fun has(i: Int): Boolean = versions and (1 shl i) != 0
    fun wt(id: String): Int = weights[id] ?: 100
    fun key(t: Track): String = if (has(6)) t.key else t.id
    fun remember(t: Track) {
        val k = key(t)
        recent.remove(k)
        recent.add(k)
        while (recent.size > 800) recent.removeAt(0)
    }
}

private val liveRegex = Regex("""(?i)(?:\blive (?:at|in|from|version|ver)|[（(\[]live\b|\blive$|现场版|現場版|演唱会版|ライブ版)""")
private val remixRegex = Regex("""(?i)(\bremix\b|混音版|重混版|club mix)""")
private val instRegex = Regex("""(?i)(instrumental|karaoke|off vocal|伴奏|纯音乐|純音樂|カラオケ)""")
private val featRegex = Regex("""(?i)\s*[\[(（]?\s*(?:\bfeat\.?|\bft\.?|\bfeaturing)\s+""")
private val jointRegex = Regex("""\s+(?:&|×|x|and)\s+|[,，、]""")
private val PROTECTED_BAND_NAMES = setOf(
    "king & prince",
    "simon & garfunkel",
    "mumford & sons",
    "above & beyond",
    "of monsters and men",
    "hall & oates",
    "chage & aska",
    "earth, wind & fire",
    "florence + the machine",
    "belle and sebastian",
    "tegan and sara",
    "brooks & dunn",
    "daryl hall & john oates",
)

internal fun mainNames(name: String, knownSoloArtist: String = ""): List<String> {
    val head = norm(name).split(featRegex, limit = 2)[0]
    val known = norm(knownSoloArtist)
    if (head.isEmpty()) return emptyList()
    if (head in PROTECTED_BAND_NAMES || (known.isNotEmpty() && head == known)) {
        return listOf(head)
    }
    return head.split(jointRegex).map(::norm).filter { it.isNotEmpty() }
}

internal fun Group.accept(t: Track, owner: Artist, banned: Set<String>, names: Set<String>): Boolean {
    if (!valid(t.id) || t.aid in banned || owner.id in banned) return false
    val main = mainNames(t.name, owner.name)
    if (main.any { it in names } || norm(t.name) in names) return false
    val guest = (t.name + " " + t.title).split(featRegex, limit = 2).getOrNull(1)?.trimEnd(')', ']', '）').orEmpty()
    val own = norm(owner.name)
    val primary = t.aid == owner.id || own in main
    if (!primary && (!has(2) || own !in mainNames(guest))) return false
    if (primary && main.size > 1 && !has(1)) return false
    val label = t.title + " " + t.album
    val l = liveRegex.containsMatchIn(t.title) || liveRegex.containsMatchIn(t.album)
    val r = remixRegex.containsMatchIn(label)
    val i = instRegex.containsMatchIn(label)
    return (!l || has(3)) && (!r || has(4)) && (!i || has(5)) && (has(0) || l || r || i)
}

// Smooth weighted round-robin with adaptive per-artist recency window.
internal class Scheduler(val random: Random = Random.Default) {
    private val debt = mutableMapOf<String, Long>()
    private var prev = ""

    fun next(
        g: Group,
        pools: Map<String, List<Track>>,
        known: Set<String>,
        queued: List<Track>,
        n: Int,
        currentTrack: Track? = null,
    ): List<Track> {
        val result = mutableListOf<Track>()
        val history = buildList {
            addAll(g.recent)
            if (currentTrack != null) add(g.key(currentTrack))
            addAll(queued.map(g::key))
        }.toMutableList()
        val unique = pools.filterValues { it.isNotEmpty() }.mapValues { (_, ts) -> ts.distinctBy(g::key) }
        val total = unique.keys.sumOf { g.wt(it).toLong() }
        if (total <= 0) return result
        val available = unique.values.flatten().distinctBy(g::key).size
        val window = min(800, max(0, available - 1))
        val last = mutableMapOf<String, Int>()
        history.forEachIndexed { i, k -> last[k] = i }
        repeat(n) {
            for (id in unique.keys) debt[id] = (debt[id] ?: 0L) + g.wt(id)
            val candidates = unique.keys.shuffled(random).sortedByDescending { debt.getValue(it) }
            val most = candidates.first()
            val id = if (most == prev && candidates.size > 1 && g.wt(most) * 2 <= total) candidates[1] else most
            val tracks = unique.getValue(id)
            val gap = min(window, max(1, ((tracks.size - 1) * total / g.wt(id)).toInt()))
            val eligible = tracks.filter { history.size - (last[g.key(it)] ?: -10000) > gap }
            val choice = if (eligible.isEmpty()) {
                tracks.minBy { last[g.key(it)] ?: -10000 }
            } else {
                val fresh = eligible.filter { it.id !in known && it.plays == 0L && g.key(it) !in g.recent }
                val target = if (g.fresh < 0) eligible else if (random.nextInt(100) < g.fresh) fresh else eligible - fresh.toSet()
                target.ifEmpty { eligible }.random(random)
            }
            result += choice
            last[g.key(choice)] = history.size
            history += g.key(choice)
            debt[id] = debt.getValue(id) - total
            prev = id
        }
        return result
    }
}
