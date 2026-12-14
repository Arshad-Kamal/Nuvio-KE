package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.player.TrackInfo
import com.nuvio.tv.domain.model.Subtitle
import org.junit.Assert.assertEquals
import org.junit.Test

/** Spec 162 S10 (A8 N7-14, N3-16; sandbox spec-162-m1-subtitle-fixes stage 4). */
class SubtitleOptionTitleTest {

    private fun track(name: String, language: String?) = TrackInfo(index = 0, name = name, language = language)

    @Test
    fun `built-in title is its label, else the language name, never the raw code`() {
        assertEquals("Commentary", internalSubtitleTitle(track("Commentary", "pol"), "pl", "Unknown"))
        assertEquals("Polish", internalSubtitleTitle(track("pol", "pol"), "pl", "Unknown"))
        assertEquals("Polish", internalSubtitleTitle(track("", "pol"), "pl", "Unknown"))
        assertEquals("Unknown", internalSubtitleTitle(track("und", "und"), "und", "Unknown"))
        assertEquals("Unknown", internalSubtitleTitle(track("", null), "__unknown__", "Unknown"))
    }

    private fun subtitle(label: String?) = Subtitle(
        id = "1", url = "https://subs.example/1.srt", lang = "eng", addonName = "Torrentio", addonLogo = null,
        label = label
    )

    @Test
    fun `addon title is the Stremio label, else the language name`() {
        assertEquals("SDH · Netflix", addonSubtitleTitle(subtitle("SDH · Netflix")))
        assertEquals("English", addonSubtitleTitle(subtitle(null)))
        // A label that only repeats the language code adds nothing.
        assertEquals("English", addonSubtitleTitle(subtitle("eng")))
    }

    @Test
    fun `flat row title leads with the language and adds only new information`() {
        assertEquals("Polish", flatSubtitleTitle("Polish", "pl", internalSubtitleTitle(track("pol", "pol"), "pl", "Unknown")))
        assertEquals("English SDH · Netflix", flatSubtitleTitle("English", "en", addonSubtitleTitle(subtitle("SDH · Netflix"))))
        assertEquals("English", flatSubtitleTitle("English", "en", addonSubtitleTitle(subtitle("eng"))))
        assertEquals("Unknown", flatSubtitleTitle("Unknown", "__unknown__", "Unknown"))
        assertEquals("English Commentary", flatSubtitleTitle("English", "en", "Commentary"))
    }
}
