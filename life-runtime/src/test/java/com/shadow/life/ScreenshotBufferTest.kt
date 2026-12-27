package com.shadow.life

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ScreenshotBufferTest {
    @Test fun exactLimitKeepsOnlyTheWrittenRange() {
        val image = ScreenshotBuffer(limit = 3)
        image.write(1)
        image.write(byteArrayOf(9, 2, 3, 4), 1, 2)
        assertArrayEquals(byteArrayOf(1, 2, 3), image.input().readBytes())
        assertThrows(IOException::class.java) { image.write(4) }
        assertThrows(IOException::class.java) { image.input() }
    }

    @Test fun oversizedChunkCannotBeQueuedAsATruncatedImage() {
        val image = ScreenshotBuffer(limit = 3)
        image.write(1)
        assertThrows(IOException::class.java) { image.write(byteArrayOf(2, 3, 4)) }
        assertEquals(1, image.size())
        assertThrows(IOException::class.java) { image.input() }
    }
}
