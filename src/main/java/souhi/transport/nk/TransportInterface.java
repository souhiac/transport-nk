package souhi.transport.nk;

import cn.nukkit.Player;
import cn.nukkit.Server;
import cn.nukkit.event.player.PlayerCreationEvent;
import cn.nukkit.network.AdvancedSourceInterface;
import cn.nukkit.network.Network;
import cn.nukkit.network.SourceInterface;
import cn.nukkit.network.protocol.DataPacket;
import cn.nukkit.network.protocol.RequestNetworkSettingsPacket;
import cn.nukkit.network.session.NetworkPlayerSession;
import io.netty.buffer.ByteBuf;
import io.netty.util.internal.PlatformDependent;
import java.lang.reflect.Constructor;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Registered with Network#registerInterface; creates Players on the Nukkit tick. */
public final class TransportInterface implements AdvancedSourceInterface {
    private final Server server;
    private final TransportTcpServer tcp;
    private volatile Network network;
    private volatile boolean accepting;

    /** Keyed by the forwarded client address; written by Netty threads, so concurrent. */
    private final Map<InetSocketAddress, TransportPlayerSession> sessions = new ConcurrentHashMap<>();
    private final Queue<TransportPlayerSession> creationQueue = PlatformDependent.newMpscQueue();
    private final Map<InetAddress, Long> blocked = new ConcurrentHashMap<>();

    TransportInterface(TransportPlugin plugin, TransportConfig config) {
        this.server = plugin.getServer();
        this.network = this.server.getNetwork();
        this.tcp = new TransportTcpServer(plugin, this, config);
    }

    void start() {
        this.tcp.start();
        this.accepting = true;
    }

    Network getNetwork() { return this.network; }
    boolean isAccepting() { return this.accepting; }
    void logDebug(String message, Throwable cause) { this.server.getLogger().debug(message, cause); }
    void logError(String message, Throwable cause) { this.server.getLogger().error(message, cause); }

    boolean isBlocked(InetSocketAddress address) {
        Long until = this.blocked.get(address.getAddress());
        if (until == null) return false;
        if (until > System.currentTimeMillis()) return true;
        this.blocked.remove(address.getAddress(), until);
        return false;
    }

    /** Netty thread: reserve the address, queue the synthetic login, hand the session to the tick. */
    void admit(TransportPlayerSession session, InetSocketAddress address, List<DataPacket> login) {
        if (this.sessions.putIfAbsent(address, session) != null) {
            throw new IllegalStateException("Forwarded address is already connected");
        }
        session.setAddress(address);
        if (!session.queueLogin(login)) {
            this.sessions.remove(address, session);
            throw new IllegalStateException("Unable to queue forwarded login");
        }
        this.creationQueue.offer(session);
    }

    static RequestNetworkSettingsPacket requestNetworkSettings(int protocol) {
        RequestNetworkSettingsPacket request = new RequestNetworkSettingsPacket();
        request.protocolVersion = protocol;
        request.setBuffer(new byte[0]);
        return request;
    }

    @Override
    public boolean process() {
        TransportPlayerSession session;
        while ((session = this.creationQueue.poll()) != null) {
            InetSocketAddress address = session.address();
            try {
                if (!session.channel().isOpen() || session.getDisconnectReason() != null) {
                    this.sessions.remove(address, session);
                    continue;
                }

                PlayerCreationEvent event = new PlayerCreationEvent(this, Player.class, Player.class, null, address);
                this.server.getPluginManager().callEvent(event);

                // Player's constructor resolves its NetworkPlayerSession through getSession(address).
                if (!event.getSocketAddress().equals(address)) {
                    this.sessions.remove(address, session);
                    if (this.sessions.putIfAbsent(event.getSocketAddress(), session) != null) {
                        throw new IllegalStateException("Address replaced by PlayerCreationEvent is in use");
                    }
                    session.setAddress(event.getSocketAddress());
                }

                Constructor<? extends Player> constructor = event.getPlayerClass()
                    .getConstructor(SourceInterface.class, Long.class, InetSocketAddress.class);
                Player player = constructor.newInstance(this, event.getClientId(), event.getSocketAddress());
                session.setPlayer(player);
                this.server.addPlayer(event.getSocketAddress(), player);
            } catch (Exception e) {
                this.server.getLogger().error("Failed to create Player", e);
                session.disconnect("Internal Server Error");
                this.sessions.remove(session.address(), session);
            }
        }

        Iterator<TransportPlayerSession> iterator = this.sessions.values().iterator();
        while (iterator.hasNext()) {
            TransportPlayerSession active = iterator.next();
            Player player = active.getPlayer();
            if (player == null) {
                continue; // not created yet, or closed before the tick reached it
            }
            if (active.getDisconnectReason() != null) {
                player.close(player.getLeaveMessage(), active.getDisconnectReason(), false);
                iterator.remove();
            } else {
                active.serverTick();
            }
        }
        return true;
    }

    @Override
    public int getNetworkLatency(Player player) {
        NetworkPlayerSession session = player.getNetworkSession();
        return session == null ? -1 : (int) session.getPing();
    }

    @Override
    public NetworkPlayerSession getSession(InetSocketAddress address) {
        return this.sessions.get(address);
    }

    @Override
    public void close(Player player) {
        this.close(player, "unknown reason");
    }

    @Override
    public void close(Player player, String reason) {
        NetworkPlayerSession playerSession = this.getSession(player.getSocketAddress());
        if (playerSession != null) {
            playerSession.disconnect(reason);
        }
    }

    @Override
    public void shutdown() {
        this.accepting = false;
        try {
            this.tcp.shutdown();
        } finally {
            this.creationQueue.clear();
            this.sessions.clear();
        }
    }

    @Override
    public void emergencyShutdown() {
        this.shutdown();
    }

    @Override
    public void blockAddress(InetSocketAddress address) {
        this.blockAddress(address, (int) TimeUnit.DAYS.toSeconds(100));
    }

    @Override
    public void blockAddress(InetSocketAddress address, int timeout) {
        this.blocked.put(address.getAddress(), System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(timeout));
    }

    @Override
    public void unblockAddress(InetSocketAddress address) {
        this.blocked.remove(address.getAddress());
    }

    @Override
    public void setNetwork(Network network) {
        this.network = network;
    }

    /**
     * Installs one extension registry on this listener only. Call the returned
     * removal action on the server thread when disabling the companion.
     */
    public Runnable registerPackets(Map<Integer, Supplier<? extends TransportPacket>> factories) {
        if (!this.server.isPrimaryThread() || this.network != this.server.getNetwork()) {
            throw new IllegalStateException("Transport requires an unmodified listener on the server thread");
        }
        Network previous = this.network;
        Network installed = new TransportNetwork(this.server, previous, factories);
        this.network = installed;
        return () -> {
            if (this.network == installed) {
                this.network = previous;
            }
        };
    }

    @Override
    public void sendRawPacket(InetSocketAddress socketAddress, ByteBuf payload) {
    }

    @Override
    public void setName(String name) {
    }

    @Override
    public Integer putPacket(Player player, DataPacket packet) {
        return this.putPacket(player, packet, false);
    }

    @Override
    public Integer putPacket(Player player, DataPacket packet, boolean needACK) {
        return this.putPacket(player, packet, needACK, false);
    }

    @Override
    public Integer putPacket(Player player, DataPacket packet, boolean needACK, boolean immediate) {
        NetworkPlayerSession session = player.getNetworkSession();
        if (session == null) {
            session = this.sessions.get(player.getSocketAddress());
        }
        if (session != null) {
            session.sendPacket(packet);
        }
        return null;
    }
}
