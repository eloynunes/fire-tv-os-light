package com.firetvoslight.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Test

class PersonalPhotosTest {
    @Test fun picksImagesInNameOrder() {
        assertEquals(
            listOf("a.JPG", "b.png", "C.jpeg", "d.webp"),
            PersonalPhotos.pick(listOf("d.webp", "nota.txt", ".oculta.jpg", "C.jpeg", "b.png", "a.JPG", "semext")),
        )
    }

    @Test fun sampleKeepsPhotoCoveringScreen() {
        assertEquals(1, PersonalPhotos.sampleSize(2576, 1450, 2074, 1166))
        assertEquals(1, PersonalPhotos.sampleSize(4032, 3024, 2074, 1166))
        assertEquals(4, PersonalPhotos.sampleSize(8400, 4800, 2074, 1166))
        assertEquals(1, PersonalPhotos.sampleSize(800, 600, 2074, 1166))
    }
}
