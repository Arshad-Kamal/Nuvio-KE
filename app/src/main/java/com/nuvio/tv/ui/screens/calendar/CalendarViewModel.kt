package com.nuvio.tv.ui.screens.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.calendar.CalendarLoadResult
import com.nuvio.tv.core.calendar.CalendarRepository
import com.nuvio.tv.core.calendar.buildCalendarAgenda
import com.nuvio.tv.core.calendar.buildCalendarFollowSet
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class CalendarViewModel internal constructor(
    private val calendarRepository: CalendarRepository,
    private val libraryRepository: LibraryRepository,
    private val watchProgressRepository: WatchProgressRepository,
    private val profileManager: ProfileManager,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowProvider: () -> Long = System::currentTimeMillis,
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault
) : ViewModel() {

    @Inject
    constructor(
        calendarRepository: CalendarRepository,
        libraryRepository: LibraryRepository,
        watchProgressRepository: WatchProgressRepository,
        profileManager: ProfileManager
    ) : this(
        calendarRepository = calendarRepository,
        libraryRepository = libraryRepository,
        watchProgressRepository = watchProgressRepository,
        profileManager = profileManager,
        computeDispatcher = Dispatchers.Default,
        nowProvider = System::currentTimeMillis,
        zoneIdProvider = ZoneId::systemDefault
    )

    private val _uiState = MutableStateFlow<CalendarUiState>(CalendarUiState.Loading)
    val uiState: StateFlow<CalendarUiState> = _uiState.asStateFlow()

    private val retryRequest = MutableStateFlow<Pair<Int, Int>?>(null)
    private var nextRetryNonce = 0
    private var handledRetryNonce = 0

    init {
        viewModelScope.launch {
            combine(profileManager.activeProfileId, retryRequest) { profileId, retry ->
                profileId to retry
            }.collectLatest { (profileId, retry) ->
                val isPendingRetry = retry != null && retry.second > handledRetryNonce
                if (isPendingRetry) handledRetryNonce = retry.second
                val force = isPendingRetry && retry.first == profileId
                loadForProfile(profileId = profileId, force = force)
            }
        }
    }

    fun retry() {
        nextRetryNonce += 1
        retryRequest.value = profileManager.activeProfileId.value to nextRetryNonce
    }

    private suspend fun loadForProfile(profileId: Int, force: Boolean) {
        _uiState.value = CalendarUiState.Loading
        val loadResult = if (force) {
            calendarRepository.refresh(profileId, force = true)
        } else {
            calendarRepository.getOrRefresh(profileId)
        }
        val snapshot = when (loadResult) {
            is CalendarLoadResult.Ready -> loadResult.snapshot
            is CalendarLoadResult.Error -> loadResult.cachedSnapshot
        }
        if (snapshot == null) {
            val errorMessage = (loadResult as? CalendarLoadResult.Error)?.cause?.message
            _uiState.value = CalendarUiState.Error(errorMessage)
            return
        }

        combine(
            libraryRepository.libraryItems,
            watchProgressRepository.allProgress,
            watchProgressRepository.watchedItems
        ) { libraryItems, allProgress, watchedItems ->
            Triple(libraryItems, allProgress, watchedItems)
        }.collectLatest { (libraryItems, allProgress, watchedItems) ->
            val followed = withContext(computeDispatcher) {
                buildCalendarFollowSet(libraryItems, allProgress, watchedItems)
            }
            if (followed.isEmpty()) {
                _uiState.value = CalendarUiState.EmptyNoSeries
                return@collectLatest
            }
            val watchedShowEpisodes = watchProgressRepository.getWatchedShowEpisodes()
            val agenda = withContext(computeDispatcher) {
                buildCalendarAgenda(
                    followed = followed,
                    entries = snapshot.entries,
                    watchedEpisodesByContentId = watchedShowEpisodes,
                    nowEpochMs = nowProvider(),
                    horizonEndEpochMs = snapshot.horizonEndEpochMs,
                    zoneId = zoneIdProvider()
                )
            }
            _uiState.value = if (agenda.days.isEmpty()) {
                CalendarUiState.EmptyNothingAhead
            } else {
                CalendarUiState.Content(agenda)
            }
        }
    }
}
