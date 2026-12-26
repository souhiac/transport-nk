# Souhi Transport for Nukkit

`transport-nk` is the Nukkit backend for Souhi's shared Transport v2 protocol. It replaces the RakNet path between WaterdogPE and Nukkit with an authenticated TCP connection and sends Bedrock batches through Nukkit's normal network and player packet handlers.

> The protocol is shared with [`transport-wd`](https://github.com/souhiac/transport-wd), [`transport-pm`](https://github.com/souhiac/transport-pm), and [`transport-pnx`](https://github.com/souhiac/transport-pnx). Configure the same secret key on WaterdogPE and Nukkit.

## Architecture

The optional Souhi-NK companion for classic Nukkit requires a Transport build
with `TransportInterface.registerPackets`. This hook adds full-width packet IDs
on the authenticated TCP listener only. Nukkit still parses each batch, checks
its limits and handles all native packets. Private frames reach the receive
event on the server thread after login and spawn. Removing the registration
restores the original decoder. Other network interfaces keep their original
packet pool.

```mermaid
flowchart LR
    C[Bedrock client] --> W[WaterdogPE<br/>transport-wd]
    W <-->|TCP + encrypted Transport v2| T[transport-nk]
    T --> N[Nukkit Network.processBatch]
    N --> S[Nukkit Player session and packet handlers]
```

```mermaid
sequenceDiagram
    participant W as WaterdogPE
    participant T as Transport Nukkit
    participant N as Nukkit Network and Player session
    W->>T: TCP connect + v2 handshake
    T-->>W: Authenticated handshake response
    W->>T: Encrypted forwarded login metadata
    T->>N: Construct and queue Nukkit login
    W->>T: Encrypted ForwardPacket(compressed batch)
    T->>N: Network.processBatch, then Player.handleDataPacket
    N-->>T: Outgoing compressed Bedrock batch
    T-->>W: Encrypted ForwardPacket
```

Each TCP connection has its own Transport encryption state and Nukkit player session. The plugin implements Nukkit's `AdvancedSourceInterface` and `NetworkPlayerSession`. It authenticates the proxy before accepting login metadata, builds Nukkit's self-signed login from that trusted metadata, and queues decoded packets for Nukkit's normal player handlers.

The plugin disables Nukkit's native Bedrock interface by default, leaving WaterdogPE as the backend's only client entry point. Set `disable-native-network: false` only when direct native connections are intentional. Because the forwarded login is self-signed, set `xbox-auth=false` on Nukkit and keep the TCP listener private to WaterdogPE.

## Transport v2 protocol

| ID | Packet | Direction | Payload |
|---:|---|---|---|
| `0x01` | `LoginPacket` | WaterdogPE → Nukkit | Player IP and port, protocol, XUID, username, compressed client data |
| `0x02` | `DisconnectPacket` | Both | UTF-8 reason |
| `0x03` | `ForwardPacket` | Both | One compressed Bedrock batch |
| `0x04` | `HandshakePacket` | WaterdogPE → Nukkit | Version, capabilities, 16-byte nonce, HMAC-SHA-256 proof |
| `0x05` | `LatencyPacket` | Both | Timestamp and latency fields |
| `0x08` | `HandshakeResponsePacket` | Nukkit → WaterdogPE | Version, capabilities, both nonces, HMAC-SHA-256 proof |

The handshake authenticates both peers before login metadata is accepted. HKDF-SHA-256 derives separate keys for each direction. ChaCha20-Poly1305 authenticates each frame with a direction-bound sequence number; replayed, reordered, truncated, or modified frames close the affected connection. The shared secret is never sent over TCP.

## Compression

`ForwardPacket` carries the Bedrock batch with its compression prefix and payload. The transport layer preserves the batch; Nukkit's normal network path decodes it and dispatches its packets. Use Zlib or no compression with this backend and set `use-zstd: false` in WaterdogPE's Transport configuration. Zstandard batches are not supported by this Nukkit backend.

## Configuration

On first start, edit `plugins/SouhiTransport/config.yml`:

```yaml
secret-key: ""
bind-address: "127.0.0.1"
port: 19140
max-frame-bytes: 2097152
handshake-timeout-seconds: 5
tcp-no-delay: true
disable-native-network: true
```

Set `secret-key` to the existing key configured in WaterdogPE's Transport plugin. The plugin refuses to start with an empty or placeholder key and never generates or logs one. Keep the configured frame limit within 1 KiB to 2 MiB and restrict the listener to WaterdogPE.

Add Nukkit to WaterdogPE's `servers` map as a TCP backend:

```yaml
nukkit:
  address: 127.0.0.1:19140
  server_type: tcp
```

To make Nukkit the default destination, put it first in `listener.priorities` and keep PNX as the next option if it should remain available:

```yaml
listener:
  priorities:
    - nukkit
    - powernukkitx
```

Players can also switch with WaterdogPE's `/server nukkit` command. WaterdogPE must load the server entry before it can route connections.

## Installation

1. Build the plugin and copy `build/libs/transport-nk-<version>.jar` into Nukkit's `plugins/` directory.
2. Start Nukkit once, then set the plugin's `secret-key` to the existing WaterdogPE key.
3. Set `xbox-auth=false` in `server.properties` and keep the Nukkit TCP port private to WaterdogPE.
4. Add the TCP server entry and matching secret key to WaterdogPE's Transport configuration. Set `use-zstd: false`.
5. Restart Nukkit and WaterdogPE to load their configuration changes.

## Build and tests

Requirements: JDK 17 or newer. The plugin compiles against the published Cloudburst Nukkit `1.0-SNAPSHOT` API. Nukkit is a compile-time dependency and is not bundled in the plugin JAR.

```powershell
.\gradlew.bat --no-daemon clean test jar
```

The tests cover handshake agreement and rejection, direction and replay checks, encrypted forwarding and frame limits, forwarded login metadata, and Nukkit batch decoding.

## Validation

- The plugin builds against the Nukkit API and the isolated Nukkit server starts with the Transport TCP listener.
- A live WaterdogPE connection completed the encrypted handshake and created a Nukkit player session.
- Movement, attack or interaction, and an inventory transaction were confirmed in game through WaterdogPE.

## Releases

GitHub Actions runs the tests and builds the plugin JAR on pushes and pull requests to `main`. Pushing a `vX.Y.Z` tag triggers a release build; the workflow checks the tag against `build.gradle.kts` and `plugin.yml`, then attaches the built plugin JAR to the GitHub release.
