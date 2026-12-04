package souhi.transport.nk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import cn.nukkit.network.CompressionProvider;
import cn.nukkit.network.Network;
import cn.nukkit.network.protocol.DataPacket;
import cn.nukkit.network.protocol.ProtocolInfo;
import cn.nukkit.network.protocol.RequestNetworkSettingsPacket;
import cn.nukkit.utils.BinaryStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class NukkitBatchDecodeTest {
    @Test
    void normalNukkitBatchPathDecodesTransportPayload() throws Exception {
        BinaryStream batch = new BinaryStream();
        batch.putUnsignedVarInt(6);
        batch.putUnsignedVarInt(ProtocolInfo.REQUEST_NETWORK_SETTINGS_PACKET & 0xff);
        batch.putInt(ProtocolInfo.CURRENT_PROTOCOL);

        List<DataPacket> packets = new ArrayList<>();
        new Network(null).processBatch(batch.getBuffer(), packets, CompressionProvider.NONE);

        RequestNetworkSettingsPacket request = assertInstanceOf(RequestNetworkSettingsPacket.class, packets.get(0));
        assertEquals(ProtocolInfo.CURRENT_PROTOCOL, request.protocolVersion);
    }
}
