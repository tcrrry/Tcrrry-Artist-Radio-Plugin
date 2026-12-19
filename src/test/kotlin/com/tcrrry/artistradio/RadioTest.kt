package com.tcrrry.artistradio

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RadioTest {
    private val ids = listOf("10110", "10111", "10112")
    private val g = Group().apply { manual.addAll(ids) }
    private fun pool(n: Int) = ids.associateWith { a -> List(n) { i -> Track(a + i, "Song$i", a, a) } }
    private val rng = Scheduler(Random(64))

    // --- Original 8 tests retained ---

    @Test fun equal() {
        val out = rng.next(g, pool(52), emptySet(), emptyList(), 120)
        ids.forEach { a -> assertEquals(40, out.count { it.aid == a }) }
        assertFalse(out.zipWithNext().any { it.first.aid == it.second.aid })
        assertEquals(120, out.map { it.id }.distinct().size)
    }

    @Test fun weights() {
        g.weights[ids.first()] = 400
        val out = rng.next(g, pool(35), emptySet(), emptyList(), 180)
        assertEquals(120, out.count { it.aid == ids.first() })
        assertEquals(180, out.size)
    }

    @Test fun paging() {
        val p = pool(30)
        val one = rng.next(g, p, emptySet(), emptyList(), 21)
        one.take(14).forEach { g.remember(it) }
        val two = rng.next(Group(g.json()), p, emptySet(), one.drop(14), 13)
        assertEquals(34, (one + two).distinctBy { it.key }.size)
    }

    @Test fun tinyPool() {
        val p = pool(1).filterKeys { it == ids.first() }
        assertEquals(51, rng.next(g, p, emptySet(), emptyList(), 51).size)
    }

    @Test fun synchronization() {
        val a = Follow("a", "full", true, mutableSetOf(), mutableSetOf())
        val b = Follow("b", "part", false, mutableSetOf("X", "Y"), mutableSetOf())
        g.manual.clear()
        g.links["a"] = a
        g.links["b"] = b
        a.sync(setOf("X", "Y"))
        b.sync(setOf("Y", "Z"))
        assertEquals(setOf("X", "Y"), g.members())
        a.sync(setOf("W"))
        b.sync(setOf("Y", "U"))
        assertEquals(setOf("W", "Y"), g.members())
        g.select("Y", false)
        g.blocked.add("W")
        assertTrue(Group(g.json()).active(emptySet()).isEmpty())
    }

    @Test fun metadata() {
        val a = Artist("22222", "A")
        val t = Track("11111", "Hello", "22222", "A")
        assertTrue(g.accept(t, a, emptySet(), emptySet()))
        for (s in listOf("Hello (Live)", "Hello (Remix)", "Hello - Instrumental")) {
            assertFalse(g.accept(t.copy(title = s), a, emptySet(), emptySet()))
        }
        assertFalse(g.accept(t.copy(name = "A & B"), a, emptySet(), setOf("b")))
        assertTrue(g.accept(t.copy(name = "A feat. B"), a, emptySet(), setOf("b")))
        assertEquals(listOf("king & prince"), mainNames("King & Prince"))
    }

    @Test fun freshness() {
        val p = pool(40)
        val known = p.values.flatten().filter { it.title.removePrefix("Song").toInt() % 2 == 0 }.map { it.id }.toSet()
        g.fresh = 100
        assertTrue(rng.next(g, p, known, emptyList(), 30).none { it.id in known })
        g.fresh = 0
        assertTrue(rng.next(g, p, known, emptyList(), 30).all { it.id in known })
    }

    @Test fun persistence() {
        g.weights[ids[0]] = 250
        g.name = "日语女声"
        g.blocked.add(ids[2])
        g.fresh = -1
        g.versions = 99
        g.preferPortraitCover = false
        val z = Group(JSONObject(g.json().toString()))
        assertEquals(g.id, z.id)
        assertEquals(250, z.wt(ids[0]))
        assertEquals(g.blocked, z.blocked)
        assertEquals(-1, z.fresh)
        assertEquals(99, z.versions)
        assertFalse(z.preferPortraitCover)
    }

    // --- New 0.2.0 optimization regression tests ---

    @Test fun mergeTrackPoolsPreservesLocalPlaysAndDateOverRemote() {
        val local = listOf(
            Track("100001", "Idol", "1490256993", "YOASOBI", "THE BOOK", "https://a/local.jpg", plays = 42L, date = 1_700_000_000_000L),
        )
        val remote = listOf(
            Track("100001", "Idol", "1490256993", "YOASOBI", "THE BOOK", "https://a/remote.jpg", plays = 0L, date = 0L),
            Track("100002", "Idol (2024 Remastered)", "1490256993", "YOASOBI", "THE BOOK", "https://a/r2.jpg", plays = 0L, date = 0L),
            Track("100003", "Unheard B-Side", "1490256993", "YOASOBI", "EP", "https://a/r3.jpg", plays = 0L, date = 0L),
        )
        val merged = mergeTrackPools(local, remote)
        val t1 = merged.first { it.id == "100001" }
        assertEquals(42L, t1.plays)
        assertEquals(1_700_000_000_000L, t1.date)
        val t2 = merged.first { it.id == "100002" }
        assertEquals("same normalized key must inherit local plays", 42L, t2.plays)
        val t3 = merged.first { it.id == "100003" }
        assertEquals(0L, t3.plays)

        // With fresh = 0 (familiar only), scheduler must prefer tracks with local plays > 0.
        val familiarGroup = Group().apply { manual += "1490256993"; fresh = 0 }
        val picks = Scheduler(Random(7)).next(familiarGroup, mapOf("1490256993" to merged), emptySet(), emptyList(), 1)
        assertEquals("100001", picks.single().id)
    }

    @Test fun extractPortraitUrlHandlesOfficialAppleArtistHtml() {
        val htmlAmc = """
            <html><head>
            <meta property="og:image" content="https://is1-ssl.mzstatic.com/image/thumb/AMCArtistImages211/v4/36/61/28/id/ami-identity_cropped.png/1200x630cw.png">
            </head></html>
        """.trimIndent()
        val u1 = extractPortraitUrlFromArtistHtml(htmlAmc)
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/AMCArtistImages211/v4/36/61/28/id/ami-identity_cropped.png/{w}x{h}cc.jpg",
            u1,
        )
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/AMCArtistImages211/v4/36/61/28/id/ami-identity_cropped.png/300x300cc.jpg",
            fixArt(u1!!, size = 300, portraitCrop = true),
        )

        val htmlLogo = """<meta property="og:image" content="https://music.apple.com/assets/meta/apple-music-logo.png">"""
        assertNull(extractPortraitUrlFromArtistHtml(htmlLogo))
    }

    @Test fun selectStationCoversPrefersRealArtistPortraitsWithAlbumFallback() {
        val p1 = Artist("1", "A1", art = "https://a/alb1.jpg", portrait = "https://is1-ssl.mzstatic.com/p1.jpg")
        val p2 = Artist("2", "A2", art = "https://a/alb2.jpg", portrait = "https://is1-ssl.mzstatic.com/p2.jpg")
        val p3 = Artist("3", "A3", art = "https://a/alb3.jpg", portrait = "")
        val people = mapOf("1" to p1, "2" to p2, "3" to p3)

        val portraitCovers = selectStationCovers(listOf("1", "2", "3"), people, emptyMap(), emptyMap(), preferPortraitCover = true)
        assertEquals(
            listOf("https://is1-ssl.mzstatic.com/p1.jpg", "https://is1-ssl.mzstatic.com/p2.jpg", "https://a/alb1.jpg", "https://a/alb2.jpg"),
            portraitCovers,
        )

        val albumCovers = selectStationCovers(listOf("1", "2", "3"), people, emptyMap(), emptyMap(), preferPortraitCover = false)
        assertEquals(
            listOf("https://a/alb1.jpg", "https://a/alb2.jpg", "https://a/alb3.jpg", "https://is1-ssl.mzstatic.com/p1.jpg"),
            albumCovers,
        )
    }

    @Test fun sortPlaylistsFollowsAmOrderAndSupportsRecentlyAddedDescending() {
        val playlists = listOf(
            Playlist("p1", "Beta", count = 10, art = "", addedMs = 1000L, modifiedMs = 3000L, amOrderIndex = 1),
            Playlist("p2", "Alpha", count = 50, art = "", addedMs = 5000L, modifiedMs = 2000L, amOrderIndex = 0),
            Playlist("p3", "Gamma", count = 20, art = "", addedMs = 2000L, modifiedMs = 9000L, amOrderIndex = 2),
        )
        assertEquals(listOf("p2", "p1", "p3"), sortPlaylists(playlists, PlaylistSortMode.FOLLOW_AM).map { it.id })
        assertEquals(listOf("p2", "p3", "p1"), sortPlaylists(playlists, PlaylistSortMode.RECENTLY_ADDED).map { it.id })
        assertEquals(listOf("p3", "p1", "p2"), sortPlaylists(playlists, PlaylistSortMode.RECENTLY_UPDATED).map { it.id })
        assertEquals(listOf("p2", "p3", "p1"), sortPlaylists(playlists, PlaylistSortMode.TRACK_COUNT).map { it.id })
        assertEquals(listOf("p2", "p1", "p3"), sortPlaylists(playlists, PlaylistSortMode.TITLE).map { it.id })
    }

    @Test fun sortArtistsListRespectsRecentlyAddedAndPinsBlockedWhenRequested() {
        val list = listOf(
            Artist("1", "Old", count = 30, plays = 100, added = 1000L),
            Artist("2", "Newest", count = 2, plays = 5, added = 9000L),
            Artist("3", "Middle", count = 10, plays = 20, added = 5000L),
        )
        assertEquals(listOf("2", "3", "1"), sortArtistsList(list, sortMode = 3).map { it.id })
        // On blocks page, checked item "1" stays pinned first, remaining still obey sortMode = 3 (recently added).
        assertEquals(
            listOf("1", "2", "3"),
            sortArtistsList(list, sortMode = 3, pinCheckedFirst = true, isCheckedFn = { it == "1" }).map { it.id },
        )
    }

    @Test fun bandNamesWithAmpersandStaySoloWhenCollabOff() {
        val noCollabGroup = Group().apply { versions = 71 xor (1 shl 1) } // turn off flag 1 (合作演唱)
        val band = Artist("55555", "Mumford & Sons")
        val track = Track("88888", "I Will Wait", "55555", "Mumford & Sons")
        assertTrue(noCollabGroup.accept(track, band, emptySet(), emptySet()))

        val customBand = Artist("66666", "Foo & Bar Custom Duo")
        val customTrack = Track("88889", "Solo Track", "66666", "Foo & Bar Custom Duo")
        assertTrue("exact owner match must stay solo even if unlisted", noCollabGroup.accept(customTrack, customBand, emptySet(), emptySet()))
    }

    @Test fun collectNewQueueIdsHandlesDelayedItemsAndMarksIncompletePending() {
        var elapsed = 0L
        var res: QueueIdCollection? = null
        collectNewQueueIds(
            expectedCount = 4,
            maxAttempts = 12,
            pollDelayMs = 60L,
            readNow = { if (elapsed < 360L) listOf(101L) else listOf(101L, 102L, 103L, 104L) },
            scheduleNext = { d, block -> elapsed += d; block() },
            done = { res = it },
        )
        val doneRes = checkNotNull(res)
        assertEquals(listOf(101L, 102L, 103L, 104L), doneRes.confirmedIds)
        assertFalse(doneRes.idsPending)

        var partialRes: QueueIdCollection? = null
        collectNewQueueIds(
            expectedCount = 4,
            maxAttempts = 5,
            pollDelayMs = 60L,
            readNow = { listOf(101L, 102L) },
            scheduleNext = { _, block -> block() },
            done = { partialRes = it },
        )
        val donePartial = checkNotNull(partialRes)
        assertEquals(listOf(101L, 102L), donePartial.confirmedIds)
        assertTrue(donePartial.idsPending)
    }

    @Test fun schedulerEditingDoesNotImmediatelyRepeatCurrentTrack() {
        val singleArtistGroup = Group().apply { manual += "10110" }
        val t1 = Track("101101", "Current Song", "10110", "A")
        val t2 = Track("101102", "Next Song", "10110", "A")
        val out = Scheduler(Random(1)).next(
            g = singleArtistGroup,
            pools = mapOf("10110" to listOf(t1, t2)),
            known = emptySet(),
            queued = emptyList(),
            n = 1,
            currentTrack = t1,
        )
        assertEquals("101102", out.single().id)
    }

    @Test fun artistJsonIsBackwardCompatibleWithSevenFieldsAndPersistsPortrait() {
        val oldArr = JSONArray(listOf("1490256993", "YOASOBI", "https://a/alb.jpg", 12, 88L, 1000L, "99999"))
        val readOld = Artist.read(oldArr)
        assertEquals("", readOld.portrait)
        assertEquals("https://a/alb.jpg", readOld.displayArt)

        val withPortrait = readOld.copy(portrait = "https://is1-ssl.mzstatic.com/p.jpg")
        val roundTrip = Artist.read(JSONArray(withPortrait.json().toString()))
        assertEquals("https://is1-ssl.mzstatic.com/p.jpg", roundTrip.portrait)
        assertEquals("https://is1-ssl.mzstatic.com/p.jpg", roundTrip.displayArt)
    }

    @Test fun storefrontCountryAndAccountScopeMapping() {
        assertEquals("jp", storefrontToCountry("143462-9,29"))
        assertEquals("us", storefrontToCountry("143441"))
        assertEquals("cn", storefrontToCountry("143465"))
        val s1 = computeAccountScope("143465", "tokA")
        val s2 = computeAccountScope("143462", "tokB")
        assertTrue(s1 != s2 && s1 != "default")
    }

    @Test fun parseEditorialPlaylistHtmlExtractsOfficialCoverAndTracks() {
        val sampleHtml = """
            <html><head>
            <meta property="og:image" content="https://is1-ssl.mzstatic.com/image/thumb/Features/v4/aa/bb/cc/og.png/1200x630SC.jpg">
            </head><body>
            <script id="serialized-server-data" type="application/json">
            [{
              "data": {
                "sections": [
                  {
                    "artwork": {"dictionary": {"url": "https://is1-ssl.mzstatic.com/image/thumb/Features/v4/11/22/33/cover.png/{w}x{h}bb.{f}"}},
                    "itemKind": "trackLockup",
                    "items": [
                      {
                        "title": "夜に駆ける",
                        "contentDescriptor": {"identifiers": {"storeAdamID": "1543554211"}},
                        "subtitleLinks": [{"title": "YOASOBI", "segue": {"destination": {"contentDescriptor": {"identifiers": {"storeAdamID": "1490256993"}}}}}],
                        "tertiaryLinks": [{"title": "THE BOOK"}],
                        "artwork": {"dictionary": {"url": "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/t1.jpg/{w}x{h}bb.{f}"}}
                      },
                      {
                        "title": "Lemon",
                        "contentDescriptor": {"identifiers": {"storeAdamID": "1348573921"}},
                        "subtitleLinks": [{"title": "Kenshi Yonezu", "segue": {"destination": {"contentDescriptor": {"identifiers": {"storeAdamID": "530814268"}}}}}],
                        "tertiaryLinks": [{"title": "STRAY SHEEP"}],
                        "artwork": {"dictionary": {"url": "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/t2.jpg/{w}x{h}bb.{f}"}}
                      }
                    ]
                  }
                ]
              }
            }]
            </script>
            </body></html>
        """.trimIndent()
        val parsed = checkNotNull(parseEditorialPlaylistHtml(sampleHtml))
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Features/v4/11/22/33/cover.png/{w}x{h}bb.{f}", parsed.coverUrl)
        assertEquals(2, parsed.tracks.size)
        assertEquals("1543554211", parsed.tracks[0].id)
        assertEquals("1490256993", parsed.tracks[0].aid)
        assertEquals("YOASOBI", parsed.tracks[0].name)
        assertEquals("THE BOOK", parsed.tracks[0].album)
        assertTrue(parsed.tracks[0].playlistOrder > parsed.tracks[1].playlistOrder)
    }

    @Test fun extractPlaylistGlobalIdAndEffectiveCoversFallback() {
        assertEquals("pl.f4d106fed2bd41149aaacabb233eb5eb", extractPlaylistGlobalId("", "https://music.apple.com/cn/playlist/hits/pl.f4d106fed2bd41149aaacabb233eb5eb"))
        assertEquals("pl.u-abc123", extractPlaylistGlobalId("pl.u-abc123"))

        val localPl = Playlist("1", "Jpop", 177, art = "", coverUrls = listOf("https://a/1.jpg", "https://a/2.jpg"))
        assertEquals(listOf("https://a/1.jpg", "https://a/2.jpg"), localPl.effectiveCovers)

        val officialPl = Playlist("2", "爱不释耳", 50, art = "https://a/official.jpg", coverUrls = listOf("https://a/1.jpg"))
        assertEquals(listOf("https://a/official.jpg"), officialPl.effectiveCovers)
    }

    @Test fun artistsFromPlaylistRanksByPlaylistRecentlyAddedTrackOrder() {
        // Track from Artist B was added to THIS playlist most recently (playlistOrder=100),
        // even though Artist A has a newer library date (9999999L) and more songs!
        val playlistTracks = listOf(
            Track("300001", "Newest In Playlist", "20002", "Artist B", date = 1000L, playlistOrder = 100L),
            Track("300002", "Older 1", "20001", "Artist A", date = 9_999_999L, playlistOrder = 50L),
            Track("300003", "Older 2", "20001", "Artist A", date = 9_999_999L, playlistOrder = 40L),
        )
        val extracted = artistsFromPlaylist(playlistTracks)
        val sortedByRecentlyAdded = sortArtistsList(extracted, sortMode = 3)
        assertEquals(listOf("20002", "20001"), sortedByRecentlyAdded.map { it.id })
    }

    @Test fun logarithmicWeightSliderMapsPresetsSymmetricallyWithCenterOneX() {
        assertEquals(25, weightFromLogPos(0))
        assertEquals(50, weightFromLogPos(50))
        assertEquals(100, weightFromLogPos(100))
        assertEquals(200, weightFromLogPos(150))
        assertEquals(400, weightFromLogPos(200))

        // Every common preset round-trips cleanly
        for (w in listOf(25, 50, 75, 100, 150, 200, 250, 300, 350, 400)) {
            assertEquals("round-trip failed for $w", w, weightFromLogPos(logPosFromWeight(w)))
        }
        // Monotonic non-decreasing across full 0..200 slider span
        var prev = 0
        for (pos in 0..200) {
            val cur = weightFromLogPos(pos)
            assertTrue("pos=$pos cur=$cur prev=$prev", cur >= prev)
            prev = cur
        }
    }

    @Test fun weightFormattingTierAndSharePercentMath() {
        assertEquals("0.25×", formatWeightMult(25))
        assertEquals("0.5×", formatWeightMult(50))
        assertEquals("1×", formatWeightMult(100))
        assertEquals("1.5×", formatWeightMult(150))
        assertEquals("2×", formatWeightMult(200))
        assertEquals("4×", formatWeightMult(400))

        assertEquals(WeightTier.LOW, weightTier(50))
        assertEquals(WeightTier.NORMAL, weightTier(100))
        assertEquals(WeightTier.HIGH, weightTier(200))

        assertEquals(50.0, weightSharePercent(200, selectedCount = 1, otherSum = 200), 0.01)
        assertEquals(25.0, weightSharePercent(100, selectedCount = 2, otherSum = 200), 0.01)
    }

    @Test fun frostedBackdropWashCalibratesReadableContrastInDarkAndLight() {
        fun contrastWithText(bgColor: Int, dark: Boolean, alpha: Float): Float {
            val textColor = if (dark) RadioColors.Dark.text else RadioColors.Light.text
            val fgLum = RadioFrostedPalette.relativeLuminance(
                (textColor shr 16) and 0xFF,
                (textColor shr 8) and 0xFF,
                textColor and 0xFF,
            )
            val (r, g, b) = RadioFrostedPalette.compositeRgb(
                (bgColor shr 16) and 0xFF,
                (bgColor shr 8) and 0xFF,
                bgColor and 0xFF,
                if (dark) 24 else 250,
                if (dark) 24 else 250,
                if (dark) 28 else 252,
                alpha,
            )
            val bgLum = RadioFrostedPalette.relativeLuminance(r, g, b)
            return (maxOf(bgLum, fgLum) + 0.05f) / (minOf(bgLum, fgLum) + 0.05f)
        }

        // Pure white samples under dark mode boost wash alpha to meet WCAG >= 4.5:1 contrast
        val brightSamples = IntArray(36) { 0xFFFFFFFF.toInt() }
        val darkWashAlpha = RadioFrostedPalette.computeWashAlpha(brightSamples, dark = true)
        assertTrue("Expected elevated wash alpha on bright background: $darkWashAlpha", darkWashAlpha > 0.50f)
        assertTrue("Expected >= 4.5 contrast in dark mode", contrastWithText(0xFFFFFFFF.toInt(), true, darkWashAlpha) >= 4.5f)

        // Pure black samples under light mode meet WCAG >= 4.5:1 contrast with light wash
        val darkSamples = IntArray(36) { 0xFF000000.toInt() }
        val lightWashAlpha = RadioFrostedPalette.computeWashAlpha(darkSamples, dark = false)
        assertTrue("Expected light wash alpha >= 0.58: $lightWashAlpha", lightWashAlpha >= 0.58f)
        assertTrue("Expected >= 4.5 contrast in light mode", contrastWithText(0xFF000000.toInt(), false, lightWashAlpha) >= 4.5f)

        // Matching dark background in dark mode stays translucent
        val matchingDarkAlpha = RadioFrostedPalette.computeWashAlpha(darkSamples, dark = true)
        assertEquals(0.42f, matchingDarkAlpha, 0.001f)
    }

    @Test fun emptyQueueInsertionModeFallsBackToImmediatePlay() {
        assertEquals(5, resolveEffectiveInsertionMode(requestedHow = 5, hasCurrentItem = false))
        assertEquals(5, resolveEffectiveInsertionMode(requestedHow = 3, hasCurrentItem = false))
        assertEquals(5, resolveEffectiveInsertionMode(requestedHow = 2, hasCurrentItem = false))
        assertEquals(3, resolveEffectiveInsertionMode(requestedHow = 3, hasCurrentItem = true))
        assertEquals(2, resolveEffectiveInsertionMode(requestedHow = 2, hasCurrentItem = true))
    }

    @Test fun coldStartServiceRetrySucceedsCancelsAndTimesOutCleanly() {
        // Succeeds on 3rd attempt
        var tries = 0
        var ready = false
        var timedOut = false
        retryAsyncUntilReady(
            maxAttempts = 5,
            delayMs = 100L,
            isActive = { true },
            attemptOnce = { onNotReady ->
                tries++
                if (tries >= 3) ready = true else onNotReady()
            },
            scheduleNext = { _, block -> block() },
            onTimeout = { timedOut = true },
        )
        assertEquals(3, tries)
        assertTrue(ready)
        assertFalse(timedOut)

        // Stops immediately if cancelled mid-retry
        var cancelTries = 0
        var active = true
        var cancelTimedOut = false
        retryAsyncUntilReady(
            maxAttempts = 5,
            delayMs = 100L,
            isActive = { active },
            attemptOnce = { onNotReady ->
                cancelTries++
                if (cancelTries == 2) active = false
                onNotReady()
            },
            scheduleNext = { _, block -> block() },
            onTimeout = { cancelTimedOut = true },
        )
        assertEquals(2, cancelTries)
        assertFalse(cancelTimedOut)

        // Calls onTimeout after maxAttempts
        var timeoutTries = 0
        var hitTimeout = false
        retryAsyncUntilReady(
            maxAttempts = 4,
            delayMs = 100L,
            isActive = { true },
            attemptOnce = { onNotReady -> timeoutTries++; onNotReady() },
            scheduleNext = { _, block -> block() },
            onTimeout = { hitTimeout = true },
        )
        assertEquals(4, timeoutTries)
        assertTrue(hitTimeout)
    }
}
