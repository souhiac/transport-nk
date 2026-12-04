package souhi.transport.nk;

import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.group.ChannelGroup;
import io.netty.handler.codec.LengthFieldBasedFrameDecoder;
import io.netty.handler.codec.LengthFieldPrepender;
import souhi.transport.nk.codec.ProxyFrameCodec;
import souhi.transport.nk.codec.ProxyPacketCodec;

final class TransportChannelInitializer extends ChannelInitializer<Channel> {
    private final TransportPlugin plugin;
    private final TransportInterface network;
    private final TransportConfig config;
    private final ChannelGroup channels;

    TransportChannelInitializer(TransportPlugin plugin, TransportInterface network, TransportConfig config, ChannelGroup channels) {
        this.plugin = plugin;
        this.network = network;
        this.config = config;
        this.channels = channels;
    }

    @Override
    protected void initChannel(Channel channel) {
        this.channels.add(channel);
        TransportPlayerSession session = new TransportPlayerSession(this.network, channel);
        TransportConnection connection = new TransportConnection(this.plugin, this.network, this.config, session);
        channel.attr(TransportConnection.ATTRIBUTE).set(connection);
        channel.pipeline()
            // A maximum-sized plaintext frame grows by 24 bytes after AEAD encryption.
            .addLast("transport-frame-decoder", new LengthFieldBasedFrameDecoder(this.config.maxFrameBytes + 28, 0, 4, 0, 4))
            .addLast("transport-frame-encoder", new LengthFieldPrepender(4))
            .addLast(ProxyPacketCodec.NAME, new ProxyPacketCodec(connection.encryption(), this.config.maxFrameBytes))
            .addLast(ProxyFrameCodec.NAME, new ProxyFrameCodec(connection))
            .addLast("nukkit-handler", session);
    }
}
