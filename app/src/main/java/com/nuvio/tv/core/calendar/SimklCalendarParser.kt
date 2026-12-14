package com.nuvio.tv.core.calendar

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Streaming parser for Simkl's `https://data.simkl.in/calendar/v2/tv.json` feed.
 *
 * The live payload is a wrapper `{"calendar": [...], "metadata": {"<simkl_id>": {...}}}` (~2.2 MB
 * uncompressed). Decoding via [decodeFromStream] avoids materializing the raw JSON string in RAM
 * alongside the decoded objects.
 */
@OptIn(ExperimentalSerializationApi::class)
object SimklCalendarParser {

    internal const val HORIZON_PAST_DAYS: Long = 1L
    internal const val HORIZON_FUTURE_DAYS: Long = 33L

    /**
     * Bumped whenever a parse rule changes what an entry means, so caches from the old rule stop
     * counting as fresh ([CalendarCacheSnapshot.parseVersion]). 1: exact UTC midnight is a real
     * air time (Spec 193 D1).
     */
    internal const val PARSE_VERSION: Int = 1
    private const val BUFFER_BYTES: Int = 64 * 1024

    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        coerceInputValues = true
    }

    /**
     * Streams and filters [input] into normalized [SimklCalendarEntry] items within the
     * `[yesterday, +33 days]` UTC horizon relative to [nowEpochMs].
     *
     * Throws [kotlinx.serialization.SerializationException] or [java.io.IOException] on malformed
     * or unreadable input so callers can apply backoff without overwriting a good cached snapshot.
     */
    fun parse(input: InputStream, nowEpochMs: Long): List<SimklCalendarEntry> {
        val payload = json.decodeFromStream(
            RawSimklCalendarPayload.serializer(),
            input.buffered(BUFFER_BYTES)
        )

        val todayUtc = Instant.ofEpochMilli(nowEpochMs).atZone(ZoneOffset.UTC).toLocalDate()
        val minDate = todayUtc.minusDays(HORIZON_PAST_DAYS)
        val maxDate = todayUtc.plusDays(HORIZON_FUTURE_DAYS)

        val result = ArrayList<SimklCalendarEntry>(payload.calendar.size)
        for (raw in payload.calendar) {
            val simklId = raw.simklId ?: continue
            val meta = payload.metadata[simklId.toString()] ?: continue
            val showTitle = meta.title?.trim()?.takeIf { it.isNotEmpty() } ?: continue

            val imdbId = normalizeImdbId(meta.ids?.imdb)
            val tmdbId = parseTmdbId(meta.ids?.tmdb)
            if (imdbId == null && tmdbId == null) continue

            val rawEpisode = raw.episode ?: continue
            val season = rawEpisode.season ?: continue
            val episode = rawEpisode.episode ?: continue
            if (season <= 0 || episode <= 0) continue

            val parsedDate = parseAirDate(raw.date) ?: continue
            if (parsedDate.airDate.isBefore(minDate) || parsedDate.airDate.isAfter(maxDate)) {
                continue
            }

            result += SimklCalendarEntry(
                simklId = simklId,
                imdbId = imdbId,
                tmdbId = tmdbId,
                showTitle = showTitle,
                posterPath = meta.poster?.trim()?.takeIf { it.isNotEmpty() },
                fanartPath = meta.fanart?.trim()?.takeIf { it.isNotEmpty() },
                season = season,
                episode = episode,
                episodeTitle = rawEpisode.title?.trim()?.takeIf { it.isNotEmpty() },
                airInstantEpochMs = parsedDate.airInstantEpochMs,
                airDateIso = parsedDate.airDate.toString(),
                hasAirTime = parsedDate.airInstantEpochMs != null
            )
        }
        return result
    }

    private fun normalizeImdbId(raw: String?): String? {
        val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (normalized.length <= 2 || !normalized.startsWith("tt")) return null
        for (i in 2 until normalized.length) {
            if (!normalized[i].isDigit()) return null
        }
        return normalized
    }

    private fun parseTmdbId(raw: JsonPrimitive?): Long? {
        if (raw == null || raw is JsonNull) return null
        return raw.contentOrNull?.trim()?.toLongOrNull()?.takeIf { it > 0L }
    }

    /**
     * Parses Simkl's ISO-8601 `date` string.
     *
     * Simkl documents `date` as an air instant, always UTC ("convert to the user's local timezone
     * for display"), so every timestamp, exact UTC midnight included, is a real air time: Jeopardy!
     * at 7 pm ET is `T00:00:00Z` of the next UTC day (Spec 193 D1). Only a bare `YYYY-MM-DD`
     * (never seen in the feed; parsed defensively) has no air time.
     */
    private fun parseAirDate(raw: String?): ParsedAirDate? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            when {
                trimmed.contains('T') || trimmed.contains('t') -> {
                    val instant = OffsetDateTime.parse(trimmed).toInstant()
                    ParsedAirDate(
                        airDate = instant.atOffset(ZoneOffset.UTC).toLocalDate(),
                        airInstantEpochMs = instant.toEpochMilli()
                    )
                }

                else -> ParsedAirDate(airDate = LocalDate.parse(trimmed), airInstantEpochMs = null)
            }
        } catch (_: DateTimeParseException) {
            null
        }
    }

    /** [airInstantEpochMs] is `null` only for a bare date (no air time). */
    private data class ParsedAirDate(
        val airDate: LocalDate,
        val airInstantEpochMs: Long?
    )

    @Serializable
    private data class RawSimklCalendarPayload(
        val calendar: List<RawCalendarEntry>,
        val metadata: Map<String, RawShowMetadata>
    )

    @Serializable
    private data class RawCalendarEntry(
        @SerialName("simkl_id")
        val simklId: Long? = null,
        val date: String? = null,
        @SerialName("finale_type")
        val finaleType: Int? = null,
        val episode: RawEpisode? = null
    )

    @Serializable
    private data class RawEpisode(
        val season: Int? = null,
        val episode: Int? = null,
        val title: String? = null,
        val runtime: Int? = null,
        val url: String? = null
    )

    @Serializable
    private data class RawShowMetadata(
        val title: String? = null,
        val poster: String? = null,
        val fanart: String? = null,
        val ids: RawShowIds? = null
    )

    @Serializable
    private data class RawShowIds(
        @SerialName("simkl_id")
        val simklId: Long? = null,
        val imdb: String? = null,
        val tmdb: JsonPrimitive? = null,
        val tvdb: JsonPrimitive? = null
    )
}
