@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.core.player

import android.graphics.Color
import android.graphics.Paint
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.util.TypedValue
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import com.nuvio.tv.data.local.SubtitleEdgeStyle
import com.nuvio.tv.data.local.SubtitleStyleSettings

/** Drop-shadow colour, fixed (upstream 44e0fc456 value): 70% black. */
internal const val SUBTITLE_SHADOW_COLOR: Int = 0xB3000000.toInt()

/**
 * What the ExoPlayer SubtitleView draws. [ownSsaStyle] = the selected track is SSA/ASS and
 * libass is off: the file's own sizes and colours apply (embedded sizes on, white base text,
 * no box), while the user's edge, weight and bottom offset stay live. Media3's Cue carries no
 * edge, so the file's own outline cannot be drawn and the user's edge is kept (upstream drops it).
 * [fixedTextSizeSp] null = the file's sizes apply (embedded sizes on, Media3's default fraction
 * for cues without one); otherwise the user's size, embedded sizes off.
 */
internal data class ExoSubtitleLook(
    val foregroundColor: Int,
    val backgroundColor: Int,
    val windowColor: Int,
    val edgeType: Int,
    val edgeColor: Int,
    val fixedTextSizeSp: Float?
)

private const val SUBTITLE_BASE_TEXT_SIZE_SP = 24f

internal fun exoSubtitleLook(style: SubtitleStyleSettings, ownSsaStyle: Boolean): ExoSubtitleLook {
    val background = if (ownSsaStyle) Color.TRANSPARENT else style.backgroundColor
    // Media3 paints a span background with the shadowed text paint, so under Drop shadow the box itself
    // casts the shadow; the caption window is painted without it, so the box goes there instead
    // (Spec 162 S10, A8 Y3-20, upstream 80f38da24; sandbox spec-162-m1-subtitle-fixes stage 2).
    val boxAsWindow = style.edgeStyle == SubtitleEdgeStyle.DROP_SHADOW && (background ushr 24) > 0
    return ExoSubtitleLook(
        foregroundColor = if (ownSsaStyle) Color.WHITE else style.textColor,
        backgroundColor = if (boxAsWindow) Color.TRANSPARENT else background,
        windowColor = if (boxAsWindow) background else Color.TRANSPARENT,
        edgeType = when (style.edgeStyle) {
            SubtitleEdgeStyle.NONE -> CaptionStyleCompat.EDGE_TYPE_NONE
            SubtitleEdgeStyle.OUTLINE -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
            SubtitleEdgeStyle.DROP_SHADOW -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
        },
        edgeColor = if (style.edgeStyle == SubtitleEdgeStyle.DROP_SHADOW) SUBTITLE_SHADOW_COLOR else style.outlineColor,
        fixedTextSizeSp = if (ownSsaStyle) null else SUBTITLE_BASE_TEXT_SIZE_SP * (style.size / 100f)
    )
}

/**
 * Applies the user's subtitle look to an ExoPlayer [SubtitleView]: size, font and weight (the
 * user's font from [UserSubtitleTypefaces], Spec 132, else [SubtitleTypefaces], Spec 135), colours, edge and the bottom offset (a fraction of the view's
 * height plus an extra padding once laid out).
 * [textScale] scales the user's fixed size (the Settings preview draws a smaller frame). One home
 * for the player and the Settings preview (Spec 31 PB6).
 */
internal fun SubtitleView.applySubtitleLook(
    style: SubtitleStyleSettings,
    ownSsaStyle: Boolean,
    textScale: Float = 1f
) {
    val look = exoSubtitleLook(style, ownSsaStyle)
    val fixedTextSizeSp = look.fixedTextSizeSp
    if (fixedTextSizeSp == null) {
        setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION)
    } else {
        setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, fixedTextSizeSp * textScale)
    }
    setApplyEmbeddedFontSizes(fixedTextSizeSp == null)
    setStyle(
        CaptionStyleCompat(
            look.foregroundColor,
            look.backgroundColor,
            look.windowColor,
            look.edgeType,
            look.edgeColor,
            UserSubtitleTypefaces.forStyle(context, style.fontId, style.bold)
                ?: SubtitleTypefaces.forWeight(context, style.bold)
        )
    )
    setApplyEmbeddedStyles(true)
    setBottomPaddingFraction((0.06f + (style.verticalOffset / 250f)).coerceIn(0f, 0.4f))
    post {
        val extraPadding = (height * (style.verticalOffset / 400f)).toInt().coerceAtLeast(0)
        setPadding(paddingLeft, paddingTop, paddingRight, extraPadding)
    }
}

internal data class MpvSubtitleEdges(
    val outlineSize: Double,
    val shadowOffset: Double,
    val borderStyle: String,
    val backColor: Int
)

/**
 * mpv edge properties (upstream mapping). In outline-and-shadow mode sub-back-color is the
 * shadow colour; in background-box mode sub-shadow-offset is the box padding. Outline width
 * (Spec 172 S4): [SubtitleStyleSettings.outlineWidth] x 0.5, so the default level 2 is the old
 * fixed 1.0; libass scales it with sub-scale like the text. ASS/SSA tracks ignore it
 * (`sub-ass-override=no`), so the old ASS-only branch is gone. Drop shadow keeps the
 * shadow and leaves a background box out (libass cannot shadow text in a box): Arshad's pick over
 * upstream 80f38da24's box-wins (Spec 162 M1 Q1, escalation e4b6f696).
 */
internal fun mpvSubtitleEdges(style: SubtitleStyleSettings): MpvSubtitleEdges {
    if (style.edgeStyle == SubtitleEdgeStyle.DROP_SHADOW) {
        return MpvSubtitleEdges(
            outlineSize = 0.0,
            shadowOffset = 1.5,
            borderStyle = "outline-and-shadow",
            backColor = SUBTITLE_SHADOW_COLOR
        )
    }
    val background = (style.backgroundColor ushr 24) > 0
    val outlineSize = if (style.edgeStyle == SubtitleEdgeStyle.OUTLINE) {
        style.outlineWidth.coerceIn(OUTLINE_WIDTH_MIN, OUTLINE_WIDTH_MAX) * MPV_OUTLINE_PER_LEVEL
    } else {
        0.0
    }
    return MpvSubtitleEdges(
        outlineSize = outlineSize,
        shadowOffset = if (background) 5.0 else 0.0,
        borderStyle = if (background) "background-box" else "outline-and-shadow",
        backColor = style.backgroundColor
    )
}

/** Spec 172 S4 (D5, D6): the Outline width levels; 2 (the default) is the look before the row existed. */
internal const val OUTLINE_WIDTH_MIN = 1
internal const val OUTLINE_WIDTH_MAX = 5

/** mpv `sub-outline-size` per level (libass units at 720p, scaled with sub-scale). */
private const val MPV_OUTLINE_PER_LEVEL = 0.5

/** ExoPlayer: the stroke per level as a share of the text size; level 2 at 24 sp = Media3's fixed 2 dp. */
private const val EXO_OUTLINE_TEXT_SIZE_PER_LEVEL = 24f

/**
 * Spec 172 S4 (D5/D6): the Outline width level on ExoPlayer. Media3 1.8.0 `SubtitlePainter` draws the
 * Outline edge as a pass of the cue layout with its text paint in FILL_AND_STROKE and a fixed stroke
 * width, keeping every span but ForegroundColorSpan; Android applies a CharacterStyle to a copy of the
 * paint per run, so this span sets the stroke for that pass only (the fill pass is FILL and untouched),
 * scaled with the text size. Draw-only: layout and metrics do not change. If a later Media3 draws the edge
 * another way the span is inert and the fixed 2 dp outline returns: re-run the Spec 172 smoke on a Media3 bump.
 */
internal class SubtitleOutlineWidthSpan(private val level: Int) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(paint: TextPaint) {
        if (paint.style == Paint.Style.FILL_AND_STROKE) {
            paint.strokeWidth = paint.textSize * level / EXO_OUTLINE_TEXT_SIZE_PER_LEVEL
        }
    }
}

/** The level the ExoPlayer cue span draws, or null when the edge is not Outline (no outline to widen). */
internal fun SubtitleStyleSettings.exoOutlineWidthLevel(): Int? =
    outlineWidth.coerceIn(OUTLINE_WIDTH_MIN, OUTLINE_WIDTH_MAX).takeIf { edgeStyle == SubtitleEdgeStyle.OUTLINE }

/** This text cue with [SubtitleOutlineWidthSpan] over its text; a bitmap or empty cue, or a null [level], unchanged. */
internal fun Cue.withOutlineWidth(level: Int?): Cue {
    val text = text
    if (level == null || text.isNullOrEmpty()) return this
    val spannable = SpannableString(text)
    spannable.setSpan(SubtitleOutlineWidthSpan(level), 0, spannable.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    return buildUpon().setText(spannable).build()
}

/**
 * Spec 172 S4: the last text output before Media3's, adding [SubtitleOutlineWidthSpan] to every text cue
 * ([withOutlineWidth]); a width change shows from the next cue. Null level (edge not Outline): cues pass as they are.
 */
internal class OutlineWidthTextOutput(
    private val delegate: TextOutput,
    private val level: () -> Int?
) : TextOutput {
    override fun onCues(cueGroup: CueGroup) {
        val current = level() ?: return delegate.onCues(cueGroup)
        delegate.onCues(CueGroup(cueGroup.cues.map { it.withOutlineWidth(current) }, cueGroup.presentationTimeUs))
    }

    // why: TextRenderer still calls both overloads (see SdhFilteringTextOutput); forward this one styled too.
    @Suppress("DEPRECATION")
    @Deprecated("Uses the deprecated Media3 callback for text outputs.")
    override fun onCues(cues: List<Cue>) {
        val current = level() ?: return delegate.onCues(cues)
        delegate.onCues(cues.map { it.withOutlineWidth(current) })
    }
}
