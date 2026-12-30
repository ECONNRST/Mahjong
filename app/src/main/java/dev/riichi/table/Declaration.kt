package dev.riichi.table

import org.json.JSONObject

internal class DeclarationTiming(val enter: Int, val press: Int, val hold: Int, val fade: Int) {
    val total = enter + press + hold + fade
}

internal class DeclarationFrame(val x: Float, val y: Float, val width: Float, val height: Float)

// Object identity distinguishes a new call from an earlier one by the same seat.
internal class Declaration(val seat: Int, val word: String, val wind: String, val river: Int, fast: Boolean) {
    val reach = word == "立直"
    val vertical = reach && seat % 2 == 1
    val description = "${listOf("自家", "下家", "对家", "上家")[seat]}，${wind}家，$word"
    val timing = when {
        fast && reach -> DeclarationTiming(54, 50, 168, 68)
        fast -> DeclarationTiming(48, 36, 112, 58)
        reach -> DeclarationTiming(105, 85, 300, 110)
        else -> DeclarationTiming(80, 60, 175, 85)
    }
    // Allow room for the rotated wind seal and the wood's shadow within the layer.
    val radiusX = if (reach && !vertical) 80f else 44f
    val radiusY = if (vertical) 80f else 44f
    val width = 2 * radiusX + 32f
    val height = 2 * radiusY + 24f

    // Freeze the anchor at declaration. Reserve the next discard, including
    // the sideways riichi tile, so it can land without crossing the lettering.
    fun frame(w: Float, h: Float): DeclarationFrame {
        val middle = w * .5f
        val near = seat == 0
        val side = seat % 2 == 1
        val x: Float
        val y: Float
        val unit: Float
        if (side || river >= 22) {
            // The side racks and the centre meter use different scale factors.
            // When a long river folds into its own corner, use the outer lane.
            val inner = middle - h * when {
                river < 6 -> .272f
                river < 12 -> .332f
                else -> .394f
            }
            val outer = w * .154f
            val inset = minOf(w * .224f, (outer + inner) * .5f)
            val room = (2f * (inset - outer)).coerceAtLeast(h * .054f)
            x = if (near || seat == 1) w - inset else inset
            y = h * when {
                side -> .406f
                near -> .61f
                else -> .211f
            }
            unit = minOf(room / width, h * if (side) .00106f else .00081f)
        } else if (river < 6) {
            x = middle
            y = h * if (near) .684f else .153f
            unit = h * if (near) .001f else .0008f
        } else {
            // Alongside the second row, clear of the third-row extension,
            // the lower-left hand estimate and the upper-right bookmark.
            x = middle + h * if (near) .249f else -.249f
            y = h * if (near) .61f else .211f
            unit = h * .00085f
        }
        return DeclarationFrame(x, y, width * unit, height * unit)
    }
}

private fun JSONObject?.declarationWord() = when (this?.optString("type")) {
    "chi" -> "吃"
    "pon" -> "碰"
    "daiminkan" -> "明杠"
    "kakan" -> "加杠"
    "ankan" -> "暗杠"
    "reach" -> "立直"
    else -> null // reach_accepted only updates the score
}

// Only committed events from the visible public stream may announce a call.
// A subsequent discard or a replacement draw does not end an active cue.
internal class DeclarationStream(val visible: MutableList<Declaration>) {
    private var last: JSONObject? = null

    fun accept(board: JSONObject, fast: Boolean) {
        val before = last
        if (before === board) return
        last = board
        if (before == null) return
        val prior = before.optJSONArray("events")?.optJSONArray(0)
        val now = board.optJSONArray("events")?.optJSONArray(0)
        if (prior == null || now == null) {
            visible.clear()
            return
        }
        val appended = prior.length() until now.length()
        if (visible.isEmpty() && appended.none { now.optJSONObject(it).declarationWord() != null }) return
        if (now.length() == prior.length() && now.toString() == prior.toString()) return
        // Share the audio guard for new hands, rewinds, jumps and replaced histories.
        if (!BoardAudio(before, board).advancing) {
            visible.clear()
            return
        }
        val dealer = board.opt("oya") as? Int ?: return
        if (dealer !in 0..3) return
        for (i in appended) {
            val event = now.optJSONObject(i) ?: continue
            val word = event.declarationWord() ?: continue
            val seat = event.opt("actor") as? Int ?: continue
            if (seat !in 0..3) continue
            val wind = "东南西北"[(seat - dealer + 4) % 4].toString()
            val river = board.optJSONArray("players")?.optJSONObject(seat)?.optJSONArray("river") ?: continue
            visible.removeAll { it.seat == seat }
            visible.add(Declaration(seat, word, wind, river.length(), fast))
        }
    }
}
