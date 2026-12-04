package souhi.transport.nk.protocol;

import io.netty.buffer.ByteBuf;

/** Unsigned 32-bit VarInt, replacing the Cloudburst protocol helper that Nukkit does not ship. */
final class VarInts {
  private VarInts() {}

  static void writeUnsignedInt(ByteBuf out, int value) {
    while ((value & ~0x7F) != 0) {
      out.writeByte((value & 0x7F) | 0x80);
      value >>>= 7;
    }
    out.writeByte(value);
  }

  static int readUnsignedInt(ByteBuf in) {
    int result = 0;
    for (int shift = 0; shift < 35; shift += 7) {
      byte next = in.readByte();
      result |= (next & 0x7F) << shift;
      if ((next & 0x80) == 0) {
        return result;
      }
    }
    throw new IllegalArgumentException("VarInt is too big");
  }
}
