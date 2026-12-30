package com.cairnlabs.core.smart.text

/**
 * The text finder and the line reader as the iPhone runs them (tools/text_coreml_export.py), without Core ML itself, so
 * this half is tested on the PC. Each call gets the input at one of the sizes in [TextRooms] and leaves it as it was.
 */
interface TextNetworks {
    /** Text probability for each pixel of a [1, 3, height, width] room, in C order. The caller wipes it. */
    fun find(room: FloatArray, height: Int, width: Int): FloatArray

    /**
     * Reads one line of a [1, 3, 48, width] room: for each of the first [steps] places the best class into [index] and
     * how sure it is into [prob].
     */
    fun read(room: FloatArray, width: Int, steps: Int, index: IntArray, prob: FloatArray)

    fun close() {}
}

/**
 * The sizes the two Core ML networks take. Android's take any size; the Neural Engine wants a few fixed ones. A smaller
 * picture is put at the top left of the next size up and the rest is filled with [PAD], which no pixel can be (they are
 * -1 to 1): the network finds the picture's edge from it and gives for the picture what it gives without the extra room.
 */
object TextRooms {
    const val PAD = -3f

    /** Height and width, smallest first: the quick look (960), a page upright or on its side, and any other shape. */
    val FIND: List<Pair<Int, Int>> = listOf(960 to 960, 1920 to 1440, 1440 to 1920, 1920 to 1920)

    /** Widths of a line, 48 high. */
    val READ: List<Int> = listOf(320, 640, 1280, 3200)

    fun find(height: Int, width: Int): Pair<Int, Int> =
        FIND.firstOrNull { height <= it.first && width <= it.second } ?: throw IllegalArgumentException("larger than text reading's pictures")

    fun read(width: Int): Int = READ.firstOrNull { width <= it } ?: throw IllegalArgumentException("longer than text reading's lines")

    /** How many places the reader looks at in a line [width] wide, as Android's gives them: two halvings that round up, one down. */
    fun steps(width: Int): Int = ((width + 1) / 2 + 1) / 2 / 2

    /** For each of the first [steps] places of [scores] ([steps or more, classes]) the best class, the first of equals, and its score. */
    fun best(scores: FloatArray, classes: Int, steps: Int, index: IntArray, prob: FloatArray) {
        require(classes > 0 && scores.size / classes >= steps) { "outside the array" }
        for (t in 0 until steps) {
            val from = t * classes
            var best = from
            for (k in from + 1 until from + classes) if (scores[k] > scores[best]) best = k
            index[t] = best - from
            prob[t] = scores[best]
        }
    }

    /** [data] ([3, height, width]) at the top left of a [3, roomHeight, roomWidth] room of [PAD]. The caller wipes it. */
    fun place(data: FloatArray, from: Int, height: Int, width: Int, roomHeight: Int, roomWidth: Int): FloatArray {
        require(height <= roomHeight && width <= roomWidth && from >= 0 && data.size - from >= 3 * height * width) { "outside the array" }
        val room = FloatArray(3 * roomHeight * roomWidth)
        room.fill(PAD)
        for (c in 0 until 3) for (y in 0 until height) {
            val at = from + (c * height + y) * width
            data.copyInto(room, (c * roomHeight + y) * roomWidth, at, at + width)
        }
        return room
    }
}

/** [OcrModels] over [nets]: puts each picture and line into its room, and gives back only the picture's part. */
class RoomOcrModels(private val nets: TextNetworks, override val characters: List<String>) : OcrModels {
    override fun detect(input: FloatArray, height: Int, width: Int): FloatArray {
        val (h, w) = TextRooms.find(height, width)
        val room = TextRooms.place(input, 0, height, width, h, w)
        val all = try {
            nets.find(room, h, w)
        } finally {
            room.fill(0f)
        }
        try {
            check(all.size == h * w) { "not one number for each pixel" }
            val out = FloatArray(height * width)
            for (y in 0 until height) all.copyInto(out, y * width, y * w, y * w + width)
            return out
        } finally {
            all.fill(0f)
        }
    }

    override fun recognize(input: FloatArray, count: Int, width: Int): RecOutput {
        val w = TextRooms.read(width)
        val steps = TextRooms.steps(width)
        val index = IntArray(count * steps)
        val prob = FloatArray(count * steps)
        val one = IntArray(steps)
        val sure = FloatArray(steps)
        try {
            for (n in 0 until count) {
                val room = TextRooms.place(input, n * 3 * PageReader.REC_HEIGHT * width, PageReader.REC_HEIGHT, width, PageReader.REC_HEIGHT, w)
                try {
                    nets.read(room, w, steps, one, sure)
                } finally {
                    room.fill(0f)
                }
                one.copyInto(index, n * steps)
                sure.copyInto(prob, n * steps)
            }
        } catch (e: Throwable) {
            index.fill(0)
            throw e
        } finally {
            one.fill(0)
        }
        return RecOutput(steps, index, prob)
    }

    override fun close() = nets.close()
}
