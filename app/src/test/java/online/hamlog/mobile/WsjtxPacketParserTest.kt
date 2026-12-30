package online.hamlog.mobile

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WsjtxPacketParserTest {
    @Test fun parsesQsoLoggedPacketAndBuildsAdif() {
        val packet = qsoPacket()
        val qso = WsjtxPacketParser.parse(packet)

        assertNotNull(qso)
        qso!!
        assertEquals("K1ABC", qso.call)
        assertEquals("FN42", qso.grid)
        assertEquals("FT8", qso.mode)
        assertEquals(14_074_000L, qso.frequencyHz)
        assertEquals("20m", qso.band())
        assertEquals(Instant.parse("2024-01-01T12:45:00Z"), qso.on)
        assertEquals(Instant.parse("2024-01-01T12:34:56Z"), qso.off)
        assertTrue(qso.toAdif().contains("<mode:3>FT8"))
        assertTrue(qso.toAdif().contains("<comment:12>тест QSO"))
        assertTrue(qso.toAdif().endsWith("<EOR>"))
    }

    @Test fun sendsUtcRegardlessOfPhoneTimeZone() = inZone("Asia/Yekaterinburg") {
        val adif = WsjtxPacketParser.parse(qsoPacket())!!.toAdif()
        assertTrue(adif, adif.contains("<qso_date:8>20240101<time_on:6>124500"))
        assertTrue(adif, adif.contains("<time_off:6>123456"))
    }

    @Test fun convertsLocalWallTimeButTrustsJtdx() = inZone("Asia/Yekaterinburg") {
        assertEquals(Instant.parse("2024-01-01T07:45:00Z"), WsjtxPacketParser.parse(qsoPacket(timeSpec = 0))!!.on)
        assertEquals(Instant.parse("2024-01-01T12:45:00Z"), WsjtxPacketParser.parse(qsoPacket(timeSpec = 0, program = "JTDX"))!!.on)
    }

    private fun inZone(id: String, block: () -> Unit) {
        val previous = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(id))
        try { block() } finally { java.util.TimeZone.setDefault(previous) }
    }

    @Test fun mapsFt4ToAdifSubmode() {
        val qso = WsjtxPacketParser.parse(qsoPacket(mode = "FT4"))!!
        assertTrue(qso.toAdif().contains("<mode:4>MFSK<submode:3>FT4"))
    }

    @Test fun recognizesHeartbeatAndRejectsMalformedPackets() {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).apply {
            writeInt(0xadbccbda.toInt()); writeInt(3); writeInt(0); writeInt(0)
        }
        val heartbeat = output.toByteArray()
        assertTrue(WsjtxPacketParser.isHeartbeat(heartbeat))
        assertNull(WsjtxPacketParser.parse(heartbeat))
        assertFalse(WsjtxPacketParser.isHeartbeat(byteArrayOf(1, 2, 3)))
        assertNull(WsjtxPacketParser.parse(byteArrayOf(1, 2, 3)))
        assertNull(WsjtxPacketParser.parse(ByteArray(2049)))
    }

    @Test fun rejectsInvalidQsoFieldsAndTimeValues() {
        assertNull(WsjtxPacketParser.parse(qsoPacket(call = "not a callsign")))
        assertNull(WsjtxPacketParser.parse(qsoPacket(grid = "BAD!")))
        assertNull(WsjtxPacketParser.parse(qsoPacket(offMillis = 86_400_000)))
    }

    @Test fun ipv4InputIsNumericAndBounded() {
        assertEquals("192.168.1.24", AgentNetwork.parseIpv4("192.168.1.24")?.hostAddress)
        assertNull(AgentNetwork.parseIpv4("192.168.1.256"))
        assertNull(AgentNetwork.parseIpv4("example.com"))
        assertNull(AgentNetwork.parseIpv4("127.1"))
    }

    private fun qsoPacket(mode: String = "FT8", call: String = "K1ABC", grid: String = "FN42", offMillis: Int = 45_296_000, timeSpec: Int = 1, program: String = "WSJT-X"): ByteArray {
        val output = ByteArrayOutputStream()
        val data = DataOutputStream(output)
        data.writeInt(0xadbccbda.toInt())
        data.writeInt(3)
        data.writeInt(5)
        data.writeQtString(program)
        data.writeDateTime(offMillis, timeSpec)
        data.writeQtString(call)
        data.writeQtString(grid)
        data.writeLong(14_074_000)
        data.writeQtString(mode)
        data.writeQtString("+05")
        data.writeQtString("-10")
        data.writeQtString("50")
        data.writeQtString("тест QSO")
        data.writeQtString("Иван")
        data.writeDateTime(45_900_000, timeSpec)
        data.writeQtString("R8CEW")
        data.writeQtString("R8CEW")
        data.writeQtString("LO31")
        data.writeQtString("+05") // SNT; present in WSJT-X QSO Logged v2/v3
        data.writeQtString("-10") // RCV
        return output.toByteArray()
    }

    private fun DataOutputStream.writeQtString(value: String?) {
        if (value == null) { writeInt(-1); return }
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataOutputStream.writeDateTime(millisSinceMidnight: Int, timeSpec: Int) {
        writeLong(2_460_311L) // 2024-01-01, Julian day number
        writeInt(millisSinceMidnight)
        writeByte(timeSpec) // 0 = local, 1 = UTC
    }
}
