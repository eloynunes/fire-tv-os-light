package com.firetvoslight.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DreamPhotoTest {
    @Test fun bitmapCoversZoomedScreen() {
        assertEquals(2074 to 1166, DreamPhoto.bitmapSize(1920, 1080))
        assertEquals(1382 to 778, DreamPhoto.bitmapSize(1280, 720))
    }

    /** Trava: nenhuma foto do descanso pode ser menor que a tela 1080p já aproximada (senão fica borrada). */
    @Test fun wallpaperFilesAreBigEnough() {
        val dir = listOf("src/main/res/drawable-nodpi", "app/src/main/res/drawable-nodpi").map(::File).first { it.isDirectory }
        val files = dir.listFiles { f -> f.name.startsWith("wp_") && f.name.endsWith(".webp") }!!.sortedBy { it.name }
        assertTrue(files.size >= 10)
        val (minW, minH) = DreamPhoto.bitmapSize(1920, 1080)
        for (f in files) {
            val (w, h) = webpSize(f.readBytes())
            assertTrue("${f.name}: ${w}x$h", w >= minW && h >= minH)
        }
    }

    private fun webpSize(b: ByteArray): Pair<Int, Int> {
        fun u16(i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
        fun u24(i: Int) = u16(i) or ((b[i + 2].toInt() and 0xff) shl 16)
        val chunk = String(b, 12, 4, Charsets.US_ASCII)
        return when (chunk) {
            "VP8 " -> (u16(26) and 0x3fff) to (u16(28) and 0x3fff)
            "VP8L" -> {
                val v = u16(21) or (u16(23) shl 16)
                ((v and 0x3fff) + 1) to (((v shr 14) and 0x3fff) + 1)
            }
            "VP8X" -> (u24(24) + 1) to (u24(27) + 1)
            else -> error("WebP desconhecido: $chunk")
        }
    }
}
