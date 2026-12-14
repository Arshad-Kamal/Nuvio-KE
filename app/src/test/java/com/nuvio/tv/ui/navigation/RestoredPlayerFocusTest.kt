package com.nuvio.tv.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

/** Spec 164 P5 (Arshad 404603cb): a restored player leaves for Details on the episode playing when it died. */
class RestoredPlayerFocusTest {

    @Test
    fun `the episode switched to in place wins over the launch episode`() {
        assertEquals(2 to 4, restoredPlayerFocus(launchSeason = 1, launchEpisode = 3, playingSeason = 2, playingEpisode = 4))
    }

    @Test
    fun `with no episode saved the launch episode stays`() {
        assertEquals(1 to 3, restoredPlayerFocus(launchSeason = 1, launchEpisode = 3, playingSeason = null, playingEpisode = null))
    }

    @Test
    fun `a movie has no focus either way`() {
        assertEquals(null to null, restoredPlayerFocus(null, null, null, null))
    }
}
