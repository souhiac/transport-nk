package souhi.transport.nk;

import cn.nukkit.network.protocol.LoginPacket;
import cn.nukkit.utils.BinaryStream;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.Inflater;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;

/** Builds the self-signed Nukkit login the proxy-authenticated player is admitted with. */
final class ForwardedLoginFactory {
    private static final int MAX_CLIENT_DATA_BYTES = 2 * 1024 * 1024;
    /** Bedrock AuthenticationType ordinal for SELF_SIGNED. */
    private static final int AUTH_TYPE_SELF_SIGNED = 2;

    private ForwardedLoginFactory() {}

    static LoginPacket create(souhi.transport.nk.protocol.LoginPacket forwarded) {
        BinaryStream raw = new BinaryStream();
        raw.putInt(forwarded.getProtocol());
        raw.putByteArray(createLoginBody(forwarded));
        LoginPacket login = new LoginPacket();
        login.setBuffer(raw.getBuffer(), 0);
        login.decode();
        return login;
    }

    /** Layout read by ClientChainData: LE-int + auth JSON, LE-int + client JWT. */
    static byte[] createLoginBody(souhi.transport.nk.protocol.LoginPacket forwarded) {
        try {
            Map<String, Object> clientClaims = readClientClaims(forwarded.getCompressedClientData());
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp384r1"));
            KeyPair identityKey = generator.generateKeyPair();
            UUID identity = UUID.nameUUIDFromBytes(("souhi-transport:" + forwarded.getXuid()).getBytes(StandardCharsets.UTF_8));

            JwtClaims identityClaims = new JwtClaims();
            identityClaims.setIssuedAtToNow();
            identityClaims.setNotBeforeMinutesInThePast(1);
            identityClaims.setExpirationTimeMinutesInTheFuture(10);
            identityClaims.setClaim("extraData", Map.of(
                "displayName", forwarded.getUsername(),
                "identity", identity.toString(),
                "XUID", forwarded.getXuid()));
            identityClaims.setClaim("identityPublicKey", Base64.getEncoder().encodeToString(identityKey.getPublic().getEncoded()));

            JwtClaims clientJwtClaims = new JwtClaims();
            clientJwtClaims.setIssuedAtToNow();
            clientJwtClaims.setNotBeforeMinutesInThePast(1);
            clientJwtClaims.setExpirationTimeMinutesInTheFuture(10);
            clientClaims.forEach(clientJwtClaims::setClaim);

            String chain = new com.google.gson.Gson().toJson(Map.of("chain", List.of(sign(identityClaims, identityKey))));
            String authJwt = new com.google.gson.Gson().toJson(Map.of(
                "AuthenticationType", AUTH_TYPE_SELF_SIGNED,
                "Certificate", chain));
            byte[] auth = authJwt.getBytes(StandardCharsets.US_ASCII);
            byte[] client = sign(clientJwtClaims, identityKey).getBytes(StandardCharsets.UTF_8);

            BinaryStream body = new BinaryStream();
            body.putLInt(auth.length);
            body.put(auth);
            body.putLInt(client.length);
            body.put(client);
            return body.getBuffer();
        } catch (Exception exception) {
            throw new IllegalArgumentException("Unable to construct the Nukkit login from trusted proxy metadata", exception);
        }
    }

    private static String sign(JwtClaims claims, KeyPair keyPair) throws Exception {
        JsonWebSignature signature = new JsonWebSignature();
        signature.setPayload(claims.toJson());
        signature.setKey(keyPair.getPrivate());
        signature.setAlgorithmHeaderValue(AlgorithmIdentifiers.ECDSA_USING_P384_CURVE_AND_SHA384);
        return signature.getCompactSerialization();
    }

    static Map<String, Object> readClientClaims(byte[] compressed) throws Exception {
        Inflater inflater = new Inflater(false);
        try {
            inflater.setInput(compressed);
            ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(compressed.length * 2, MAX_CLIENT_DATA_BYTES));
            byte[] buffer = new byte[4096];
            while (!inflater.finished()) {
                int count = inflater.inflate(buffer);
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break;
                    throw new IllegalArgumentException("Invalid compressed client data");
                }
                if (output.size() + count > MAX_CLIENT_DATA_BYTES) throw new IllegalArgumentException("Client data is too large");
                output.write(buffer, 0, count);
            }
            if (!inflater.finished()) throw new IllegalArgumentException("Truncated compressed client data");
            JsonObject json = JsonParser.parseString(output.toString(StandardCharsets.UTF_8)).getAsJsonObject();
            Map<String, Object> claims = new LinkedHashMap<>();
            json.entrySet().forEach(entry -> claims.put(entry.getKey(), toJava(entry.getValue())));
            if (!(claims.get("ClientRandomId") instanceof Long)) throw new IllegalArgumentException("Client data is missing ClientRandomId");
            return claims;
        } finally {
            inflater.end();
        }
    }

    private static Object toJava(JsonElement value) {
        if (value.isJsonNull()) return null;
        if (value.isJsonObject()) {
            Map<String, Object> result = new LinkedHashMap<>();
            value.getAsJsonObject().entrySet().forEach(entry -> result.put(entry.getKey(), toJava(entry.getValue())));
            return result;
        }
        if (value.isJsonArray()) {
            List<Object> result = new ArrayList<>();
            value.getAsJsonArray().forEach(element -> result.add(toJava(element)));
            return result;
        }
        var primitive = value.getAsJsonPrimitive();
        if (primitive.isBoolean()) return primitive.getAsBoolean();
        if (primitive.isNumber()) {
            BigDecimal number = primitive.getAsBigDecimal();
            try { return number.longValueExact(); }
            catch (ArithmeticException ignored) { return number.doubleValue(); }
        }
        return primitive.getAsString();
    }
}
