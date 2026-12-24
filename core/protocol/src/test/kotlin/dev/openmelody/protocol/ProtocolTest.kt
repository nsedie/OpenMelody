package dev.openmelody.protocol

import org.junit.Assert.*
import org.junit.Test

/** [COMMUNITY-BASELINE-064414] Fixtures encode supplied packets and documented model rows. */
class ProtocolTest {
    @Test fun varintBoundaries() {
        listOf(0, 127, 128, 16383, 16384, 65535, Int.MAX_VALUE).forEach {
            val encoded = Varint.encode(it)
            assertEquals(it to encoded.size, Varint.decode(encoded))
        }
        assertArrayEquals(bytes(0x83, 1), Varint.encode(131))
        listOf(bytes(128), bytes(128, 0), bytes(255, 255, 255, 255, 8)).forEach {
            assertThrows(IllegalArgumentException::class.java) { Varint.decode(it) }
        }
    }

    @Test fun packetTruncationAndEndian() {
        val packet = Packet(Command.GESTURES.id, 42, bytes(1, 2))
        assertArrayEquals(bytes(8, 1, 42, 2, 0, 1, 2), packet.encode())
        val decoded = Packet.parse(packet.encode())
        assertEquals(packet.command, decoded.command)
        assertEquals(42, decoded.seq)
        assertEquals(0x8108, Command.GESTURES.reply)
        assertFalse(decoded.ok)
        assertThrows(IllegalArgumentException::class.java) { Packet.parse(bytes(8, 1, 42, 2, 0, 1)) }
    }

    @Test fun frameLengthIncludesFlagsAndTwoByteVarint() {
        val frame = Framer.encode(Packet(Command.GESTURES.reply, 1, ByteArray(124))).single()
        assertArrayEquals(bytes(0xAA, 0x83, 1, 0, 0), frame.copyOf(5))
        val stream = Framer()
        val packets = (bytes(0, 1, 2) + frame + frame).toList().chunked(7).flatMap {
            stream.feed(it.toByteArray())
        }
        assertEquals(2, packets.size)
        assertEquals(124, packets.first().data.size)
    }

    @Test fun fragmentedInputEveryByteAndCounterWrap() {
        val payload = ByteArray(5000) { it.toByte() }
        for (mtu in listOf(20, 64, 129, 130, 660)) {
            val frames = Framer.encode(Packet(Command.CUSTOM.reply, 1, payload), mtu)
            assertTrue(frames.all { it.size <= mtu })
            val framer = Framer()
            val packets = frames.flatMap { it.flatMap { b -> framer.feed(byteArrayOf(b)) } }
            assertArrayEquals(payload, packets.single().data)
        }
    }

    @Test fun malformedSliceDoesNotSpliceTwoRecords() {
        val packet = Packet(Command.CUSTOM.reply, 1, ByteArray(100))
        val frames = Framer.encode(packet, 20)
        val framer = Framer()
        assertTrue(framer.feed(frames.last()).isEmpty())
        assertTrue(framer.feed(frames.first()).isEmpty())
        assertTrue(frames.drop(2).flatMap { framer.feed(it) }.isEmpty())
        assertEquals(packet.command, framer.feed(Framer.encode(packet).single()).single().command)
    }

    @Test fun whiteListAndCapabilities() {
        assertTrue(Command.entries.none { it.id ushr 8 == 3 || it.id ushr 8 == 15 })
        assertTrue(Command.WRITE_GESTURES.supported(bytes(8)))
        assertFalse(Command.WRITE_GESTURES.supported(bytes(4)))
        assertFalse(Command.SET_PROMPT.supported(bytes(255)))
        assertTrue(Command.SET_BASS.supported(bytes(0, 0, 0, 0, 64)))
        assertTrue(Reports.isNord(bytes(0, 0x14, 0x44, 6)))
        assertFalse(Reports.isNord(bytes(0, 0x14, 0x54, 6)))
    }

    @Test fun helloRegisterAndModeVectors() {
        assertEquals("AA 07 00 00 00 01 23 00 00 12", OpoV1.hello().hex())
        assertEquals("AA 0C 00 00 00 85 41 05 00 00 B5 50 A0 69", OpoV1.register().hex())
        assertEquals("AA 0C 00 00 00 85 41 05 00 00 01 02 03 04", OpoV1.register("01020304").hex())
        assertThrows(IllegalArgumentException::class.java) { OpoV1.register("001122") }
        assertEquals("AA 0A 00 00 04 04 42 03 00 01 01 01", OpoV1.anc(Anc.ANC).hex())
        assertEquals(2, AncCodec.set(Anc.ANC, false).u(2))
        assertEquals(4, AncCodec.set(Anc.OFF, true).u(2))
        assertEquals(Anc.SMART, AncCodec.report(bytes(1, 1, 128, 0), false))
        assertNull(AncCodec.report(bytes(2, 1, 1, 0), false))
    }

    @Test fun timeReplyExplainsRegisterShape() {
        val time = Events.answerTime(Packet(Events.TIME, 0x41), 0x69A050B5L)
        assertArrayEquals(OpoV1.register(), Framer.encode(time).single())
    }

    @Test fun updateOnlyMainRowPreservingUnknownAndCallRows() {
        val read = bytes(0, 4, 2, 1, 4, 8, 2, 6, 6, 28, 2, 1, 6, 11, 2, 1, 5, 7)
        val table = GestureTable.decode(read)
        val rightHold = Key(Side.RIGHT, Slot.HOLD)
        assertEquals(Action.ANC_CYCLE, table.mappings[rightHold])
        assertEquals(Action.VOLUME_UP, table.mappings[Key(Side.RIGHT, Slot.LONG_HOLD)])
        assertEquals(2, table.unknown.size)
        val next = table.withChange(rightHold, Action.PLAY_PAUSE)
        val expected = read.copyOfRange(1, read.size).apply { this[4] = 1 }
        assertArrayEquals(expected, next.writeBody())
        assertThrows(IllegalArgumentException::class.java) {
            table.withChange(Key(Side.LEFT, Slot.LONG_HOLD), Action.PLAY_PAUSE)
        }
    }

    @Test fun unknownActionOrAmbiguousSlotNeverWritten() {
        val row = bytes(2, 1, 4, 8)
        val duplicate = GestureTable.decode(bytes(0, 2) + row + row)
        assertTrue(duplicate.mappings.isEmpty())
        assertTrue(GestureTable.decode(bytes(0, 1, 2, 1, 4, 239)).mappings.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { GestureTable.decode(bytes(0, 2) + row) }
        assertThrows(IllegalArgumentException::class.java) { GestureTable.decode(bytes(1, 1) + row) }
    }

    @Test fun eqOnlyOwnSixBandProfile() {
        val gains = listOf(-6, 2, 3, -3, 0, 6)
        val create = Reports.saveEq(gains, emptyList())
        assertEquals(1, create.u(0))
        val list = Reports.custom(bytes(1) + create)!!
        assertEquals(gains, list.single().gains)
        assertEquals(2, Reports.saveEq(gains, list).u(0))
        assertNull(Reports.custom(bytes(1) + create.copyOf(10)))
        val occupied = List(3) { Reports.Custom(it, false, "Other", gains) }
        assertThrows(IllegalArgumentException::class.java) { Reports.saveEq(gains, occupied) }
    }

    @Test fun classicOrderRequiresKnownSdpForGenericSpp() {
        assertFalse(Services.SPP in Services.classicOrder(null))
        assertFalse(Services.SPP in Services.classicOrder(setOf(Services.ALTERNATE)))
        assertEquals(listOf(Services.PRIMARY, Services.ALTERNATE, Services.SPP), Services.classicOrder(emptySet()))
    }
}
