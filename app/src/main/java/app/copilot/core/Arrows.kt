package app.copilot.core

/**
 * Recognises the arrow pictures in Google Maps' notification, which often names only the road.
 * A picture becomes a 16 x 16 silhouette and must closely match a known one, and match it clearly
 * better than any arrow meaning something else. Otherwise the answer is null and no arrow is shown.
 */
object Arrows {
    const val SIZE = 96
    private const val N = 16
    private const val CLOSE = 14
    private const val MARGIN = 8
    private const val PALE = 280

    /**
     * [alpha] is a [SIZE] x [SIZE] picture's opacity, 0..255, row by row. Maps draws the road to take solid
     * and the others pale, so only solid parts make the silhouette. Null for an empty or solid picture.
     */
    fun key(alpha: IntArray): String? {
        val ink = BooleanArray(alpha.size) { alpha[it] > 170 }
        val any = BooleanArray(alpha.size) { alpha[it] > 40 }
        val cell = SIZE / N
        val bits = BooleanArray(N * N) { i ->
            var n = 0
            for (y in 0 until cell) for (x in 0 until cell) if (ink[(i / N * cell + y) * SIZE + i % N * cell + x]) n++
            n * 2 > cell * cell
        }
        if (bits.all { it } || bits.none { it }) return null
        // Roundabouts show the roads not taken in a pale shade. Other loops, such as a map pin, have only soft edges.
        val pale = alpha.count { it in 61..170 }
        return (if (!hasRing(any)) "" else if (pale > PALE) "o" else "x") + bits.toList().chunked(4).joinToString("") { c -> c.fold(0) { a, v -> a * 2 + if (v) 1 else 0 }.toString(16) }
    }

    /** Only roundabouts enclose empty space, whatever angle their exit has. */
    private fun hasRing(ink: BooleanArray): Boolean {
        val seen = ink.copyOf()
        fun fill(start: Int): Int {
            val stack = ArrayDeque(listOf(start))
            seen[start] = true
            var n = 0
            while (stack.isNotEmpty()) {
                val p = stack.removeLast()
                n++
                val x = p % SIZE
                for (q in intArrayOf(if (x > 0) p - 1 else -1, if (x < SIZE - 1) p + 1 else -1, p - SIZE, p + SIZE)) if (q in seen.indices && !seen[q]) { seen[q] = true; stack.addLast(q) }
            }
            return n
        }
        for (i in 0 until SIZE) for (edge in intArrayOf(i, SIZE * (SIZE - 1) + i, i * SIZE, i * SIZE + SIZE - 1)) if (!seen[edge]) fill(edge)
        return seen.indices.any { !seen[it] && fill(it) > 40 }
    }

    private fun isRing(key: String) = key[0] == 'o' || key[0] == 'x'

    fun distance(a: String, b: String): Int = a.trimStart('o', 'x').zip(b.trimStart('o', 'x')).sumOf { (x, y) -> Integer.bitCount(x.digitToInt(16) xor y.digitToInt(16)) }

    fun match(key: String, learned: Map<String, Turn> = emptyMap()): Turn? {
        learned[key]?.let { return it }
        val ring = isRing(key)
        val best = HashMap<Turn, Int>()
        for ((k, t) in KNOWN.entries + learned.entries) if (isRing(k) == ring) best.merge(t, distance(key, k), ::minOf)
        val ranked = best.entries.sortedBy { it.value }
        val first = ranked.firstOrNull()
        val second = ranked.getOrNull(1)?.value ?: Int.MAX_VALUE
        return first?.key?.takeIf { first.value <= CLOSE && second - first.value >= MARGIN } ?: if (key.startsWith("o") && (best[Turn.ARRIVE] ?: 256) > 40) Turn.ROUNDABOUT else null
    }

    /** Silhouettes captured from Google Maps itself, each checked by eye. */
    private val CAPTURED: Map<String, Turn> = mapOf(
        "000000000000018003c007e00db0018001800180000001800000018000000000" to Turn.STRAIGHT,
        "000000000000018003c007e00db00180018003c006600c300c30081000000000" to Turn.STRAIGHT,
        "000000000000018003c007e00db0018001800180018001800180018000000000" to Turn.STRAIGHT,
        "00000000018003c007e00db0018001800300070006000c000800180000000000" to Turn.STRAIGHT,
        "0000000004000c00180038003ffc180c0c060406000600060006000600000000" to Turn.LEFT,
        "00000000002000300018001c3ffc301860306020600060006000600000000000" to Turn.RIGHT,
        "000000001f801f001c00160013001180008000c000c000c000c000c000000000" to Turn.SLIGHT_LEFT,
        "0000000001f800f80038006800c8018801000300030003000300030000000000" to Turn.SLIGHT_RIGHT,
        "0000000007801fc01860306030203020332c31f830f030603000300000000000" to Turn.U_TURN,
        "o0000000000000c001c0038007fc07fc038c01c700c1000100010001000000000" to Turn.ROUND_LEFT,
        "o00000000000018303e38631c43fe43fe601c3838183008000800080000000000" to Turn.ROUND_RIGHT,
        "o0000000000001f001b80318030803180198808c80868083808f809f800000000" to Turn.ROUND_RIGHT,
        "o0000018003c007e00db00180078006000c000c00060007800180018000000000" to Turn.ROUND_AHEAD,
        "0000018007c00c600c200c200c6006c000c006d803f001e002c0020000000000" to Turn.ROUND_BACK,
        "0000000006001c0038003f801bc018600c300018001800080008000800000000" to Turn.EXIT_LEFT,
        "o0000018007e008101818100811881188100818180c3004200240018000000000" to Turn.ARRIVE,
        // A road with a pin: Maps 26.50 shows it for the last stretch.
        "o0000007c00c6008201b20192008212c43b4c3f683bb07f807fc07bc000000000" to Turn.ARRIVE,
        "x00003e00630041004d8049804100234832dc16fc0ddc01fe03fe03de00000000" to Turn.ARRIVE,
        "000000000fc00fc00f000f800dc00ce000600030001000180018001800000000" to Turn.SLIGHT_LEFT,
        "o000000001f801f801e001f001b801b0003000300030001c000c0004000000000" to Turn.ROUND_LEFT,
    )

    /** A plain turn seen in a mirror is the same turn the other way. Roundabouts and U-turns aren't symmetrical. */
    private fun mirror(key: String): String {
        val bits = key.map { it.digitToInt(16) }.flatMap { d -> (3 downTo 0).map { d shr it and 1 } }
        return bits.chunked(N).flatMap { it.reversed() }.chunked(4).joinToString("") { c -> c.fold(0) { a, b -> a * 2 + b }.toString(16) }
    }

    val KNOWN: Map<String, Turn> = CAPTURED + CAPTURED.filter { (k, t) -> !isRing(k) && t != Turn.U_TURN && t != Turn.ROUND_BACK }.map { (k, t) ->
        mirror(k) to Turn.valueOf(if ("LEFT" in t.name) t.name.replace("LEFT", "RIGHT") else t.name.replace("RIGHT", "LEFT"))
    }.filter { it.first !in CAPTURED }
}
