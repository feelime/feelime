package com.feelime.ime

import com.feelime.ime.HandwritingInk.InkPoint
import kotlin.math.abs
import kotlin.math.hypot

/** Match only complete, separately written strokes. Never change the space-key choice. */
internal object InkStrokeCode {
    fun encode(strokes: List<List<InkPoint>>): String? {
        if (strokes.size < 5) return null
        return buildString {
            for (stroke in strokes) {
                val first = stroke.first()
                val dx = stroke.last().x - first.x
                val dy = stroke.last().y - first.y
                val length = hypot(dx, dy)
                if (!length.isFinite() || length < 1f) return null
                // A corner deviates substantially from the chord, unlike a slight curve.
                val bent = stroke.any {
                    abs((it.x - first.x) * dy - (it.y - first.y) * dx) > 0.28f * length * length
                }
                append(when {
                    bent -> 'z'
                    dx > 0 && abs(dy) < dx * 0.55f -> 'h'
                    dy > 0 && abs(dx) < dy * 0.32f -> 's'
                    dy > 0 && dx < 0 -> 'p'
                    dy > 0 && dx > 0 -> 'n'
                    else -> return null
                })
            }
        }
    }

    fun supplement(model: List<InkCandidate>, extra: List<String>?): List<InkCandidate> {
        if (extra.isNullOrEmpty() || model.size < 4) return model
        // Zero distinguishes a dictionary suggestion from a model probability.
        return (model.take(3) + extra.map { InkCandidate(it, 0f) } + model.drop(3)).take(model.size)
    }
}
