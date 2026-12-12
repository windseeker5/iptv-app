package com.kdresdell.iptvtv.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JpTriggerTest {
    @Test
    fun jpFirstAsksJp() {
        assertEquals("où est le match de l'Océanic?", JpTrigger.question("JP où est le match de l'Océanic?"))
        assertEquals("where's the game", JpTrigger.question("jp, where's the game"))
        assertEquals("quel canal", JpTrigger.question("J.P. quel canal"))
        assertEquals("quel canal", JpTrigger.question("J.-P. quel canal"))
        assertEquals("quel canal", JpTrigger.question("J-P: quel canal"))
        assertEquals("quel canal", JpTrigger.question("GP quel canal"))
        assertEquals("quel canal", JpTrigger.question("g.p. quel canal"))
        assertEquals("quel canal", JpTrigger.question("Jay Pee quel canal"))
        assertEquals("quel canal", JpTrigger.question("Jipé quel canal"))
        assertEquals("quel canal", JpTrigger.question("hey JP quel canal"))
        assertEquals("quel canal", JpTrigger.question("Dis, JP, quel canal"))
        assertEquals("", JpTrigger.question("JP"))
        assertEquals("", JpTrigger.question("jp "))
    }

    @Test
    fun anythingElseIsANormalSearch() {
        assertNull(JpTrigger.question("tva sports"))
        assertNull(JpTrigger.question("jpeg"))
        assertNull(JpTrigger.question("GPS"))
        assertNull(JpTrigger.question("J Paul"))
        assertNull(JpTrigger.question("Jeopardy"))
        assertNull(JpTrigger.question("the jp show"))
        assertNull(JpTrigger.question("JP's"))
        assertNull(JpTrigger.question(""))
    }
}
