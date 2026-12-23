package com.claude.fetch.client;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Apple Music Web Playback 使用的 Widevine L3 许可证交换。
 *
 * <p>实现参考 MyGo Apple Music（AGPL-3.0）与 Seeridia/ypm-plugin-apple-music
 * 的开源实现：本地仅生成 Widevine challenge 并解析 Apple 返回的许可证内容密钥，
 * 随后交给 FFmpeg 解密 CENC fMP4。</p>
 */
final class AppleWidevineCdm {

    private static final String DEVICE_RESOURCE = "/apple/widevine-device.b64";
    private static final SecureRandom RANDOM = new SecureRandom();

    private static volatile Device device;

    private AppleWidevineCdm() {
    }

    record Challenge(byte[] bytes, byte[] request, byte[] kid, RsaKey key) {
    }

    private record Device(RsaKey key, byte[] clientId) {
    }

    record RsaKey(
            BigInteger modulus,
            BigInteger publicExponent,
            BigInteger privateExponent,
            BigInteger primeP,
            BigInteger primeQ,
            BigInteger exponentP,
            BigInteger exponentQ,
            BigInteger coefficientQ,
            int byteSize
    ) {
    }

    static Challenge challenge(byte[] kid) throws IOException {
        if (kid == null || kid.length == 0) {
            throw new IOException("Apple Widevine KID 为空");
        }
        Device dev = loadDevice();
        byte[] keyId = kid.length > 16
                ? Arrays.copyOfRange(kid, kid.length - 16, kid.length)
                : kid;
        long nowMillis = System.currentTimeMillis();
        long nowSeconds = nowMillis / 1_000L;

        byte[] psshData = protobufEncode(List.of(
                new ProtobufField(2, keyId)));
        byte[] requestId = concat(
                randomBytes(4), new byte[4], uint64LittleEndian(nowMillis));
        byte[] widevinePssh = protobufEncode(List.of(
                new ProtobufField(1, psshData),
                new ProtobufField(2, 1L),
                new ProtobufField(3, hex(requestId).toUpperCase()
                        .getBytes(StandardCharsets.UTF_8))));
        byte[] contentId = protobufEncode(List.of(
                new ProtobufField(1, widevinePssh)));
        long nonce = Integer.toUnsignedLong(RANDOM.nextInt());
        byte[] request = protobufEncode(List.of(
                new ProtobufField(1, dev.clientId()),
                new ProtobufField(2, contentId),
                new ProtobufField(3, 1L),
                new ProtobufField(4, nowSeconds),
                new ProtobufField(6, 21L),
                new ProtobufField(7, nonce)));
        byte[] signed = protobufEncode(List.of(
                new ProtobufField(1, 1L),
                new ProtobufField(2, request),
                new ProtobufField(3, rsaPssSign(dev.key(), request))));
        return new Challenge(signed, request, kid, dev.key());
    }

    static byte[] contentKey(Challenge challenge, byte[] license, byte[] kid) throws IOException {
        if (challenge == null || license == null || license.length == 0) {
            throw new IOException("Apple Widevine 许可证为空");
        }
        Map<Integer, List<Object>> outer = protobufDecode(license);
        if (firstNumber(outer, 1) != 2) {
            throw new IOException("Apple Widevine 许可证类型错误");
        }
        byte[] body = firstBytes(outer, 2);
        byte[] encryptedSessionKey = firstBytes(outer, 4);
        if (body == null || encryptedSessionKey == null) {
            throw new IOException("Apple Widevine 许可证缺少密钥数据");
        }
        byte[] sessionKey = rsaOaepDecrypt(challenge.key(), encryptedSessionKey);
        byte[] encryptionKey = aesCmac(sessionKey, concat(
                new byte[]{1},
                "ENCRYPTION".getBytes(StandardCharsets.UTF_8),
                new byte[]{0},
                challenge.request(),
                new byte[]{0, 0, 0, (byte) 128}));

        byte[] expectedKid = kid != null && kid.length > 16
                ? Arrays.copyOfRange(kid, kid.length - 16, kid.length)
                : kid;
        byte[] fallback = null;
        for (Object rawKey : values(body, 3)) {
            if (!(rawKey instanceof byte[] keyMessage)) {
                continue;
            }
            Map<Integer, List<Object>> keyFields = protobufDecode(keyMessage);
            if (firstNumber(keyFields, 4) != 2) {
                continue;
            }
            byte[] keyIv = firstBytes(keyFields, 2);
            byte[] encryptedKey = firstBytes(keyFields, 3);
            if (keyIv == null || encryptedKey == null) {
                continue;
            }
            byte[] key = aesCbcDecrypt(encryptionKey, keyIv, encryptedKey);
            if (key.length != 16) {
                continue;
            }
            byte[] licenseKid = firstBytes(keyFields, 1);
            if (expectedKid != null && licenseKid != null
                    && Arrays.equals(expectedKid, licenseKid)) {
                return key;
            }
            if (fallback == null) {
                fallback = key;
            }
        }
        if (fallback == null) {
            throw new IOException("Apple Widevine 许可证未返回内容密钥");
        }
        return fallback;
    }

    private static Device loadDevice() throws IOException {
        Device cached = device;
        if (cached != null) {
            return cached;
        }
        synchronized (AppleWidevineCdm.class) {
            if (device != null) {
                return device;
            }
            byte[] raw;
            try (InputStream in = AppleWidevineCdm.class.getResourceAsStream(DEVICE_RESOURCE)) {
                if (in == null) {
                    throw new IOException("缺少 Apple Widevine 设备资源");
                }
                raw = Base64.getMimeDecoder().decode(in.readAllBytes());
            }
            if (raw.length < 12 || raw[0] != 'W' || raw[1] != 'V'
                    || raw[2] != 'D' || raw[3] != 2) {
                throw new IOException("Apple Widevine 设备资源格式错误");
            }
            int at = 7;
            int keyLength = readU16(raw, at);
            at += 2;
            if (at + keyLength > raw.length) {
                throw new IOException("Apple Widevine RSA 密钥长度错误");
            }
            RsaKey key = parseRsaKey(Arrays.copyOfRange(raw, at, at + keyLength));
            at += keyLength;
            int clientIdLength = readU16(raw, at);
            at += 2;
            if (at + clientIdLength > raw.length) {
                throw new IOException("Apple Widevine clientId 长度错误");
            }
            byte[] clientId = Arrays.copyOfRange(raw, at, at + clientIdLength);
            device = new Device(key, clientId);
            return device;
        }
    }

    private static RsaKey parseRsaKey(byte[] der) throws IOException {
        DerReader reader = new DerReader(der);
        reader.expect(0x30);
        reader.readLength();
        List<BigInteger> ints = new ArrayList<>(9);
        while (ints.size() < 9 && reader.remaining() > 0) {
            reader.expect(0x02);
            int length = reader.readLength();
            ints.add(new BigInteger(1, reader.readBytes(length)));
        }
        if (ints.size() < 9) {
            throw new IOException("Apple Widevine RSA 私钥不完整");
        }
        BigInteger modulus = ints.get(1);
        return new RsaKey(
                modulus,
                ints.get(2),
                ints.get(3),
                ints.get(4),
                ints.get(5),
                ints.get(6),
                ints.get(7),
                ints.get(8),
                (modulus.bitLength() + 7) / 8);
    }

    static byte[] rsaPssSign(RsaKey key, byte[] message) throws IOException {
        int emBits = key.modulus().bitLength() - 1;
        int emLength = (emBits + 7) / 8;
        byte[] salt = randomBytes(20);
        byte[] messageHash = sha1(message);
        byte[] h = sha1(concat(new byte[8], messageHash, salt));
        byte[] db = new byte[emLength - 21];
        db[db.length - 21] = 1;
        System.arraycopy(salt, 0, db, db.length - 20, 20);
        byte[] mask = mgf1(h, db.length);
        for (int i = 0; i < db.length; i++) {
            db[i] ^= mask[i];
        }
        db[0] &= (byte) (0xFF >>> (8 * emLength - emBits));
        byte[] encodedMessage = concat(db, h, new byte[]{(byte) 0xBC});
        BigInteger signature = new BigInteger(1, encodedMessage).modPow(
                key.privateExponent(), key.modulus());
        return toFixedBytes(signature, key.byteSize());
    }

    static byte[] rsaOaepDecrypt(RsaKey key, byte[] cipher) throws IOException {
        byte[] em = toFixedBytes(
                new BigInteger(1, cipher).modPow(key.privateExponent(), key.modulus()),
                key.byteSize());
        if (em.length < 42) {
            throw new IOException("Apple Widevine OAEP 数据过短");
        }
        byte[] maskedSeed = Arrays.copyOfRange(em, 1, 21);
        byte[] maskedDb = Arrays.copyOfRange(em, 21, em.length);
        byte[] seedMask = mgf1(maskedDb, 20);
        byte[] seed = xor(maskedSeed, seedMask);
        byte[] dbMask = mgf1(seed, maskedDb.length);
        byte[] db = xor(maskedDb, dbMask);
        int index = 20;
        while (index < db.length && db[index] == 0) {
            index++;
        }
        if (em[0] != 0 || index >= db.length || db[index] != 1) {
            throw new IOException("Apple Widevine OAEP 解密失败");
        }
        return Arrays.copyOfRange(db, index + 1, db.length);
    }

    private static byte[] mgf1(byte[] seed, int length) throws IOException {
        byte[] out = new byte[length];
        MessageDigest digest = sha1Digest();
        int at = 0;
        for (int counter = 0; at < length; counter++) {
            digest.reset();
            digest.update(seed);
            digest.update(new byte[]{
                    (byte) (counter >>> 24),
                    (byte) (counter >>> 16),
                    (byte) (counter >>> 8),
                    (byte) counter
            });
            byte[] block = digest.digest();
            int copy = Math.min(block.length, length - at);
            System.arraycopy(block, 0, out, at, copy);
            at += copy;
        }
        return out;
    }

    static byte[] aesCmac(byte[] key, byte[] message) throws IOException {
        if (key == null || (key.length != 16 && key.length != 24 && key.length != 32)) {
            throw new IOException("AES-CMAC 密钥长度错误");
        }
        byte[] zero = new byte[16];
        byte[] l = aesEcbEncrypt(key, zero);
        byte[] k1 = shiftLeft(l);
        byte[] k2 = shiftLeft(k1);
        int blocks = Math.max(1, (message.length + 15) / 16);
        boolean complete = message.length > 0 && message.length % 16 == 0;
        byte[] last = new byte[16];
        int lastOffset = (blocks - 1) * 16;
        if (complete) {
            System.arraycopy(message, lastOffset, last, 0, 16);
            xorInPlace(last, k1);
        } else {
            int remaining = message.length - lastOffset;
            if (remaining > 0) {
                System.arraycopy(message, lastOffset, last, 0, remaining);
            }
            last[remaining] = (byte) 0x80;
            xorInPlace(last, k2);
        }
        byte[] x = new byte[16];
        for (int block = 0; block < blocks - 1; block++) {
            xorInPlace(x, Arrays.copyOfRange(message, block * 16, block * 16 + 16));
            x = aesEcbEncrypt(key, x);
        }
        xorInPlace(x, last);
        return aesEcbEncrypt(key, x);
    }

    private static byte[] shiftLeft(byte[] input) {
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            out[i] = (byte) ((input[i] << 1) | (i < 15 ? (input[i + 1] & 0xFF) >>> 7 : 0));
        }
        if ((input[0] & 0x80) != 0) {
            out[15] ^= (byte) 0x87;
        }
        return out;
    }

    private static byte[] aesEcbEncrypt(byte[] key, byte[] input) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            return cipher.doFinal(input);
        } catch (Exception e) {
            throw new IOException("AES 加密失败", e);
        }
    }

    private static byte[] aesCbcDecrypt(byte[] key, byte[] iv, byte[] ciphertext) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(iv));
            byte[] plain = cipher.doFinal(ciphertext);
            if (plain.length == 0) {
                return plain;
            }
            int padding = plain[plain.length - 1] & 0xFF;
            if (padding < 1 || padding > 16 || padding > plain.length) {
                return plain;
            }
            for (int i = plain.length - padding; i < plain.length; i++) {
                if ((plain[i] & 0xFF) != padding) {
                    return plain;
                }
            }
            return Arrays.copyOf(plain, plain.length - padding);
        } catch (Exception e) {
            throw new IOException("AES-CBC 解密失败", e);
        }
    }

    private static byte[] sha1(byte[] data) throws IOException {
        try {
            return sha1Digest().digest(data);
        } catch (Exception e) {
            throw new IOException("SHA-1 计算失败", e);
        }
    }

    private static MessageDigest sha1Digest() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (Exception e) {
            throw new IOException("SHA-1 不可用", e);
        }
    }

    private static byte[] randomBytes(int length) {
        byte[] out = new byte[length];
        RANDOM.nextBytes(out);
        return out;
    }

    private static byte[] uint64LittleEndian(long value) {
        byte[] out = new byte[8];
        long current = value;
        for (int i = 0; i < 8; i++) {
            out[i] = (byte) current;
            current >>>= 8;
        }
        return out;
    }

    private static byte[] toFixedBytes(BigInteger value, int length) throws IOException {
        byte[] raw = value.toByteArray();
        if (raw.length == length) {
            return raw;
        }
        if (raw.length > length && raw[0] == 0 && raw.length - 1 == length) {
            return Arrays.copyOfRange(raw, 1, raw.length);
        }
        if (raw.length > length) {
            throw new IOException("整数超过目标字节长度");
        }
        byte[] out = new byte[length];
        System.arraycopy(raw, 0, out, length - raw.length, raw.length);
        return out;
    }

    private static int readU16(byte[] raw, int offset) throws IOException {
        if (offset < 0 || offset + 2 > raw.length) {
            throw new IOException("设备资源截断");
        }
        return ((raw[offset] & 0xFF) << 8) | (raw[offset + 1] & 0xFF);
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            out.append(String.format("%02x", value));
        }
        return out.toString();
    }

    private static byte[] xor(byte[] left, byte[] right) {
        byte[] out = new byte[left.length];
        for (int i = 0; i < left.length; i++) {
            out[i] = (byte) (left[i] ^ right[i]);
        }
        return out;
    }

    private static void xorInPlace(byte[] target, byte[] value) {
        for (int i = 0; i < target.length; i++) {
            target[i] ^= value[i];
        }
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] out = new byte[length];
        int at = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, at, part.length);
            at += part.length;
        }
        return out;
    }

    private record ProtobufField(int number, byte[] bytes, Long numberValue) {
        ProtobufField(int number, byte[] bytes) {
            this(number, bytes, null);
        }

        ProtobufField(int number, long value) {
            this(number, null, value);
        }
    }

    private static byte[] protobufEncode(List<ProtobufField> fields) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (ProtobufField field : fields) {
            if (field.bytes() != null) {
                writeVarint(out, ((long) field.number() << 3) | 2L);
                writeVarint(out, field.bytes().length);
                out.writeBytes(field.bytes());
            } else if (field.numberValue() != null) {
                writeVarint(out, ((long) field.number() << 3));
                writeVarint(out, field.numberValue());
            }
        }
        return out.toByteArray();
    }

    private static Map<Integer, List<Object>> protobufDecode(byte[] data) throws IOException {
        Map<Integer, List<Object>> fields = new LinkedHashMap<>();
        int at = 0;
        while (at < data.length) {
            Varint tag = readVarint(data, at);
            at = tag.nextOffset();
            int wireType = (int) (tag.value() & 7);
            int field = (int) (tag.value() >>> 3);
            Object value;
            switch (wireType) {
                case 0 -> {
                    Varint read = readVarint(data, at);
                    value = read.value();
                    at = read.nextOffset();
                }
                case 1 -> {
                    if (at + 8 > data.length) {
                        throw new IOException("protobuf fixed64 截断");
                    }
                    value = Arrays.copyOfRange(data, at, at + 8);
                    at += 8;
                }
                case 2 -> {
                    Varint read = readVarint(data, at);
                    at = read.nextOffset();
                    long length = read.value();
                    if (length < 0 || length > data.length - at) {
                        throw new IOException("protobuf length-delimited 截断");
                    }
                    int size = (int) length;
                    value = Arrays.copyOfRange(data, at, at + size);
                    at += size;
                }
                case 5 -> {
                    if (at + 4 > data.length) {
                        throw new IOException("protobuf fixed32 截断");
                    }
                    value = Arrays.copyOfRange(data, at, at + 4);
                    at += 4;
                }
                default -> throw new IOException("protobuf wire type 不支持: " + wireType);
            }
            fields.computeIfAbsent(field, ignored -> new ArrayList<>()).add(value);
        }
        return fields;
    }

    private record Varint(long value, int nextOffset) {
    }

    private static Varint readVarint(byte[] data, int offset) throws IOException {
        long result = 0;
        int shift = 0;
        int at = offset;
        while (at < data.length && shift < 64) {
            int value = data[at++] & 0xFF;
            result |= (long) (value & 0x7F) << shift;
            if ((value & 0x80) == 0) {
                return new Varint(result, at);
            }
            shift += 7;
        }
        throw new IOException("protobuf varint 非法");
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long current = value;
        do {
            int next = (int) (current & 0x7F);
            current >>>= 7;
            if (current != 0) {
                next |= 0x80;
            }
            out.write(next);
        } while (current != 0);
    }

    private static long firstNumber(Map<Integer, List<Object>> fields, int field) {
        List<Object> values = fields.get(field);
        if (values == null || values.isEmpty() || !(values.get(0) instanceof Long value)) {
            return 0;
        }
        return value;
    }

    private static byte[] firstBytes(Map<Integer, List<Object>> fields, int field) {
        List<Object> values = fields.get(field);
        if (values == null || values.isEmpty() || !(values.get(0) instanceof byte[] value)) {
            return null;
        }
        return value;
    }

    private static List<Object> values(byte[] message, int field) throws IOException {
        List<Object> result = protobufDecode(message).get(field);
        return result == null ? List.of() : result;
    }

    private static final class DerReader {
        private final byte[] data;
        private int at;

        private DerReader(byte[] data) {
            this.data = data;
        }

        private int remaining() {
            return data.length - at;
        }

        private void expect(int expected) throws IOException {
            if (at >= data.length || (data[at] & 0xFF) != expected) {
                throw new IOException("DER 标签错误");
            }
            at++;
        }

        private int readLength() throws IOException {
            if (at >= data.length) {
                throw new IOException("DER 长度截断");
            }
            int length = data[at++] & 0xFF;
            if ((length & 0x80) == 0) {
                return length;
            }
            int count = length & 0x7F;
            if (count <= 0 || count > 4 || at + count > data.length) {
                throw new IOException("DER 长度非法");
            }
            int value = 0;
            for (int i = 0; i < count; i++) {
                value = (value << 8) | (data[at++] & 0xFF);
            }
            return value;
        }

        private byte[] readBytes(int length) throws IOException {
            if (length < 0 || at + length > data.length) {
                throw new IOException("DER 内容截断");
            }
            byte[] out = Arrays.copyOfRange(data, at, at + length);
            at += length;
            return out;
        }
    }
}
