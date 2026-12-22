package com.grepdroid.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoProcessorTest {

    @Test
    fun `text stays until something else is read`() {
        val frames = VideoProcessor.fillGaps(mapOf(1000L to "a", 4000L to "", 5000L to "b"), 6500, 1000)
        assertEquals(listOf("", "a", "a", "a", "", "b", "b"), frames.map { it.text })
        assertEquals((0L..6000L step 1000).toList(), frames.map { it.timestampMs })
    }
}
