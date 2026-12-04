# Souhi Transport for Nukkit

Encrypted TCP backend for Cloudburst Nukkit. It uses the same Transport v2 wire protocol as [Waterdog](https://github.com/souhiac/transport-wd) and forwards Bedrock packets into Nukkit's `Network.processBatch` and `Player.handleDataPacket` pipeline.

## Architecture

Waterdog opens a TCP connection to this plugin. The plugin checks the v2 authenticated handshake, derives directional ChaCha20-Poly1305 keys, then accepts the forwarded login metadata. It builds Nukkit's self-signed Bedrock login from that metadata and queues it through Nukkit's ordinary player/session processing. Authenticated Transport is the trust boundary; keep the TCP endpoint private to Waterdog and use `xbox-auth=false` on the backend.

The plugin registers an Nukkit `AdvancedSourceInterface` and `NetworkPlayerSession`. By default it shuts down Nukkit's native NetherNet listener, so this backend only accepts players through Transport. Set `disable-native-network: false` only if you intentionally want both entry paths.

## Transport v2

The packet IDs, handshake transcript, HMAC-SHA-256 proof, HKDF-SHA-256 derivation, direction-specific ChaCha20-Poly1305 encryption, login metadata, batches, disconnects, and latency packets match `transport-wd` and `transport-pnx`. The default maximum plaintext frame is 2 MiB; the length decoder includes the 24-byte AEAD overhead.

Waterdog must use Zlib or no compression for this backend. Keep `use-zstd: false` in the Waterdog Transport configuration. Zstd is not supported by this plugin. Snappy batches are normalized to Zlib by Waterdog's Transport codec.

## Configuration

On first start, edit `plugins/SouhiTransport/config.yml`:

```yaml
secret-key: "same value as Waterdog Transport; do not commit it"
bind-address: "127.0.0.1"
port: 19140
max-frame-bytes: 2097152
handshake-timeout-seconds: 5
tcp-no-delay: true
disable-native-network: true
```

The plugin refuses to start with an empty or placeholder key. It never generates or logs the shared secret. Use the same `max-frame-bytes` value on Waterdog. For a remote proxy, bind to a private interface and firewall the port so only Waterdog can connect.

Add a TCP backend entry to Waterdog's `servers` map:

```yaml
nukkit:
  address: 127.0.0.1:19140
  server_type: tcp
```

Make it the default by listing `nukkit` first in `listener.priorities`, while retaining the existing PNX entry as the next priority:

```yaml
listener:
  priorities:
    - nukkit
    - powernukkitx
```

Players can also switch with Waterdog's `/server nukkit` command. The Waterdog process must load the entry before it can route connections.

## Installation

1. Build the plugin and copy `build/libs/transport-nk-<version>.jar` to Nukkit's `plugins/` directory.
2. Start Nukkit once, then set the plugin key to Waterdog's existing `secret-key` and configure a free TCP port.
3. Set `xbox-auth=false` in `server.properties`. Restrict access to the Nukkit host and TCP port to Waterdog.
4. Add the Nukkit TCP backend to Waterdog. Keep Waterdog's `use-zstd` disabled.
5. Restart Nukkit to load plugin configuration. Do not expose the backend listener to public clients.

## Build and tests

Requirements: JDK 17 or newer. The plugin compiles against the published Cloudburst Nukkit `1.0-SNAPSHOT` API from OpenCollab snapshots; Nukkit classes are not bundled in the plugin jar.

```powershell
.\gradlew.bat --no-daemon clean test jar
```

The tests cover Transport v2 handshake key agreement and rejection, direction/replay protections, encrypted forwarding, and the frame size limit. A live Waterdog-to-Nukkit login and gameplay test is still required for each release candidate.

## Releases

GitHub Actions runs tests and builds the jar on pushes and pull requests to `main`. A `vX.Y.Z` tag triggers a release build; the workflow checks that the tag matches both `build.gradle.kts` and `plugin.yml`, then attaches the actual plugin jar to the GitHub release.
