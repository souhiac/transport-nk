package souhi.transport.nk;

import cn.nukkit.Player;
import cn.nukkit.Server;
import cn.nukkit.event.server.DataPacketReceiveEvent;
import cn.nukkit.network.CompressionProvider;
import cn.nukkit.network.protocol.BatchPacket;
import cn.nukkit.network.protocol.DataPacket;
import cn.nukkit.network.protocol.NetworkSettingsPacket;
import cn.nukkit.network.protocol.ResourcePackClientResponsePacket;
import cn.nukkit.network.protocol.ResourcePackStackPacket;
import cn.nukkit.network.protocol.ResourcePacksInfoPacket;
import cn.nukkit.network.session.NetworkPlayerSession;
import cn.nukkit.utils.BinaryStream;
import com.google.common.base.Preconditions;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.util.internal.PlatformDependent;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.TimeUnit;

/**
 * Nukkit session for one Transport TCP channel. Lifecycle, queues and batching follow
 * NetherNetPlayerSession; the wire payload is always "compression prefix + compressed batch".
 */
public final class TransportPlayerSession extends SimpleChannelInboundHandler<ByteBuf> implements NetworkPlayerSession {
    private static final int MAX_INBOUND_PACKETS = 2048;
    private static final int MAX_INBOUND_BYTES = 8 * 1024 * 1024;
    private static final int MAX_PACKETS_PER_TICK = 128;

    private final TransportInterface source;
    private final Channel channel;

    private final Queue<DataPacket> inbound = new ArrayDeque<>();
    private int inboundBytes;
    private final Queue<DataPacket> outbound = PlatformDependent.newMpscQueue();

    private volatile Player player;
    private volatile InetSocketAddress address;
    private volatile String disconnectReason;
    private volatile CompressionProvider compression = CompressionProvider.NONE;
    /** Set once the resource-pack stack has been sent: only then do client batches mean anything. */
    private volatile boolean ready;

    TransportPlayerSession(TransportInterface source, Channel channel) {
        this.source = source;
        this.channel = channel;
    }

    Channel channel() { return this.channel; }
    InetSocketAddress address() { return this.address; }
    void setAddress(InetSocketAddress address) { this.address = address; }
    String getDisconnectReason() { return this.disconnectReason; }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        this.stopReceiving("Channel Inactive");
        this.outbound.clear();
        ctx.fireChannelInactive();
    }

    @Override
    public void disconnect(String reason) {
        if (!this.stopReceiving(reason)) {
            return;
        }

        // Flush a queued DisconnectPacket, then give it a short time to be delivered.
        this.channel.eventLoop().execute(this::networkTick);
        this.channel.eventLoop().schedule(() -> this.channel.close(), 5, TimeUnit.MILLISECONDS);
    }

    @Override
    public void sendPacket(DataPacket packet) {
        if (!this.channel.isActive()) {
            return;
        }

        this.outbound.offer(packet);
    }

    @Override
    public void sendImmediatePacket(DataPacket packet, Runnable callback) {
        if (!this.channel.isActive()) {
            return;
        }

        if (packet instanceof NetworkSettingsPacket) {
            // Compression is negotiated by the proxy, never by the client: run the callback, send nothing.
            callback.run();
            return;
        }

        this.sendPacket(packet);
        this.channel.eventLoop().execute(() -> {
            this.networkTick();
            callback.run();
        });
    }

    @Override
    public void flush() {
        if (!this.channel.isActive()) {
            return;
        }

        this.channel.eventLoop().execute(this::networkTick);
    }

    private void networkTick() {
        if (!this.channel.isActive()) {
            return;
        }

        try {
            List<DataPacket> toBatch = new ObjectArrayList<>();
            List<DataPacket> synthetic = new ObjectArrayList<>();
            DataPacket packet;
            while ((packet = this.outbound.poll()) != null) {
                if (!(packet instanceof BatchPacket)) {
                    packet.tryEncode();
                }

                if (packet instanceof BatchPacket) {
                    if (!toBatch.isEmpty()) {
                        this.sendPackets(toBatch);
                        toBatch.clear();
                    }

                    this.write(((BatchPacket) packet).payload);
                } else {
                    toBatch.add(packet);
                    // The proxy already ran the client's resource-pack exchange: answer on its behalf.
                    if (packet instanceof ResourcePacksInfoPacket) {
                        synthetic.add(resourcePackResponse(ResourcePackClientResponsePacket.STATUS_HAVE_ALL_PACKS));
                    } else if (packet instanceof ResourcePackStackPacket) {
                        synthetic.add(resourcePackResponse(ResourcePackClientResponsePacket.STATUS_COMPLETED));
                        this.ready = true;
                    }
                }
            }

            if (!toBatch.isEmpty()) {
                this.sendPackets(toBatch);
            }
            if (!synthetic.isEmpty() && !this.offerInbound(synthetic)) {
                this.disconnect("Too much queued input");
            }
        } catch (Throwable e) {
            this.source.logError("Failed to tick Transport session for " + this.address, e);
        }
    }

    private static ResourcePackClientResponsePacket resourcePackResponse(byte status) {
        ResourcePackClientResponsePacket response = new ResourcePackClientResponsePacket();
        response.responseStatus = status;
        response.setBuffer(new byte[0]);
        return response;
    }

    /** Called on the Nukkit tick thread by TransportInterface once the Player exists. */
    void serverTick() {
        for (int i = 0; i < MAX_PACKETS_PER_TICK; i++) {
            DataPacket packet = this.pollInbound();
            if (packet == null) {
                return;
            }
            try {
                if (packet instanceof TransportPacket) {
                    if (this.player.isOnline() && this.player.spawned) {
                        this.player.getServer().getPluginManager().callEvent(new DataPacketReceiveEvent(this.player, packet));
                    }
                } else {
                    this.player.handleDataPacket(packet);
                }
            } catch (Throwable e) {
                this.source.logError("An error occurred whilst handling " + packet.getClass().getSimpleName()
                    + " for " + this.player.getName(), e);
            }
        }
    }

    private void sendPackets(Collection<DataPacket> packets) {
        BinaryStream batched = new BinaryStream();
        for (DataPacket packet : packets) {
            if (packet instanceof BatchPacket) {
                throw new IllegalArgumentException("Cannot batch BatchPacket");
            }
            if (!packet.isEncoded) {
                throw new IllegalStateException("Packet should have already been encoded");
            }
            byte[] buf = packet.getBuffer();
            batched.putUnsignedVarInt(buf.length);
            batched.put(buf);
        }

        try {
            CompressionProvider current = this.compression;
            // Prefix is read before compress() so both always describe the same algorithm.
            this.write(current.getPrefix(), current.compress(batched, Server.getInstance().networkCompressionLevel));
        } catch (Exception e) {
            this.source.logError("Unable to send packets", e);
        }
    }

    /** Pre-compressed payload from a BatchPacket: prefixed with the current algorithm, as upstream does. */
    private void write(byte[] compressedPayload) {
        this.write(this.compression.getPrefix(), compressedPayload);
    }

    private void write(byte prefix, byte[] compressedPayload) {
        // Ownership passes to the pipeline: ProxyFrameCodec retains a slice and releases this buffer.
        ByteBuf payload = this.channel.alloc().buffer(1 + compressedPayload.length);
        payload.writeByte(prefix);
        payload.writeBytes(compressedPayload);
        this.channel.writeAndFlush(payload).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
    }

    @Override
    public void setCompression(CompressionProvider compression) {
        Preconditions.checkNotNull(compression, "compression");
        this.compression = compression;
    }

    @Override
    public CompressionProvider getCompression() {
        return this.compression;
    }

    void setPlayer(Player player) {
        Preconditions.checkArgument(this.player == null && player != null);
        this.player = player;
    }

    @Override
    public Player getPlayer() {
        return this.player;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext context, ByteBuf buffer) {
        if (this.disconnectReason != null || !this.ready) {
            return;
        }

        try {
            if (buffer.readableBytes() < 2 || buffer.readableBytes() > MAX_INBOUND_BYTES) {
                throw new ProtocolException("Invalid batch size");
            }

            CompressionProvider batchCompression = CompressionProvider.byPrefix(buffer.readByte());
            byte[] payload = new byte[buffer.readableBytes()];
            buffer.readBytes(payload);
            List<DataPacket> packets = new ObjectArrayList<>();
            this.source.getNetwork().processBatch(payload, packets, batchCompression);
            if (!this.offerInbound(packets)) {
                this.disconnect("Too much queued input");
            }
        } catch (Exception e) {
            this.disconnect("Sent malformed packet");
            this.source.logDebug("Unable to process batch packet from " + this.address, e);
        }
    }

    /** Queues the synthetic login (network settings request + login) ahead of any client packet. */
    boolean queueLogin(List<DataPacket> packets) {
        return this.offerInbound(packets);
    }

    private synchronized boolean offerInbound(List<DataPacket> packets) {
        if (this.disconnectReason != null || packets.size() > MAX_INBOUND_PACKETS - this.inbound.size()) {
            return false;
        }

        int remaining = MAX_INBOUND_BYTES - this.inboundBytes;
        for (DataPacket packet : packets) {
            remaining -= packet.getRawBuffer().length;
            if (remaining < 0) {
                return false;
            }
        }

        this.inbound.addAll(packets);
        this.inboundBytes = MAX_INBOUND_BYTES - remaining;
        return true;
    }

    private synchronized DataPacket pollInbound() {
        DataPacket packet = this.inbound.poll();
        if (packet != null) {
            this.inboundBytes -= packet.getRawBuffer().length;
        }
        return packet;
    }

    private synchronized boolean stopReceiving(String reason) {
        if (this.disconnectReason != null) {
            return false;
        }

        this.disconnectReason = reason;
        this.inbound.clear();
        this.inboundBytes = 0;
        return true;
    }
}
