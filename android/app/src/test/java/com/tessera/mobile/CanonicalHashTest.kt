package com.tessera.mobile

import com.tessera.mobile.data.CanonicalHash
import com.tessera.mobile.data.TesseraJson
import org.junit.Assert.assertEquals
import org.junit.Test

class CanonicalHashTest {

    @Test
    fun canonicalJsonMatchesNodeKeySortingAndSha256() {
        val raw1 = """{"b":1,"a":{"z":"中文","y":[3,2,1]}}"""
        val raw2 = """{"a":{"y":[3,2,1],"z":"中文"},"b":1}"""
        val el1 = TesseraJson.parseToJsonElement(raw1)
        val el2 = TesseraJson.parseToJsonElement(raw2)

        assertEquals("""{"a":{"y":[3,2,1],"z":"中文"},"b":1}""", CanonicalHash.canonicalString(el1))
        assertEquals(
            CanonicalHash.computeEntityContentHash(el1, false),
            CanonicalHash.computeEntityContentHash(el2, false)
        )
        assertEquals("DELETED", CanonicalHash.computeEntityContentHash(el1, true))
    }
}
