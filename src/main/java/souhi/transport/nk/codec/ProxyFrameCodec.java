package souhi.transport.nk.codec;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageCodec;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import souhi.transport.nk.TransportConnection;
import souhi.transport.nk.protocol.DisconnectPacket;
import souhi.transport.nk.protocol.ForwardPacket;
import souhi.transport.nk.protocol.HandshakePacket;
import souhi.transport.nk.protocol.LatencyPacket;
import souhi.transport.nk.protocol.LoginPacket;

public final class ProxyFrameCodec extends MessageToMessageCodec<souhi.transport.nk.protocol.ProxyPacket, ByteBuf> {
    public static final String NAME = "transport-bedrock-bridge";
    private enum State { HANDSHAKE, LOGIN, ACTIVE, CLOSED }

    private final TransportConnection connection;
    private State state = State.HANDSHAKE;
    private ScheduledFuture<?> timeout;

    public ProxyFrameCodec(TransportConnection connection) {
        this.connection = connection;
    }

    @Override
    public void channelActive(ChannelHandlerContext context) throws Exception {
        this.connection.logTransportEvent("TCP transport channel opened from " + context.channel().remoteAddress());
        this.scheduleTimeout(context);
        super.channelActive(context);
    }

    @Override
    protected void encode(ChannelHandlerContext context, ByteBuf batch, List<Object> output) {
        // batch = compression prefix + compressed Bedrock batch; the codec releases the original.
        output.add(new ForwardPacket(batch.retainedSlice()));
    }

    @Override
    protected void decode(ChannelHandlerContext context, souhi.transport.nk.protocol.ProxyPacket packet, List<Object> output) {
        if (packet instanceof HandshakePacket request) {
            if (this.state != State.HANDSHAKE) throw new IllegalStateException("Unexpected Transport handshake");
            var response = this.connection.encryption().acceptClientHandshake(request);
            this.state = State.LOGIN;
            this.connection.logTransportEvent("Encrypted transport handshake accepted; awaiting forwarded login.");
            context.writeAndFlush(response);
            this.scheduleTimeout(context);
            return;
        }
        if (packet instanceof LoginPacket login) {
            if (this.state != State.LOGIN) throw new IllegalStateException("Transport login arrived before handshake");
            this.cancelTimeout();
            this.connection.beginLogin(login);
            this.state = State.ACTIVE;
            this.connection.logTransportEvent("Forwarded login accepted; transport state is ACTIVE.");
            return;
        }
        if (packet instanceof ForwardPacket forward) {
            // The next handler (Nukkit session) owns and releases the retained slice.
            if (this.state == State.ACTIVE) output.add(forward.getPayload().retainedSlice());
            return;
        }
        if (packet instanceof LatencyPacket latency) {
            if (latency.isResponse()) throw new IllegalStateException("Unexpected Transport latency response");
            context.writeAndFlush(new LatencyPacket(latency.getTimestamp(), 0));
            return;
        }
        if (packet instanceof DisconnectPacket) {
            this.state = State.CLOSED;
            context.close();
            return;
        }
        throw new IllegalStateException("Unexpected Transport packet " + packet.getClass().getSimpleName());
    }

    @Override
    public void channelInactive(ChannelHandlerContext context) throws Exception {
        this.connection.logTransportEvent("TCP transport channel closed while state=" + this.state);
        this.state = State.CLOSED;
        this.cancelTimeout();
        super.channelInactive(context);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
        this.connection.logTransportError("Transport protocol failure while state=" + this.state, cause);
        context.close();
    }

    private void scheduleTimeout(ChannelHandlerContext context) {
        this.cancelTimeout();
        this.timeout = context.executor().schedule(() -> {
            if (this.state == State.HANDSHAKE || this.state == State.LOGIN) context.close();
        }, this.connection.handshakeTimeoutSeconds(), TimeUnit.SECONDS);
    }

    private void cancelTimeout() {
        if (this.timeout != null) {
            this.timeout.cancel(false);
            this.timeout = null;
        }
    }
}
