package souhi.transport.nk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import cn.nukkit.network.CompressionProvider;
import cn.nukkit.network.Network;
import cn.nukkit.network.protocol.DataPacket;
import cn.nukkit.network.protocol.ProtocolInfo;
import cn.nukkit.network.protocol.RequestNetworkSettingsPacket;
import cn.nukkit.utils.BinaryStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TransportNetworkTest {
    private static final int PRIVATE_ID = 0x1fa;

    @Test
    void mixedBatchDecodesPrivateAndNativePacketsInOrder() throws Exception {
        Network delegate = new Network(null);
        Network transport = new TransportNetwork(null, delegate, Map.of(PRIVATE_ID, () -> new BytePacket(PRIVATE_ID)));
        byte[] batch = mixedBatch();

        List<DataPacket> transportPackets = new ArrayList<>();
        transport.processBatch(batch, transportPackets, CompressionProvider.NONE);

        assertEquals(3, transportPackets.size());
        BytePacket first = assertInstanceOf(BytePacket.class, transportPackets.get(0));
        assertEquals(PRIVATE_ID, first.packetId());
        assertEquals(0x42, first.value);
        RequestNetworkSettingsPacket request =
                assertInstanceOf(RequestNetworkSettingsPacket.class, transportPackets.get(1));
        assertEquals(ProtocolInfo.CURRENT_PROTOCOL, request.protocolVersion);
        BytePacket last = assertInstanceOf(BytePacket.class, transportPackets.get(2));
        assertEquals(0x13, last.value);

        List<DataPacket> delegatePackets = new ArrayList<>();
        delegate.processBatch(batch, delegatePackets, CompressionProvider.NONE);

        assertEquals(1, delegatePackets.size());
        RequestNetworkSettingsPacket nativeRequest =
                assertInstanceOf(RequestNetworkSettingsPacket.class, delegatePackets.get(0));
        assertEquals(ProtocolInfo.CURRENT_PROTOCOL, nativeRequest.protocolVersion);
    }

    @Test
    void reencodingReplacesThePreviousHeaderAndPayload() {
        BytePacket packet = new BytePacket(PRIVATE_ID);
        packet.value = 0x42;
        packet.encode();
        assertArrayEquals(new byte[] {(byte) 0xfa, 0x03, 0x42}, packet.getBuffer());

        packet.value = 0x13;
        packet.encode();
        assertArrayEquals(new byte[] {(byte) 0xfa, 0x03, 0x13}, packet.getBuffer());
        assertThrows(UnsupportedOperationException.class, packet::pid);
    }

    @Test
    void rejectsFactoryIdsOutsideThePrivatePacketRange() {
        Network delegate = new Network(null);
        int lastNativeId = 355;
        int firstOversizedId = 1024;

        assertThrows(
                IllegalArgumentException.class,
                () -> new TransportNetwork(null, delegate, Map.of(lastNativeId, () -> new BytePacket(lastNativeId))));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TransportNetwork(
                        null, delegate, Map.of(firstOversizedId, () -> new BytePacket(firstOversizedId))));
    }

    private static byte[] mixedBatch() {
        BinaryStream nativePacket = new BinaryStream();
        nativePacket.putUnsignedVarInt(ProtocolInfo.REQUEST_NETWORK_SETTINGS_PACKET & 0xff);
        nativePacket.putInt(ProtocolInfo.CURRENT_PROTOCOL);

        BinaryStream batch = new BinaryStream();
        batch.putByteArray(new byte[] {(byte) 0xfa, 0x03, 0x42});
        batch.putByteArray(nativePacket.getBuffer());
        batch.putByteArray(new byte[] {(byte) 0xfa, 0x03, 0x13});
        return batch.getBuffer();
    }

    private static final class BytePacket extends TransportPacket {
        private final int id;
        private int value;

        private BytePacket(int id) {
            this.id = id;
        }

        @Override
        public int packetId() {
            return this.id;
        }

        @Override
        public void encode() {
            this.reset();
            this.putByte((byte) this.value);
        }

        @Override
        public void decode() {
            this.value = this.getByte();
        }
    }
}
