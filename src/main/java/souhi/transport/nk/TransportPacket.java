package souhi.transport.nk;

import cn.nukkit.network.protocol.DataPacket;

/**
 * An extension to the authenticated Transport stream. Nukkit's byte packet IDs
 * cannot represent these frames. They only enter DataPacketReceiveEvent after
 * login, never the native player's byte-indexed dispatcher.
 */
public abstract class TransportPacket extends DataPacket {
    public abstract int packetId();

    @Override
    public final byte pid() {
        throw new UnsupportedOperationException("Transport packets require full Bedrock packet IDs");
    }

    @Override
    public final TransportPacket reset() {
        this.count = 0;
        this.setOffset(0);
        this.putUnsignedVarInt(this.packetId());
        return this;
    }
}
