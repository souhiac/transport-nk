package souhi.transport.nk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.EncoderException;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayOutputStream;
import java.util.zip.DeflaterOutputStream;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import cn.nukkit.utils.BinaryStream;
import org.jose4j.jws.JsonWebSignature;
import org.junit.jupiter.api.Test;
import souhi.transport.nk.codec.ProxyPacketCodec;
import souhi.transport.nk.protocol.ForwardPacket;
import souhi.transport.nk.protocol.HandshakePacket;
import souhi.transport.nk.protocol.HandshakeResponsePacket;
import souhi.transport.nk.security.EncryptionContext;
import souhi.transport.nk.security.TransportHandshake;

class TransportProtocolTest {
    // Test-only value, not a deployment secret.
    private static final String SECRET = "unit-test-secret";

    private static EncryptionContext[] handshake(String clientSecret, String serverSecret) {
        EncryptionContext client = new EncryptionContext(new TransportHandshake(clientSecret));
        EncryptionContext server = new EncryptionContext(new TransportHandshake(serverSecret));
        HandshakeResponsePacket response = server.acceptClientHandshake(client.createClientHandshake());
        client.acceptServerResponse(response);
        return new EncryptionContext[] {client, server};
    }

    @Test
    void handshakeDerivesMatchingDirectionalCiphers() {
        EncryptionContext[] pair = handshake(SECRET, SECRET);
        byte[] up = "client->server".getBytes(StandardCharsets.UTF_8);
        byte[] down = "server->client".getBytes(StandardCharsets.UTF_8);

        assertArrayEquals(up, pair[1].decrypt(Unpooled.wrappedBuffer(pair[0].encrypt(up))));
        assertArrayEquals(down, pair[0].decrypt(Unpooled.wrappedBuffer(pair[1].encrypt(down))));
    }

    @Test
    void wrongSecretIsRejected() {
        EncryptionContext client = new EncryptionContext(new TransportHandshake("another-secret"));
        EncryptionContext server = new EncryptionContext(new TransportHandshake(SECRET));
        HandshakePacket request = client.createClientHandshake();
        assertThrows(IllegalArgumentException.class, () -> server.acceptClientHandshake(request));
    }

    @Test
    void reflectedAndReplayedFramesAreRejected() {
        EncryptionContext[] pair = handshake(SECRET, SECRET);
        byte[] frame = pair[0].encrypt(new byte[] {1, 2, 3});

        // A client frame fed back to the client fails the direction check.
        assertThrows(IllegalArgumentException.class, () -> pair[0].decrypt(Unpooled.wrappedBuffer(frame.clone())));
        pair[1].decrypt(Unpooled.wrappedBuffer(frame.clone()));
        // Replaying it on the server fails the sequence check.
        assertThrows(IllegalArgumentException.class, () -> pair[1].decrypt(Unpooled.wrappedBuffer(frame.clone())));
    }

    @Test
    void codecRoundTripsEncryptedForwardAndEnforcesFrameLimit() {
        EncryptionContext[] pair = handshake(SECRET, SECRET);
        EmbeddedChannel client = new EmbeddedChannel(new ProxyPacketCodec(pair[0], 1024));
        EmbeddedChannel server = new EmbeddedChannel(new ProxyPacketCodec(pair[1], 1024));

        byte[] batch = {0x00, 0x11, 0x22};
        assertTrue(client.writeOutbound(new ForwardPacket(Unpooled.wrappedBuffer(batch))));
        ByteBuf wire = client.readOutbound();
        assertTrue(server.writeInbound(wire));

        ForwardPacket received = assertInstanceOf(ForwardPacket.class, server.readInbound());
        byte[] payload = new byte[received.getPayload().readableBytes()];
        received.getPayload().readBytes(payload);
        assertArrayEquals(batch, payload);
        assertTrue(received.release(), "payload must be fully released with the packet");

        assertThrows(EncoderException.class,
            () -> client.writeOutbound(new ForwardPacket(Unpooled.wrappedBuffer(new byte[2048]))));
    }

    @Test
    void forwardedMetadataBuildsNukkitLoginData() throws Exception {
        byte[] clientData;
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DeflaterOutputStream deflater = new DeflaterOutputStream(bytes)) {
            deflater.write("{\"ClientRandomId\":123456789,\"DeviceOS\":1}".getBytes(StandardCharsets.UTF_8));
            deflater.finish();
            clientData = bytes.toByteArray();
        }

        souhi.transport.nk.protocol.LoginPacket forwarded = new souhi.transport.nk.protocol.LoginPacket(
            "127.0.0.1", 19132, 999, "1234567890123456", "TransportTest", clientData);
        cn.nukkit.network.protocol.LoginPacket login = ForwardedLoginFactory.create(forwarded);
        assertTrue(login.getProtocol() == 999);
        BinaryStream body = new BinaryStream(login.getBuffer());
        String authentication = new String(body.get(body.getLInt()), StandardCharsets.US_ASCII);
        JsonObject envelope = JsonParser.parseString(authentication).getAsJsonObject();
        assertTrue(envelope.get("AuthenticationType").getAsInt() == 2);
        String certificate = envelope.get("Certificate").getAsString();
        JsonObject chain = JsonParser.parseString(certificate).getAsJsonObject();
        String identityJwt = chain.getAsJsonArray("chain").get(0).getAsString();
        JsonWebSignature identity = new JsonWebSignature();
        identity.setCompactSerialization(identityJwt);
        assertTrue(identity.getUnverifiedPayload().contains("TransportTest"));

        String clientJwt = new String(body.get(body.getLInt()), StandardCharsets.UTF_8);
        JsonWebSignature client = new JsonWebSignature();
        client.setCompactSerialization(clientJwt);
        assertTrue(client.getUnverifiedPayload().contains("123456789"));
    }
}
