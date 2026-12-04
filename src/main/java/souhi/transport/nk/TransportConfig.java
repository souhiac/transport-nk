package souhi.transport.nk;

import cn.nukkit.plugin.PluginBase;
import cn.nukkit.utils.Config;

final class TransportConfig {
    final String secretKey;
    final String bindAddress;
    final int port;
    final int maxFrameBytes;
    final int handshakeTimeoutSeconds;
    final boolean tcpNoDelay;
    final boolean disableNativeNetwork;

    TransportConfig(String secretKey, String bindAddress, int port, int maxFrameBytes, int handshakeTimeoutSeconds, boolean tcpNoDelay, boolean disableNativeNetwork) {
        this.secretKey = secretKey;
        this.bindAddress = bindAddress;
        this.port = Math.max(1, Math.min(65535, port));
        this.maxFrameBytes = Math.max(1024, Math.min(2 * 1024 * 1024, maxFrameBytes));
        this.handshakeTimeoutSeconds = Math.max(1, Math.min(30, handshakeTimeoutSeconds));
        this.tcpNoDelay = tcpNoDelay;
        this.disableNativeNetwork = disableNativeNetwork;
    }

    static TransportConfig load(PluginBase plugin) {
        plugin.saveDefaultConfig();
        Config config = plugin.getConfig();
        String key = config.getString("secret-key", "").trim();
        if (key.isEmpty() || key.equalsIgnoreCase("change-me")) {
            throw new IllegalStateException("Set secret-key in config.yml to the same value configured in Waterdog Transport.");
        }
        return new TransportConfig(
            key,
            config.getString("bind-address", "127.0.0.1"),
            config.getInt("port", 19140),
            config.getInt("max-frame-bytes", 2 * 1024 * 1024),
            config.getInt("handshake-timeout-seconds", 5),
            config.getBoolean("tcp-no-delay", true),
            config.getBoolean("disable-native-network", true));
    }
}
