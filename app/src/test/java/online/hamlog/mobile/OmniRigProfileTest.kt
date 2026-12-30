package online.hamlog.mobile

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OmniRigProfileTest {
    @Test
    fun textCatProfileSetsAndReadsFrequency() {
        val profile = OmniRigProfile.parse("Kenwood.ini", """
            [pmFreqA]
            Command=(FA...........;)
            Value=2|11|vfText|1|0
            ReplyLength=0
            [STATUS1]
            Command=(FA;)
            ReplyEnd=(;)
            Validate=(FA...........;)
            Value1=2|11|vfText|1|0|pmFreq
        """.trimIndent())

        assertTrue(profile.isFrequencyCapable)
        assertEquals("FA00145500000;", profile.setFrequency(145_500_000).bytes.toString(Charsets.US_ASCII))
        assertEquals(145_500_000L, profile.decodeFrequency("FA00145500000;".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun icomCivProfileUsesAddressAndLittleEndianBcd() {
        val profile = OmniRigProfile.parse("IC-746 Pro.ini", """
            [pmFreqA]
            ;not supported
            [pmFreq]
            Command=FEFE66E0.05.0000000000.FD
            Value=5|5|vfBcdLU|1|0
            ReplyLength=17
            [STATUS1]
            Command=FEFE66E0.03.FD
            ReplyLength=17
            Validate=FFFFFFFFFFFF.FFFFFFFF.FF.0000000000.FF|FEFE66E003FD.FEFEE066.03.0000000000.FD
            Value1=11|5|vfBcdLU|1|0|pmFreq
        """.trimIndent())

        val expectedSet = hex("FEFE66E0050000504501FD")
        assertArrayEquals(expectedSet, profile.setFrequency(145_500_000).bytes)
        val reply = hex("FEFE66E003FDFEFEE066030000504501FD")
        assertEquals(145_500_000L, profile.decodeFrequency(reply))
    }

    @Test
    fun yaesuBinaryProfileEncodesTenHertzSteps() {
        val profile = OmniRigProfile.parse("FT-817.ini", """
            [pmFreqA]
            [pmFreq]
            Command=00000000.01
            Value=0|4|vfBcdBU|0.1|0
            ReplyLength=1
            [STATUS1]
            Command=0000000003
            ReplyLength=5
            Value1=0|4|vfBcdBU|10|0|pmFreq
        """.trimIndent())

        assertArrayEquals(hex("1455000001"), profile.setFrequency(145_500_000).bytes)
        assertEquals(145_500_000L, profile.decodeFrequency(hex("1455000003")))
    }

    private fun hex(value: String) = ByteArray(value.length / 2) { index -> value.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
}
