package souhi.transport.nk.security;

public record SessionKeys(byte[] clientToServer, byte[] serverToClient) {}

