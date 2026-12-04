package souhi.transport.nk;

import cn.nukkit.network.protocol.DataPacket;
import cn.nukkit.network.protocol.ProtocolInfo;
import io.netty.util.AttributeKey;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import souhi.transport.nk.protocol.LoginPacket;
import souhi.transport.nk.security.EncryptionContext;
import souhi.transport.nk.security.TransportHandshake;

/** Per-channel glue between the Transport codecs and the Nukkit session/interface. */
public final class TransportConnection {
    static final AttributeKey<TransportConnection> ATTRIBUTE = AttributeKey.valueOf("souhi.transport.nk.connection");

    private final TransportPlugin plugin;
    private final TransportInterface network;
    private final TransportConfig config;
    private final TransportPlayerSession session;
    private final EncryptionContext encryption;

    TransportConnection(TransportPlugin plugin, TransportInterface network, TransportConfig config, TransportPlayerSession session) {
        this.plugin = plugin;
        this.network = network;
        this.config = config;
        this.session = session;
        this.encryption = new EncryptionContext(new TransportHandshake(config.secretKey));
    }

    public EncryptionContext encryption() { return this.encryption; }
    public int handshakeTimeoutSeconds() { return this.config.handshakeTimeoutSeconds; }
    public void logTransportEvent(String message) { this.plugin.getLogger().info(message); }
    public void logTransportError(String message, Throwable cause) { this.plugin.getLogger().error(message, cause); }

    /** Validates the proxy-vouched identity and hands the session to the Nukkit tick; throws to close. */
    public void beginLogin(LoginPacket login) {
        if (!this.network.isAccepting()) {
            throw new IllegalStateException("Nukkit is not accepting connections");
        }
        if (this.plugin.getServer().xboxAuth) {
            // Forwarded logins are self-signed; Player would reject them with xbox-auth enabled.
            throw new IllegalStateException("Transport requires xbox-auth=false on the backend");
        }
        if (!ProtocolInfo.SUPPORTED_PROTOCOLS.contains(login.getProtocol())) {
            throw new IllegalArgumentException("Unsupported Bedrock protocol " + login.getProtocol());
        }
        if (login.getXuid().isBlank() || login.getXuid().length() > 32) {
            throw new IllegalArgumentException("Invalid forwarded XUID");
        }
        if (login.getUsername().isBlank() || login.getUsername().length() > 32 || login.getUsername().chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid forwarded username");
        }
        InetSocketAddress address = parseAddress(login.getIp(), login.getPort());
        if (this.network.isBlocked(address)) {
            throw new IllegalArgumentException("Forwarded address is blocked");
        }

        List<DataPacket> packets = List.of(
            TransportInterface.requestNetworkSettings(login.getProtocol()),
            ForwardedLoginFactory.create(login));
        this.network.admit(this.session, address, packets);
        this.logTransportEvent("Transport login validated for " + login.getUsername() + " from " + address);
    }

    private static InetSocketAddress parseAddress(String ip, int port) {
        if (ip == null || ip.isBlank() || ip.length() > 64 || !ip.matches("[0-9a-fA-F:.]+")) {
            throw new IllegalArgumentException("Invalid forwarded IP address");
        }
        try {
            return new InetSocketAddress(InetAddress.getByName(ip), port);
        } catch (Exception exception) {
            throw new IllegalArgumentException("Invalid forwarded IP address", exception);
        }
    }
}
