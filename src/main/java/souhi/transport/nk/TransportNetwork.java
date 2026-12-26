package souhi.transport.nk;

import cn.nukkit.Server;
import cn.nukkit.network.Network;
import cn.nukkit.network.protocol.DataPacket;
import java.util.Map;
import java.util.function.Supplier;

/** Uses the host's batch parser and limits without modifying its shared packet pool. */
final class TransportNetwork extends Network {
    // Network.processBatch maps every wire ID >= 300 to id - 100 before getPacket.
    private static final int OFFSET = 100;
    private static final int NATIVE_IDS = 256;
    private static final int MAX_PACKET_ID = 0x3ff;

    private final Network delegate;
    private final Map<Integer, Supplier<? extends TransportPacket>> factories;

    TransportNetwork(Server server, Network delegate, Map<Integer, Supplier<? extends TransportPacket>> factories) {
        super(server);
        this.delegate = delegate;
        this.factories = Map.copyOf(factories);
        this.factories.forEach((id, factory) -> {
            if (id < NATIVE_IDS + OFFSET || id > MAX_PACKET_ID || delegate.getPacket(id - OFFSET) != null) {
                throw new IllegalArgumentException("Invalid or occupied Transport packet ID " + id);
            }
            if (factory.get().packetId() != id) {
                throw new IllegalArgumentException("Transport decoder ID mismatch for " + id);
            }
        });
    }

    @Override
    public DataPacket getPacket(int id) {
        if (id >= NATIVE_IDS && id <= MAX_PACKET_ID - OFFSET) {
            Supplier<? extends TransportPacket> factory = this.factories.get(id + OFFSET);
            if (factory != null) {
                return factory.get();
            }
        }
        return this.delegate.getPacket(id);
    }
}
