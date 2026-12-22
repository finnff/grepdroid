package com.grepdroid.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrSectionsTest {

    @Test
    fun `phone screenshots are read at full size and large photos at 3 megapixels`() {
        assertEquals(1, OcrSections.sampleSize(1240, 2772))
        assertEquals(2, OcrSections.sampleSize(3072, 4096))
        assertEquals(1, OcrSections.sampleSize(100, 100))
    }

    @Test
    fun `only very long images are cut into sections`() {
        assertFalse(OcrSections.isNeeded(1240, 2772))
        assertTrue(OcrSections.isNeeded(1080, 9000))
        assertTrue(OcrSections.isNeeded(9000, 1080))
    }

    @Test
    fun `sections cover the image and every position belongs to exactly one`() {
        for ((width, height) in listOf(1080 to 3300, 1080 to 14_070, 9000 to 700, 32 to 5000, 1240 to 4960, 200 to 1526)) {
            val long = maxOf(width, height)
            val sections = OcrSections.split(width, height)
            assertEquals(0, sections.first().start)
            assertEquals(long, sections.last().end)
            assertTrue(sections.all { it.end - it.start >= OcrSections.MIN_SIDE })
            for (position in 0 until long) {
                val owner = sections.filter { position.toFloat() in it.ownStart..<it.ownEnd }
                assertEquals("$position of $long", 1, owner.size)
                assertTrue(position in owner.single().start until owner.single().end)
            }
        }
    }
}
