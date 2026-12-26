package com.tvapp.domain

import com.tvapp.data.stalker.extractJsElement
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinAndDomainLogicTest {

    @Test
    fun testReorderListMovesItemsSafely() {
        val items = listOf("A", "B", "C", "D")
        assertEquals(listOf("B", "A", "C", "D"), PinRepository.reorderList(items, 0, 1))
        assertEquals(listOf("A", "C", "B", "D"), PinRepository.reorderList(items, 2, -1))
        // Clamping at boundaries
        assertEquals(items, PinRepository.reorderList(items, 0, -1))
        assertEquals(items, PinRepository.reorderList(items, 3, 1))
    }

    @Test
    fun testQuirkyStalkerJsEnvelopeParsing() {
        assertNull(extractJsElement("""{"js":false}"""))
        assertNull(extractJsElement("""{"js":null}"""))
        assertNull(extractJsElement("   "))
        val arr = extractJsElement("""{"js":[{"id":"1"}]}""")
        assertTrue(arr is JsonArray)
    }
}
