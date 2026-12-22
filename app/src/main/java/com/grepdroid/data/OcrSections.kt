package com.grepdroid.data

/** Decides at what size an image is read, and how a very long one is cut into sections. */
internal object OcrSections {

    /** Beyond this, reading gets slower without finding more text. */
    private const val MAX_PIXELS = 4_500_000L

    private const val MAX_SECTION_WIDTH = 1600

    /** Text recognition refuses anything smaller, and it's too small for text anyway. */
    const val MIN_SIDE = 32

    /** [start] to [end] is decoded; a line belongs to the section with its centre in [ownStart] until [ownEnd]. */
    data class Section(val start: Int, val end: Int, val ownStart: Float, val ownEnd: Float)

    /** True for images over 3 times as long as they're wide, such as scrolling screenshots. */
    fun isNeeded(width: Int, height: Int) = maxOf(width, height) > 3L * minOf(width, height)

    /** How many times to shrink an image that's read in one go; a power of 2. */
    fun sampleSize(width: Int, height: Int): Int {
        var size = 1
        while ((width / size).toLong() * (height / size) > MAX_PIXELS) size *= 2
        return size
    }

    fun sectionSampleSize(width: Int, height: Int): Int {
        var size = 1
        while (minOf(width, height) / size > MAX_SECTION_WIDTH) size *= 2
        return size
    }

    /**
     * Sections along the long side, twice as long as the short side and overlapping by an
     * eighth of it. The last one is up to half longer, so no tiny piece is left over.
     */
    fun split(width: Int, height: Int): List<Section> {
        val short = minOf(width, height)
        val long = maxOf(width, height)
        val length = short * 2
        val overlap = length / 16
        val sections = mutableListOf<Section>()
        var start = 0
        while (true) {
            val last = long - start <= length * 3 / 2
            val end = if (last) long else start + length
            sections += Section(
                start, end,
                ownStart = if (start == 0) Float.NEGATIVE_INFINITY else start + overlap / 2f,
                ownEnd = if (last) Float.POSITIVE_INFINITY else end - overlap / 2f
            )
            if (last) return sections
            start = end - overlap
        }
    }
}
