package com.firetvoslight.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Trava: as fotos do pacote têm exatamente o tamanho da tela 1080p. Desenhadas 1:1, sem nenhuma reamostragem no
 * aparelho; na TV, foto reamostrada (ou aproximada em movimento) aparecia "craquelada" mesmo com print nítido.
 * E sem compressão com perda.
 */
class WallpaperFilesTest {
    @Test fun wallpaperFilesAreExactly1080p() {
        val dir = listOf("src/main/res/drawable-nodpi", "app/src/main/res/drawable-nodpi").map(::File).first { it.isDirectory }
        val files = dir.listFiles { f -> f.name.startsWith("wp_") && f.name.endsWith(".webp") }!!.sortedBy { it.name }
        assertTrue(files.size >= 10)
        for (f in files) {
            val b = f.readBytes()
            assertEquals(f.name, 1920 to 1080, webpSize(b))
            // Quase sem perda (VP8L): o WebP com perda (VP8) deixava blocos em céus e fundos lisos na TV.
            assertEquals(f.name, "VP8L", String(b, 12, 4, Charsets.US_ASCII))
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
