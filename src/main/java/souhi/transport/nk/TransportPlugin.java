package souhi.transport.nk;

import cn.nukkit.plugin.PluginBase;
import cn.nukkit.network.NetherNetInterface;
import cn.nukkit.network.SourceInterface;
import java.util.ArrayList;

public final class TransportPlugin extends PluginBase {
    private TransportInterface transport;

    @Override
    public void onEnable() {
        TransportConfig config;
        try {
            config = TransportConfig.load(this);
        } catch (RuntimeException exception) {
            this.getLogger().error("Transport is not configured; no shared key was generated or logged.", exception);
            this.getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (this.getServer().xboxAuth) {
            this.getLogger().warning("xbox-auth is enabled: forwarded Transport logins are self-signed and will be rejected. Set xbox-auth=false and restrict backend access to the proxy.");
        }

        TransportInterface network = new TransportInterface(this, config);
        try {
            network.start();
        } catch (RuntimeException exception) {
            this.getLogger().error("Unable to start the Transport TCP server", exception);
            this.getServer().getPluginManager().disablePlugin(this);
            return;
        }
        this.transport = network;
        cn.nukkit.network.Network nukkitNetwork = this.getServer().getNetwork();
        nukkitNetwork.registerInterface(network);
        if (config.disableNativeNetwork) {
            for (SourceInterface source : new ArrayList<>(nukkitNetwork.getInterfaces())) {
                if (source instanceof NetherNetInterface) {
                    source.shutdown();
                    nukkitNetwork.unregisterInterface(source);
                    this.getLogger().info("Disabled Nukkit's native Bedrock interface; connections must use the Transport backend.");
                }
            }
        }
    }

    @Override
    public void onDisable() {
        if (this.transport != null) {
            this.getServer().getNetwork().unregisterInterface(this.transport);
            this.transport.shutdown();
            this.transport = null;
        }
    }
}
