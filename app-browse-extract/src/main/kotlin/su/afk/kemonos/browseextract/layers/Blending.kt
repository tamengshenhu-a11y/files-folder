package su.afk.kemonos.browseextract.layers

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** How a layer mixes with what is under it. The names are the ones Photoshop and CLIP STUDIO show. */
enum class Blend(val label: String) {
    NORMAL("通常"),
    DISSOLVE("ディザ合成"),
    DARKEN("比較(暗)"),
    MULTIPLY("乗算"),
    COLOR_BURN("焼き込みカラー"),
    LINEAR_BURN("焼き込み(リニア)"),
    SUBTRACT("減算"),
    DARKER_COLOR("カラー比較(暗)"),
    LIGHTEN("比較(明)"),
    SCREEN("スクリーン"),
    COLOR_DODGE("覆い焼きカラー"),
    LINEAR_DODGE("加算"),
    LIGHTER_COLOR("カラー比較(明)"),
    OVERLAY("オーバーレイ"),
    SOFT_LIGHT("ソフトライト"),
    HARD_LIGHT("ハードライト"),
    VIVID_LIGHT("ビビッドライト"),
    LINEAR_LIGHT("リニアライト"),
    PIN_LIGHT("ピンライト"),
    HARD_MIX("ハードミックス"),
    DIFFERENCE("差の絶対値"),
    EXCLUSION("除外"),
    DIVIDE("除算"),
    HUE("色相"),
    SATURATION("彩度"),
    COLOR("カラー"),
    LUMINOSITY("輝度"),

    /** Groups only: the children mix straight into what is under the group. */
    PASS_THROUGH("通過");

    companion object {
        /** Photoshop's four-letter keys. Unknown keys draw as normal. */
        fun fromPsd(key: String): Blend = when (key) {
            "pass" -> PASS_THROUGH
            "norm" -> NORMAL
            "diss" -> DISSOLVE
            "dark" -> DARKEN
            "mul " -> MULTIPLY
            "idiv" -> COLOR_BURN
            "lbrn" -> LINEAR_BURN
            "dkCl" -> DARKER_COLOR
            "lite" -> LIGHTEN
            "scrn" -> SCREEN
            "div " -> COLOR_DODGE
            "lddg" -> LINEAR_DODGE
            "lgCl" -> LIGHTER_COLOR
            "over" -> OVERLAY
            "sLit" -> SOFT_LIGHT
            "hLit" -> HARD_LIGHT
            "vLit" -> VIVID_LIGHT
            "lLit" -> LINEAR_LIGHT
            "pLit" -> PIN_LIGHT
            "hMix" -> HARD_MIX
            "diff" -> DIFFERENCE
            "smud" -> EXCLUSION
            "fsub" -> SUBTRACT
            "fdiv" -> DIVIDE
            "hue " -> HUE
            "sat " -> SATURATION
            "colr" -> COLOR
            "lum " -> LUMINOSITY
            else -> NORMAL
        }
    }
}

/**
 * One pixel mixed onto another, both premultiplied ARGB.
 *
 * The formulas are the W3C compositing ones, which match Photoshop for all
 * but soft light (Photoshop's own is used). Normal is done in integers: it
 * is nearly every pixel of nearly every file.
 */
object Blending {

    /**
     * @param opacity 0..255, applied to [src].
     * @param atop keep [dst]'s alpha: how a clipped layer draws onto its base.
     */
    fun blend(dst: Int, src: Int, opacity: Int, mode: Blend, atop: Boolean): Int {
        val sa0 = src ushr 24
        if (sa0 == 0 || opacity <= 0) return dst
        val da = dst ushr 24
        if (atop && da == 0) return dst
        val simple = mode == Blend.NORMAL || mode == Blend.DISSOLVE || mode == Blend.PASS_THROUGH || da == 0
        if (simple) return if (atop) normalAtop(dst, src, opacity) else normalOver(dst, src, opacity)
        return mixed(dst, src, opacity, mode, atop)
    }

    private fun div255(x: Int): Int {
        val t = x + 128
        return (t + (t shr 8)) shr 8
    }

    private fun normalOver(dst: Int, src: Int, opacity: Int): Int {
        val k = if (opacity >= 255) 255 else opacity
        val sa = div255((src ushr 24) * k)
        if (sa == 255 && k == 255) return src
        val inv = 255 - sa
        val a = sa + div255((dst ushr 24) * inv)
        val r = div255(((src shr 16) and 0xFF) * k) + div255(((dst shr 16) and 0xFF) * inv)
        val g = div255(((src shr 8) and 0xFF) * k) + div255(((dst shr 8) and 0xFF) * inv)
        val b = div255((src and 0xFF) * k) + div255((dst and 0xFF) * inv)
        return (min(a, 255) shl 24) or (min(r, 255) shl 16) or (min(g, 255) shl 8) or min(b, 255)
    }

    private fun normalAtop(dst: Int, src: Int, opacity: Int): Int {
        val k = if (opacity >= 255) 255 else opacity
        val sa = div255((src ushr 24) * k)
        val da = dst ushr 24
        val inv = 255 - sa
        /** Source colour weighted by the backdrop's coverage, backdrop by what the source leaves. */
        val r = div255(div255(((src shr 16) and 0xFF) * k) * da) + div255(((dst shr 16) and 0xFF) * inv)
        val g = div255(div255(((src shr 8) and 0xFF) * k) * da) + div255(((dst shr 8) and 0xFF) * inv)
        val b = div255(div255((src and 0xFF) * k) * da) + div255((dst and 0xFF) * inv)
        return (da shl 24) or (min(r, da) shl 16) or (min(g, da) shl 8) or min(b, da)
    }

    private fun mixed(dst: Int, src: Int, opacity: Int, mode: Blend, atop: Boolean): Int {
        val sa0 = (src ushr 24) / 255f
        val asF = sa0 * (opacity / 255f)
        val abF = (dst ushr 24) / 255f
        val sr = ((src shr 16) and 0xFF) / 255f / sa0
        val sg = ((src shr 8) and 0xFF) / 255f / sa0
        val sb = (src and 0xFF) / 255f / sa0
        val br = ((dst shr 16) and 0xFF) / 255f / abF
        val bg = ((dst shr 8) and 0xFF) / 255f / abF
        val bb = (dst and 0xFF) / 255f / abF

        val mr: Float
        val mg: Float
        val mb: Float
        when (mode) {
            Blend.HUE, Blend.SATURATION, Blend.COLOR, Blend.LUMINOSITY, Blend.DARKER_COLOR, Blend.LIGHTER_COLOR -> {
                val out = nonSeparable(mode, br, bg, bb, sr.coerceIn(0f, 1f), sg.coerceIn(0f, 1f), sb.coerceIn(0f, 1f))
                mr = out[0]; mg = out[1]; mb = out[2]
            }
            else -> {
                mr = separable(mode, br, sr.coerceIn(0f, 1f))
                mg = separable(mode, bg, sg.coerceIn(0f, 1f))
                mb = separable(mode, bb, sb.coerceIn(0f, 1f))
            }
        }
        /** The blended colour stands in for the source where the backdrop is. */
        val cr = (1 - abF) * sr + abF * mr
        val cg = (1 - abF) * sg + abF * mg
        val cb = (1 - abF) * sb + abF * mb

        val oa: Float
        val or: Float
        val og: Float
        val ob: Float
        if (atop) {
            oa = abF
            or = asF * cr * abF + abF * br * (1 - asF)
            og = asF * cg * abF + abF * bg * (1 - asF)
            ob = asF * cb * abF + abF * bb * (1 - asF)
        } else {
            oa = asF + abF * (1 - asF)
            or = asF * cr + abF * br * (1 - asF)
            og = asF * cg + abF * bg * (1 - asF)
            ob = asF * cb + abF * bb * (1 - asF)
        }
        val a = (oa * 255).roundToInt().coerceIn(0, 255)
        return (a shl 24) or
            ((or * 255).roundToInt().coerceIn(0, a) shl 16) or
            ((og * 255).roundToInt().coerceIn(0, a) shl 8) or
            (ob * 255).roundToInt().coerceIn(0, a)
    }

    /** b: backdrop, s: source, both 0..1, straight. */
    fun separable(mode: Blend, b: Float, s: Float): Float = when (mode) {
        Blend.MULTIPLY -> b * s
        Blend.SCREEN -> b + s - b * s
        Blend.OVERLAY -> hardLight(s = b, b = s)
        Blend.DARKEN -> min(b, s)
        Blend.LIGHTEN -> max(b, s)
        Blend.COLOR_DODGE -> colorDodge(b, s)
        Blend.COLOR_BURN -> colorBurn(b, s)
        Blend.HARD_LIGHT -> hardLight(b, s)
        Blend.SOFT_LIGHT ->
            if (s <= 0.5f) 2 * b * s + b * b * (1 - 2 * s)
            else 2 * b * (1 - s) + sqrt(b) * (2 * s - 1)
        Blend.DIFFERENCE -> abs(b - s)
        Blend.EXCLUSION -> b + s - 2 * b * s
        Blend.LINEAR_BURN -> max(0f, b + s - 1)
        Blend.LINEAR_DODGE -> min(1f, b + s)
        Blend.VIVID_LIGHT -> if (s <= 0.5f) colorBurn(b, 2 * s) else colorDodge(b, 2 * s - 1)
        Blend.LINEAR_LIGHT -> (b + 2 * s - 1).coerceIn(0f, 1f)
        Blend.PIN_LIGHT -> if (s <= 0.5f) min(b, 2 * s) else max(b, 2 * s - 1)
        Blend.HARD_MIX -> if (b + s >= 1f) 1f else 0f
        Blend.SUBTRACT -> max(0f, b - s)
        Blend.DIVIDE -> if (s <= 0f) (if (b <= 0f) 0f else 1f) else min(1f, b / s)
        else -> s
    }

    private fun hardLight(b: Float, s: Float): Float =
        if (s <= 0.5f) b * 2 * s else b + (2 * s - 1) - b * (2 * s - 1)

    private fun colorDodge(b: Float, s: Float): Float = when {
        b <= 0f -> 0f
        s >= 1f -> 1f
        else -> min(1f, b / (1 - s))
    }

    private fun colorBurn(b: Float, s: Float): Float = when {
        b >= 1f -> 1f
        s <= 0f -> 0f
        else -> 1 - min(1f, (1 - b) / s)
    }

    private fun lum(r: Float, g: Float, b: Float) = 0.3f * r + 0.59f * g + 0.11f * b

    private fun clipColor(c: FloatArray): FloatArray {
        val l = lum(c[0], c[1], c[2])
        val n = min(c[0], min(c[1], c[2]))
        val x = max(c[0], max(c[1], c[2]))
        if (n < 0f) for (i in 0..2) c[i] = l + (c[i] - l) * l / (l - n)
        if (x > 1f) for (i in 0..2) c[i] = l + (c[i] - l) * (1 - l) / (x - l)
        return c
    }

    private fun setLum(r: Float, g: Float, b: Float, l: Float): FloatArray {
        val d = l - lum(r, g, b)
        return clipColor(floatArrayOf(r + d, g + d, b + d))
    }

    private fun sat(r: Float, g: Float, b: Float) = max(r, max(g, b)) - min(r, min(g, b))

    private fun setSat(c: FloatArray, s: Float): FloatArray {
        val order = (0..2).sortedBy { c[it] }
        val lo = order[0]
        val mid = order[1]
        val hi = order[2]
        val out = FloatArray(3)
        if (c[hi] > c[lo]) {
            out[mid] = (c[mid] - c[lo]) * s / (c[hi] - c[lo])
            out[hi] = s
        }
        out[lo] = 0f
        return out
    }

    private fun nonSeparable(mode: Blend, br: Float, bg: Float, bb: Float, sr: Float, sg: Float, sb: Float): FloatArray = when (mode) {
        Blend.HUE -> setSat(floatArrayOf(sr, sg, sb), sat(br, bg, bb)).let { setLum(it[0], it[1], it[2], lum(br, bg, bb)) }
        Blend.SATURATION -> setSat(floatArrayOf(br, bg, bb), sat(sr, sg, sb)).let { setLum(it[0], it[1], it[2], lum(br, bg, bb)) }
        Blend.COLOR -> setLum(sr, sg, sb, lum(br, bg, bb))
        Blend.LUMINOSITY -> setLum(br, bg, bb, lum(sr, sg, sb))
        Blend.DARKER_COLOR -> if (sr + sg + sb < br + bg + bb) floatArrayOf(sr, sg, sb) else floatArrayOf(br, bg, bb)
        Blend.LIGHTER_COLOR -> if (sr + sg + sb > br + bg + bb) floatArrayOf(sr, sg, sb) else floatArrayOf(br, bg, bb)
        else -> floatArrayOf(sr, sg, sb)
    }
}
