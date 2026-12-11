package com.claude.fetch.client;

import com.github.luben.zstd.ZstdInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.SecureRandom;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

/** neapi 配置解码、请求封装与响应解密。 */
final class NeteaseNeapiCodec {

    private static final byte[] CONFIG_PUBLIC_KEY = hex(
            "3048024100e4e79c1cb27a9fab7d2c740e99e923ec51c009169ec3a380c60404"
                    + "e01b060f0160cdc631d9fb7fe53b228a5ff11bee42b965d28c6c2036193f4ccd"
                    + "c7ed853d110203010001");
    private static final long[] CODE_XOR = {
            0x94b4f825L, 0x977c6795L, 0x327de32bL, 0x16da5ba1L,
            0xcf55a2ebL, 0x080bb445L, 0x021af055L, 0xfc56b8bdL
    };
    private static final byte[] STR_XOR = hex("aefda2d1832b518a7741c325fb2687f0");
    private static final byte[] CHUNK_SIGNATURE = {'\u007f', 'E', 'L', 'F'};
    private static final byte[] NEAPI_MAGIC = {'C', 'S', 'J', 'M'};
    private static final int DIRECTION_ENCRYPT = 251;
    private static final int DIRECTION_DECRYPT = 503;
    private static final int KEY_LEN = 32;
    private static final int NONCE_LEN = 12;
    private static final int AD_LEN = 16;
    private static final int TAG_LEN = 16;
    private static final int HEADER_LEN = 4 + 2 + 2 + NONCE_LEN + 1 + AD_LEN + 4;
    private static final int T_NUMFLT = 3;
    private static final int T_NUMINT = 19;
    private static final int OP_LOADK = 1;
    private static final int OP_GETUPVAL = 5;
    private static final int OP_EQ = 31;
    private static final Pattern BASE64_BLOB = Pattern.compile("^[A-Za-z0-9+/]{64,}={0,2}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private NeteaseNeapiCodec() {
    }

    static NeteaseNeapiConfig decodeConfig(byte[] raw, long circleTime, long fetchedAt)
            throws IOException {
        try {
            byte[] key = rsaPublicDecrypt(slice(raw, 0, 64));
            int size = ByteBuffer.wrap(raw, 0, raw.length).order(ByteOrder.LITTLE_ENDIAN)
                    .getInt(64);
            byte[] payload = rc4(key, raw, 68, size);
            byte[] ecfg = zstdDecompress(payload);
            int version = ((ecfg[4] & 0xff) << 8) | (ecfg[5] & 0xff);
            Proto script = loadChunk(slice(ecfg, 6, ecfg.length));
            KeyOffsets offsets = extractKeyOffsets(script);
            byte[] keyBlob = extractKeyBlob(script);
            byte[] encryptKey = slice(keyBlob, offsets.encrypt(), offsets.encrypt() + KEY_LEN);
            byte[] decryptKey = slice(keyBlob, offsets.decrypt(), offsets.decrypt() + KEY_LEN);
            return new NeteaseNeapiConfig(version, keyBlob, encryptKey, decryptKey,
                    circleTime, fetchedAt);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("neapi 配置解码失败", e);
        }
    }

    static String encryptRequest(String body, NeteaseNeapiConfig config) throws IOException {
        try {
            byte[] compressed = zstdCompress(body.getBytes(StandardCharsets.UTF_8));
            byte[] nonce = randomBytes(NONCE_LEN);
            byte[] associatedData = randomBytes(AD_LEN);
            Cipher cipher = Cipher.getInstance("ChaCha20-Poly1305");
            cipher.init(Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(config.encryptKey(), "ChaCha20"),
                    new IvParameterSpec(nonce));
            cipher.updateAAD(associatedData);
            byte[] sealed = cipher.doFinal(compressed);
            ByteBuffer output = ByteBuffer.allocate(HEADER_LEN + sealed.length)
                    .order(ByteOrder.LITTLE_ENDIAN);
            output.put(NEAPI_MAGIC);
            output.put((byte) (config.version() >> 8));
            output.put((byte) config.version());
            output.putShort((short) nonce.length);
            output.put(nonce);
            output.put((byte) associatedData.length);
            output.put(associatedData);
            output.putInt(sealed.length);
            output.put(sealed);
            return Base64.getEncoder().encodeToString(output.array());
        } catch (Exception e) {
            throw new IOException("neapi 请求加密失败", e);
        }
    }

    static String decryptResponse(String body, NeteaseNeapiConfig config) throws IOException {
        try {
            byte[] raw = Base64.getDecoder().decode(body.trim());
            ByteBuffer input = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            int nonceLen = input.getShort(6) & 0xffff;
            byte[] nonce = slice(raw, 8, 8 + nonceLen);
            int adLen = raw[8 + nonceLen] & 0xff;
            byte[] associatedData = slice(raw, 9 + nonceLen, 9 + nonceLen + adLen);
            int offset = 9 + nonceLen + adLen;
            int sealedLen = input.getInt(offset);
            byte[] sealed = slice(raw, offset + 4, offset + 4 + sealedLen);
            Cipher cipher = Cipher.getInstance("ChaCha20-Poly1305");
            cipher.init(Cipher.DECRYPT_MODE,
                    new SecretKeySpec(config.decryptKey(), "ChaCha20"),
                    new IvParameterSpec(nonce));
            cipher.updateAAD(associatedData);
            byte[] compressed = cipher.doFinal(sealed);
            return new String(zstdDecompress(compressed), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IOException("neapi 响应解密失败", e);
        }
    }

    private static byte[] rsaPublicDecrypt(byte[] encrypted) throws Exception {
        ByteBuffer der = ByteBuffer.wrap(CONFIG_PUBLIC_KEY);
        expect(der, 0x30);
        readLength(der);
        expect(der, 0x02);
        int modulusLength = readLength(der);
        byte[] modulus = new byte[modulusLength];
        der.get(modulus);
        expect(der, 0x02);
        int exponentLength = readLength(der);
        byte[] exponent = new byte[exponentLength];
        der.get(exponent);
        var publicKey = KeyFactory.getInstance("RSA").generatePublic(
                new RSAPublicKeySpec(new BigInteger(1, modulus), new BigInteger(1, exponent)));
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.DECRYPT_MODE, publicKey);
        return cipher.doFinal(encrypted);
    }

    private static void expect(ByteBuffer buffer, int expected) throws IOException {
        if ((buffer.get() & 0xff) != expected) {
            throw new IOException("neapi DER 结构非法");
        }
    }

    private static int readLength(ByteBuffer buffer) throws IOException {
        int first = buffer.get() & 0xff;
        if ((first & 0x80) == 0) {
            return first;
        }
        int count = first & 0x7f;
        if (count <= 0 || count > 4) {
            throw new IOException("neapi DER 长度非法");
        }
        int value = 0;
        for (int i = 0; i < count; i++) {
            value = (value << 8) | (buffer.get() & 0xff);
        }
        return value;
    }

    private static byte[] rc4(byte[] key, byte[] data, int offset, int length) {
        int[] state = new int[256];
        for (int i = 0; i < 256; i++) state[i] = i;
        int j = 0;
        for (int i = 0; i < 256; i++) {
            j = (j + state[i] + (key[i % key.length] & 0xff)) & 0xff;
            int temp = state[i];
            state[i] = state[j];
            state[j] = temp;
        }
        byte[] out = new byte[length];
        int i = 0;
        j = 0;
        for (int n = 0; n < length; n++) {
            i = (i + 1) & 0xff;
            j = (j + state[i]) & 0xff;
            int temp = state[i];
            state[i] = state[j];
            state[j] = temp;
            out[n] = (byte) (data[offset + n] ^ state[(state[i] + state[j]) & 0xff]);
        }
        return out;
    }

    private static Proto loadChunk(byte[] chunk) throws IOException {
        for (int i = 0; i < CHUNK_SIGNATURE.length; i++) {
            if (chunk[i] != CHUNK_SIGNATURE[i]) throw new IOException("neapi config is not a chunk");
        }
        Reader reader = new Reader(chunk, 33);
        reader.u8();
        return loadProto(reader);
    }

    private static Proto loadProto(Reader reader) {
        Proto proto = new Proto();
        proto.source = reader.string();
        proto.linedefined = reader.u32();
        proto.lastlinedefined = reader.u32();
        proto.numparams = reader.u8();
        proto.isvararg = reader.u8();
        proto.maxstack = reader.u8();
        long codeCount = reader.u32();
        proto.code = new long[(int) codeCount];
        for (int i = 0; i < codeCount; i++) proto.code[i] = reader.u32() ^ CODE_XOR[i & 7];
        long constCount = reader.u32();
        proto.consts = new Object[(int) constCount];
        for (int i = 0; i < constCount; i++) {
            int tag = reader.u8();
            if (tag == 0) {
                proto.consts[i] = null;
            } else if (tag == 1) {
                reader.u8();
                proto.consts[i] = null;
            } else if (tag == T_NUMFLT) {
                reader.f64();
                proto.consts[i] = null;
            } else if (tag == T_NUMINT) {
                proto.consts[i] = reader.i64();
            } else {
                proto.consts[i] = reader.string();
            }
        }
        long upvalCount = reader.u32();
        proto.upvals = new int[(int) upvalCount][];
        for (int i = 0; i < upvalCount; i++) proto.upvals[i] = new int[]{reader.u8(), reader.u8()};
        long protoCount = reader.u32();
        proto.protos = new Proto[(int) protoCount];
        for (int i = 0; i < protoCount; i++) proto.protos[i] = loadProto(reader);
        long lineCount = reader.u32();
        reader.skip(4L * lineCount);
        long localCount = reader.u32();
        for (int i = 0; i < localCount; i++) {
            reader.string();
            reader.u32();
            reader.u32();
        }
        long upnameCount = reader.u32();
        for (int i = 0; i < upnameCount; i++) reader.string();
        return proto;
    }

    private static KeyOffsets extractKeyOffsets(Proto script) throws IOException {
        Proto createCtx = script.protos[0];
        java.util.Map<Integer, Object> registers = new java.util.HashMap<>();
        for (long instruction : script.code) {
            if (op(instruction) == OP_LOADK) registers.put(argA(instruction), script.consts[argBx(instruction)]);
        }
        Integer pending = null;
        int encryptOffset = -1;
        int decryptOffset = -1;
        for (long instruction : createCtx.code) {
            int code = op(instruction);
            if (code == OP_EQ) {
                int c = argC(instruction);
                if ((c & 0x100) != 0 && (c & 0xff) < createCtx.consts.length) {
                    Object value = createCtx.consts[c & 0xff];
                    pending = value instanceof Long number ? number.intValue() : null;
                }
            } else if (code == OP_GETUPVAL && pending != null) {
                int upIndex = argB(instruction);
                if (upIndex < createCtx.upvals.length) {
                    int[] up = createCtx.upvals[upIndex];
                    Object value = up[0] == 1 ? registers.get(up[1]) : null;
                    if (value instanceof Long number) {
                        if (pending == DIRECTION_ENCRYPT) encryptOffset = number.intValue();
                        if (pending == DIRECTION_DECRYPT) decryptOffset = number.intValue();
                        pending = null;
                    }
                }
            }
        }
        if (encryptOffset < 0 || decryptOffset < 0) {
            throw new IOException("neapi config script has an unexpected direction table");
        }
        return new KeyOffsets(encryptOffset, decryptOffset);
    }

    private static byte[] extractKeyBlob(Proto script) throws IOException {
        String longest = null;
        for (Object value : script.consts) {
            if (value instanceof String text && BASE64_BLOB.matcher(text).matches()
                    && (longest == null || text.length() > longest.length())) {
                longest = text;
            }
        }
        if (longest == null) throw new IOException("neapi key blob missing");
        return Base64.getDecoder().decode(longest);
    }

    private static int op(long instruction) {
        return (int) (instruction & 0x3f);
    }

    private static int argA(long instruction) {
        return (int) ((instruction >>> 6) & 0xff);
    }

    private static int argB(long instruction) {
        return (int) ((instruction >>> 23) & 0x1ff);
    }

    private static int argC(long instruction) {
        return (int) ((instruction >>> 14) & 0x1ff);
    }

    private static int argBx(long instruction) {
        return (int) ((instruction >>> 14) & 0x3ffff);
    }

    private static byte[] zstdCompress(byte[] input) throws IOException {
        return com.github.luben.zstd.Zstd.compress(input);
    }

    private static byte[] zstdDecompress(byte[] input) throws IOException {
        try (ZstdInputStream stream = new ZstdInputStream(new ByteArrayInputStream(input))) {
            // 网易云配置帧不携带 content size，必须按连续流读取到输入结束。
            stream.setContinuous(true);
            return stream.readAllBytes();
        }
    }

    private static byte[] randomBytes(int count) {
        byte[] bytes = new byte[count];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static byte[] hex(String value) {
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return bytes;
    }

    private static byte[] slice(byte[] source, int start, int end) {
        int safeStart = Math.max(0, Math.min(start, source.length));
        int safeEnd = Math.max(safeStart, Math.min(end, source.length));
        byte[] result = new byte[safeEnd - safeStart];
        System.arraycopy(source, safeStart, result, 0, result.length);
        return result;
    }

    private record KeyOffsets(int encrypt, int decrypt) {
    }

    private static final class Proto {
        String source;
        long linedefined;
        long lastlinedefined;
        int numparams;
        int isvararg;
        int maxstack;
        long[] code = new long[0];
        Object[] consts = new Object[0];
        int[][] upvals = new int[0][];
        Proto[] protos = new Proto[0];
    }

    private static final class Reader {
        private final byte[] data;
        private int position;

        Reader(byte[] data, int position) {
            this.data = data;
            this.position = position;
        }

        int u8() {
            return data[position++] & 0xff;
        }

        long u32() {
            long value = Integer.toUnsignedLong(ByteBuffer.wrap(data, position, 4)
                    .order(ByteOrder.LITTLE_ENDIAN).getInt());
            position += 4;
            return value;
        }

        long i64() {
            long value = ByteBuffer.wrap(data, position, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            position += 8;
            return value;
        }

        double f64() {
            double value = ByteBuffer.wrap(data, position, 8).order(ByteOrder.LITTLE_ENDIAN).getDouble();
            position += 8;
            return value;
        }

        String string() {
            int size = u8();
            if (size == 0) return null;
            if (size == 0xff) size = (int) u32();
            int bodyLength = size - 1;
            byte[] body = new byte[bodyLength];
            System.arraycopy(data, position, body, 0, bodyLength);
            position += bodyLength;
            for (int i = 0; i < body.length; i++) body[i] ^= STR_XOR[i & 0x0f];
            return new String(body, StandardCharsets.UTF_8);
        }

        void skip(long count) {
            position += (int) count;
        }
    }
}
