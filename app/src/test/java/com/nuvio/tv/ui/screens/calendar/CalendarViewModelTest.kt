package com.nuvio.tv.ui.screens.calendar

import com.nuvio.tv.core.calendar.CalendarCacheSnapshot
import com.nuvio.tv.core.calendar.CalendarLoadResult
import com.nuvio.tv.core.calendar.CalendarRepository
import com.nuvio.tv.core.calendar.SimklCalendarEntry
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CalendarViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val nowEpochMs = Instant.parse("2026-12-05T12:00:00Z").toEpochMilli()
    private val horizonEndEpochMs = Instant.parse("2027-01-06T12:00:00Z").toEpochMilli()

    private lateinit var calendarRepository: CalendarRepository
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var watchProgressRepository: WatchProgressRepository
    private lateinit var profileManager: ProfileManager

    private lateinit var activeProfileId: MutableStateFlow<Int>
    private lateinit var libraryItems: MutableStateFlow<List<LibraryEntry>>
    private lateinit var allProgress: MutableStateFlow<List<WatchProgress>>
    private lateinit var watchedItems: MutableStateFlow<List<WatchedItem>>

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        calendarRepository = mockk()
        libraryRepository = mockk()
        watchProgressRepository = mockk()
        profileManager = mockk()

        activeProfileId = MutableStateFlow(1)
        libraryItems = MutableStateFlow(emptyList())
        allProgress = MutableStateFlow(emptyList())
        watchedItems = MutableStateFlow(emptyList())

        every { profileManager.activeProfileId } returns activeProfileId
        every { libraryRepository.libraryItems } returns libraryItems
        every { watchProgressRepository.allProgress } returns allProgress
        every { watchProgressRepository.watchedItems } returns watchedItems
        coEvery { watchProgressRepository.getWatchedShowEpisodes() } returns emptyMap()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): CalendarViewModel = CalendarViewModel(
        calendarRepository = calendarRepository,
        libraryRepository = libraryRepository,
        watchProgressRepository = watchProgressRepository,
        profileManager = profileManager,
        computeDispatcher = testDispatcher,
        nowProvider = { nowEpochMs },
        zoneIdProvider = { ZoneOffset.UTC }
    )

    @Test
    fun `emits Loading on startup, while retry is in flight, and across a profile switch`() = runTest(testDispatcher) {
        libraryItems.value = listOf(librarySeries(id = "tt1000001", name = "Sintel"))
        val initialDeferred = CompletableDeferred<CalendarLoadResult>()
        val retryDeferred = CompletableDeferred<CalendarLoadResult>()
        val profile2Deferred = CompletableDeferred<CalendarLoadResult>()

        coEvery { calendarRepository.getOrRefresh(1) } coAnswers { initialDeferred.await() }
        coEvery { calendarRepository.refresh(1, force = true) } coAnswers { retryDeferred.await() }
        coEvery { calendarRepository.getOrRefresh(2) } coAnswers { profile2Deferred.await() }

        val vm = createViewModel()
        assertEquals(CalendarUiState.Loading, vm.uiState.value)
        runCurrent()
        assertEquals(CalendarUiState.Loading, vm.uiState.value)

        initialDeferred.complete(
            CalendarLoadResult.Error(cause = IOException("offline"), cachedSnapshot = null)
        )
        advanceUntilIdle()
        assertTrue(vm.uiState.value is CalendarUiState.Error)

        vm.retry()
        runCurrent()
        assertEquals(CalendarUiState.Loading, vm.uiState.value)

        retryDeferred.complete(
            CalendarLoadResult.Ready(
                snapshot = snapshotWith(sampleEntry(imdbId = "tt1000001")),
                fromCache = false,
                stale = false
            )
        )
        advanceUntilIdle()
        assertTrue(vm.uiState.value is CalendarUiState.Content)

        activeProfileId.value = 2
        runCurrent()
        assertEquals(CalendarUiState.Loading, vm.uiState.value)

        profile2Deferred.complete(
            CalendarLoadResult.Ready(snapshot = snapshotWith(), fromCache = false, stale = false)
        )
        advanceUntilIdle()
        assertEquals(CalendarUiState.EmptyNothingAhead, vm.uiState.value)
    }

    @Test
    fun `empty follow set maps to EmptyNoSeries`() = runTest(testDispatcher) {
        coEvery { calendarRepository.getOrRefresh(1) } returns CalendarLoadResult.Ready(
            snapshot = snapshotWith(sampleEntry()),
            fromCache = true,
            stale = false
        )

        val vm = createViewModel()
        advanceUntilIdle()

        assertEquals(CalendarUiState.EmptyNoSeries, vm.uiState.value)
    }

    @Test
    fun `followed series with no scheduled episodes maps to EmptyNothingAhead`() = runTest(testDispatcher) {
        libraryItems.value = listOf(librarySeries(id = "tt9999999", name = "Quiet Show"))
        coEvery { calendarRepository.getOrRefresh(1) } returns CalendarLoadResult.Ready(
            snapshot = snapshotWith(sampleEntry(imdbId = "tt1000001")),
            fromCache = false,
            stale = false
        )

        val vm = createViewModel()
        advanceUntilIdle()

        assertEquals(CalendarUiState.EmptyNothingAhead, vm.uiState.value)
    }

    @Test
    fun `failed fetch with no cache maps to Error and retry forces refresh`() = runTest(testDispatcher) {
        libraryItems.value = listOf(librarySeries(id = "tt1000001", name = "Sintel"))
        coEvery { calendarRepository.getOrRefresh(1) } returns CalendarLoadResult.Error(
            cause = IOException("network down"),
            cachedSnapshot = null
        )
        coEvery { calendarRepository.refresh(1, force = true) } returns CalendarLoadResult.Ready(
            snapshot = snapshotWith(sampleEntry(imdbId = "tt1000001")),
            fromCache = false,
            stale = false
        )

        val vm = createViewModel()
        advanceUntilIdle()

        val errorState = vm.uiState.value
        assertTrue(errorState is CalendarUiState.Error)
        assertEquals("network down", (errorState as CalendarUiState.Error).message)

        vm.retry()
        advanceUntilIdle()

        val contentState = vm.uiState.value
        assertTrue(contentState is CalendarUiState.Content)
        assertEquals(1, (contentState as CalendarUiState.Content).agenda.days.size)
        coVerify(exactly = 1) { calendarRepository.refresh(1, force = true) }
    }

    @Test
    fun `failed fetch with stale cached snapshot still shows Content`() = runTest(testDispatcher) {
        libraryItems.value = listOf(librarySeries(id = "tt1000001", name = "Sintel"))
        coEvery { calendarRepository.getOrRefresh(1) } returns CalendarLoadResult.Error(
            cause = IOException("offline"),
            cachedSnapshot = snapshotWith(sampleEntry(imdbId = "tt1000001"))
        )

        val vm = createViewModel()
        advanceUntilIdle()

        val contentState = vm.uiState.value
        assertTrue(contentState is CalendarUiState.Content)
        assertEquals(1, (contentState as CalendarUiState.Content).agenda.days.size)
    }

    @Test
    fun `profile change reloads calendar for the new profile`() = runTest(testDispatcher) {
        libraryItems.value = listOf(librarySeries(id = "tt1000001", name = "Sintel"))
        coEvery { calendarRepository.getOrRefresh(1) } returns CalendarLoadResult.Ready(
            snapshot = snapshotWith(sampleEntry(imdbId = "tt1000001")),
            fromCache = true,
            stale = false
        )
        coEvery { calendarRepository.getOrRefresh(2) } returns CalendarLoadResult.Ready(
            snapshot = snapshotWith(),
            fromCache = false,
            stale = false
        )

        val vm = createViewModel()
        advanceUntilIdle()
        assertTrue(vm.uiState.value is CalendarUiState.Content)

        activeProfileId.value = 2
        advanceUntilIdle()

        assertEquals(CalendarUiState.EmptyNothingAhead, vm.uiState.value)
        coVerify(exactly = 1) { calendarRepository.getOrRefresh(1) }
        coVerify(exactly = 1) { calendarRepository.getOrRefresh(2) }
    }

    @Test
    fun `retry issued for the old profile does not force or clobber the new profile load`() = runTest(testDispatcher) {
        libraryItems.value = listOf(librarySeries(id = "tt1000001", name = "Sintel"))
        val retryProfile1 = CompletableDeferred<CalendarLoadResult>()

        coEvery { calendarRepository.getOrRefresh(1) } returns CalendarLoadResult.Error(
            cause = IOException("offline"),
            cachedSnapshot = null
        )
        coEvery { calendarRepository.refresh(1, force = true) } coAnswers { retryProfile1.await() }
        coEvery { calendarRepository.getOrRefresh(2) } returns CalendarLoadResult.Ready(
            snapshot = snapshotWith(),
            fromCache = true,
            stale = false
        )

        val vm = createViewModel()
        advanceUntilIdle()
        assertTrue(vm.uiState.value is CalendarUiState.Error)

        // Start a retry on profile 1, then switch to profile 2 while it is in flight.
        vm.retry()
        runCurrent()
        assertEquals(CalendarUiState.Loading, vm.uiState.value)

        activeProfileId.value = 2
        advanceUntilIdle()
        assertEquals(CalendarUiState.EmptyNothingAhead, vm.uiState.value)

        // Completing the old profile's retry must not overwrite profile 2's state.
        retryProfile1.complete(
            CalendarLoadResult.Ready(
                snapshot = snapshotWith(sampleEntry(imdbId = "tt1000001")),
                fromCache = false,
                stale = false
            )
        )
        advanceUntilIdle()
        assertEquals(CalendarUiState.EmptyNothingAhead, vm.uiState.value)
        coVerify(exactly = 0) { calendarRepository.refresh(2, force = true) }
        coVerify(exactly = 1) { calendarRepository.getOrRefresh(2) }
    }

    @Test
    fun `retry issued immediately before a profile switch does not force-refresh the new profile`() = runTest(testDispatcher) {
        libraryItems.value = listOf(librarySeries(id = "tt1000001", name = "Sintel"))
        coEvery { calendarRepository.getOrRefresh(1) } returns CalendarLoadResult.Error(
            cause = IOException("offline"),
            cachedSnapshot = null
        )
        coEvery { calendarRepository.getOrRefresh(2) } returns CalendarLoadResult.Ready(
            snapshot = snapshotWith(),
            fromCache = true,
            stale = false
        )

        val vm = createViewModel()
        advanceUntilIdle()

        // Both mutations happen before the collector resumes.
        vm.retry()
        activeProfileId.value = 2
        advanceUntilIdle()

        assertEquals(CalendarUiState.EmptyNothingAhead, vm.uiState.value)
        coVerify(exactly = 0) { calendarRepository.refresh(2, force = true) }
        coVerify(exactly = 1) { calendarRepository.getOrRefresh(2) }
    }

    @Test
    fun `retry issued for profile 2 does not force or clobber switch back to profile 1`() = runTest(testDispatcher) {
        activeProfileId.value = 2
        libraryItems.value = listOf(librarySeries(id = "tt1000001", name = "Sintel"))
        val retryProfile2 = CompletableDeferred<CalendarLoadResult>()

        coEvery { calendarRepository.getOrRefresh(2) } returns CalendarLoadResult.Error(
            cause = IOException("offline"),
            cachedSnapshot = null
        )
        coEvery { calendarRepository.refresh(2, force = true) } coAnswers { retryProfile2.await() }
        coEvery { calendarRepository.getOrRefresh(1) } returns CalendarLoadResult.Ready(
            snapshot = snapshotWith(),
            fromCache = true,
            stale = false
        )

        val vm = createViewModel()
        advanceUntilIdle()
        assertTrue(vm.uiState.value is CalendarUiState.Error)

        vm.retry()
        runCurrent()
        assertEquals(CalendarUiState.Loading, vm.uiState.value)

        activeProfileId.value = 1
        advanceUntilIdle()
        assertEquals(CalendarUiState.EmptyNothingAhead, vm.uiState.value)

        retryProfile2.complete(
            CalendarLoadResult.Ready(
                snapshot = snapshotWith(sampleEntry(imdbId = "tt1000001")),
                fromCache = false,
                stale = false
            )
        )
        advanceUntilIdle()
        assertEquals(CalendarUiState.EmptyNothingAhead, vm.uiState.value)
        coVerify(exactly = 0) { calendarRepository.refresh(1, force = true) }
        coVerify(exactly = 1) { calendarRepository.getOrRefresh(1) }
    }

    @Test
    fun `retry issued immediately before switching from profile 2 to profile 1 does not force-refresh profile 1`() = runTest(testDispatcher) {
        activeProfileId.value = 2
        libraryItems.value = listOf(librarySeries(id = "tt1000001", name = "Sintel"))
        coEvery { calendarRepository.getOrRefresh(2) } returns CalendarLoadResult.Error(
            cause = IOException("offline"),
            cachedSnapshot = null
        )
        coEvery { calendarRepository.getOrRefresh(1) } returns CalendarLoadResult.Ready(
            snapshot = snapshotWith(),
            fromCache = true,
            stale = false
        )

        val vm = createViewModel()
        advanceUntilIdle()

        vm.retry()
        activeProfileId.value = 1
        advanceUntilIdle()

        assertEquals(CalendarUiState.EmptyNothingAhead, vm.uiState.value)
        coVerify(exactly = 0) { calendarRepository.refresh(1, force = true) }
        coVerify(exactly = 1) { calendarRepository.getOrRefresh(1) }
    }

    @Test
    fun `library, watch progress, and watched item updates re-derive the agenda reactively`() = runTest(testDispatcher) {
        coEvery { calendarRepository.getOrRefresh(1) } returns CalendarLoadResult.Ready(
            snapshot = snapshotWith(
                sampleEntry(imdbId = "tt1000001", showTitle = "Sintel", season = 1, episode = 1),
                sampleEntry(imdbId = "tt2000002", showTitle = "Spring", season = 1, episode = 2)
            ),
            fromCache = true,
            stale = false
        )

        val vm = createViewModel()
        advanceUntilIdle()
        assertEquals(CalendarUiState.EmptyNoSeries, vm.uiState.value)

        // 1. Adding a library series re-derives Content without manual retry.
        libraryItems.value = listOf(librarySeries(id = "tt1000001", name = "Sintel"))
        advanceUntilIdle()
        val afterLibrary = vm.uiState.value as CalendarUiState.Content
        assertEquals(listOf("tt1000001"), afterLibrary.agenda.days.single().episodes.map { it.contentId })
        assertFalse(afterLibrary.agenda.days.single().episodes.single().isWatched)

        // 2. Adding a watch-progress row for a second series adds it to the agenda.
        allProgress.value = listOf(watchProgress(contentId = "tt2000002", name = "Spring"))
        advanceUntilIdle()
        val afterProgress = vm.uiState.value as CalendarUiState.Content
        assertEquals(
            setOf("tt1000001", "tt2000002"),
            afterProgress.agenda.days.single().episodes.mapTo(HashSet()) { it.contentId }
        )

        // 3. Emitting a watched item re-consults getWatchedShowEpisodes() and marks the episode watched.
        coEvery { watchProgressRepository.getWatchedShowEpisodes() } returns mapOf(
            "tt1000001" to setOf(1 to 1)
        )
        watchedItems.value = listOf(watchedItem(contentId = "tt1000001", title = "Sintel"))
        advanceUntilIdle()
        val afterWatched = vm.uiState.value as CalendarUiState.Content
        val sintelEpisode = afterWatched.agenda.days.single().episodes.first { it.contentId == "tt1000001" }
        assertTrue(sintelEpisode.isWatched)

        coVerify(exactly = 1) { calendarRepository.getOrRefresh(1) }
        coVerify(exactly = 3) { watchProgressRepository.getWatchedShowEpisodes() }
    }

    @Test
    fun `episode subtitle formatting handles aired, upcoming, timeless, and untitled entries`() {
        assertEquals(
            "21:00 \u00B7 The Proposal",
            formatCalendarEpisodeSubtitle(
                isAired = false,
                hasAirTime = true,
                airLocalTime = LocalTime.of(21, 0),
                episodeTitle = "The Proposal",
                airedTimeFormat = { "Aired $it" },
                airedOnlyLabel = "Aired"
            )
        )
        assertEquals(
            "Aired 21:00 \u00B7 The Long Night",
            formatCalendarEpisodeSubtitle(
                isAired = true,
                hasAirTime = true,
                airLocalTime = LocalTime.of(21, 0),
                episodeTitle = "The Long Night",
                airedTimeFormat = { "Aired $it" },
                airedOnlyLabel = "Aired"
            )
        )
        assertEquals(
            "The Breakup",
            formatCalendarEpisodeSubtitle(
                isAired = false,
                hasAirTime = false,
                airLocalTime = null,
                episodeTitle = "The Breakup",
                airedTimeFormat = { "Aired $it" },
                airedOnlyLabel = "Aired"
            )
        )
        assertEquals(
            "The Long Night",
            formatCalendarEpisodeSubtitle(
                isAired = true,
                hasAirTime = false,
                airLocalTime = null,
                episodeTitle = "The Long Night",
                airedTimeFormat = { "Aired $it" },
                airedOnlyLabel = "Aired"
            )
        )
        assertEquals(
            "21:00",
            formatCalendarEpisodeSubtitle(
                isAired = false,
                hasAirTime = true,
                airLocalTime = LocalTime.of(21, 0),
                episodeTitle = null,
                airedTimeFormat = { "Aired $it" },
                airedOnlyLabel = "Aired"
            )
        )
        assertEquals(
            "Aired 21:00",
            formatCalendarEpisodeSubtitle(
                isAired = true,
                hasAirTime = true,
                airLocalTime = LocalTime.of(21, 0),
                episodeTitle = null,
                airedTimeFormat = { "Aired $it" },
                airedOnlyLabel = "Aired"
            )
        )
        assertEquals(
            "Aired",
            formatCalendarEpisodeSubtitle(
                isAired = true,
                hasAirTime = false,
                airLocalTime = null,
                episodeTitle = null,
                airedTimeFormat = { "Aired $it" },
                airedOnlyLabel = "Aired"
            )
        )
        assertEquals(
            "",
            formatCalendarEpisodeSubtitle(
                isAired = false,
                hasAirTime = false,
                airLocalTime = null,
                episodeTitle = null,
                airedTimeFormat = { "Aired $it" },
                airedOnlyLabel = "Aired"
            )
        )
    }

    private fun snapshotWith(vararg entries: SimklCalendarEntry): CalendarCacheSnapshot =
        CalendarCacheSnapshot(
            fetchedAtEpochMs = nowEpochMs,
            horizonEndEpochMs = horizonEndEpochMs,
            entries = entries.toList()
        )

    private fun sampleEntry(
        imdbId: String = "tt1000001",
        showTitle: String = "Sintel",
        season: Int = 1,
        episode: Int = 1
    ): SimklCalendarEntry = SimklCalendarEntry(
        simklId = 101L,
        imdbId = imdbId,
        tmdbId = null,
        showTitle = showTitle,
        posterPath = null,
        fanartPath = null,
        season = season,
        episode = episode,
        episodeTitle = "The Proposal",
        airInstantEpochMs = Instant.parse("2026-12-05T21:00:00Z").toEpochMilli(),
        airDateIso = "2026-12-05",
        hasAirTime = true
    )

    private fun librarySeries(id: String, name: String): LibraryEntry = LibraryEntry(
        id = id,
        type = "series",
        name = name,
        poster = null,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        addonBaseUrl = null,
        listedAt = 100L,
        trackerList = null
    )

    private fun watchProgress(contentId: String, name: String): WatchProgress = WatchProgress(
        contentId = contentId,
        contentType = "series",
        name = name,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "$contentId:1:1",
        season = 1,
        episode = 1,
        episodeTitle = "Ep 1",
        position = 100L,
        duration = 1000L,
        lastWatched = 200L
    )

    private fun watchedItem(contentId: String, title: String): WatchedItem = WatchedItem(
        contentId = contentId,
        contentType = "series",
        title = title,
        season = 1,
        episode = 1,
        watchedAt = 300L,
        poster = null,
        backdrop = null
    )
}
