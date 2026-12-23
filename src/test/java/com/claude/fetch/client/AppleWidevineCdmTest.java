package com.claude.fetch.client;

import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppleWidevineCdmTest {

    private static final HexFormat HEX = HexFormat.of();

    @Test
    void aesCmacMatchesRfc4493Vectors() throws Exception {
        byte[] key = HEX.parseHex("2b7e151628aed2a6abf7158809cf4f3c");
        assertEquals("bb1d6929e95937287fa37d129b756746",
                HEX.formatHex(AppleWidevineCdm.aesCmac(key, new byte[0])));
        assertEquals("070a16b46b4d4144f79bdd9dd04a287c",
                HEX.formatHex(AppleWidevineCdm.aesCmac(
                        key, HEX.parseHex("6bc1bee22e409f96e93d7e117393172a"))));
        assertEquals("dfa66747de9ae63030ca32611497c827",
                HEX.formatHex(AppleWidevineCdm.aesCmac(key, HEX.parseHex(
                        "6bc1bee22e409f96e93d7e117393172a"
                                + "ae2d8a571e03ac9c9eb76fac45af8e51"
                                + "30c81c46a35ce411"))));
        assertEquals("51f0bebf7e3b9d92fc49741779363cfe",
                HEX.formatHex(AppleWidevineCdm.aesCmac(key, HEX.parseHex(
                        "6bc1bee22e409f96e93d7e117393172a"
                                + "ae2d8a571e03ac9c9eb76fac45af8e51"
                                + "30c81c46a35ce411e5fbc1191a0a52ef"
                                + "f69f2445df4f9b17ad2b417be66c3710"))));
    }

    @Test
    void challengeUsesBundledWidevineDevice() throws Exception {
        AppleWidevineCdm.Challenge challenge =
                AppleWidevineCdm.challenge(HEX.parseHex("00112233445566778899aabbccddeeff"));
        assertTrue(challenge.bytes().length > 300);
        assertTrue(challenge.request().length > 0);
        assertEquals(16, challenge.kid().length);
    }

    @Test
    void rsaOaepAndPssInteroperateWithJca() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        RSAPrivateCrtKey privateKey = (RSAPrivateCrtKey) pair.getPrivate();
        AppleWidevineCdm.RsaKey key = new AppleWidevineCdm.RsaKey(
                privateKey.getModulus(),
                privateKey.getPublicExponent(),
                privateKey.getPrivateExponent(),
                privateKey.getPrimeP(),
                privateKey.getPrimeQ(),
                privateKey.getPrimeExponentP(),
                privateKey.getPrimeExponentQ(),
                privateKey.getCrtCoefficient(),
                AppleWidevineCdmTest.keySize(privateKey.getModulus()));

        byte[] sessionKey = new byte[32];
        for (int i = 0; i < sessionKey.length; i++) {
            sessionKey[i] = (byte) (i * 7 + 3);
        }
        Cipher oaep = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding");
        oaep.init(Cipher.ENCRYPT_MODE, pair.getPublic());
        byte[] encrypted = oaep.doFinal(sessionKey);
        assertArrayEquals(sessionKey, AppleWidevineCdm.rsaOaepDecrypt(key, encrypted));

        byte[] message = "apple-widevine-pss".getBytes(StandardCharsets.UTF_8);
        byte[] signature = AppleWidevineCdm.rsaPssSign(key, message);
        Signature verifier = Signature.getInstance("RSASSA-PSS");
        verifier.setParameter(new PSSParameterSpec(
                "SHA-1", "MGF1", MGF1ParameterSpec.SHA1, 20, 1));
        verifier.initVerify(pair.getPublic());
        verifier.update(message);
        assertTrue(verifier.verify(signature));
    }

    @Test
    void parsesLicenseAndReturnsContentKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        RSAPrivateCrtKey privateKey = (RSAPrivateCrtKey) pair.getPrivate();
        AppleWidevineCdm.RsaKey rsaKey = new AppleWidevineCdm.RsaKey(
                privateKey.getModulus(),
                privateKey.getPublicExponent(),
                privateKey.getPrivateExponent(),
                privateKey.getPrimeP(),
                privateKey.getPrimeQ(),
                privateKey.getPrimeExponentP(),
                privateKey.getPrimeExponentQ(),
                privateKey.getCrtCoefficient(),
                AppleWidevineCdmTest.keySize(privateKey.getModulus()));

        byte[] kid = HEX.parseHex("00112233445566778899aabbccddeeff");
        byte[] request = HEX.parseHex("0102030405060708090a0b0c0d0e0f10");
        AppleWidevineCdm.Challenge challenge =
                new AppleWidevineCdm.Challenge(new byte[]{1}, request, kid, rsaKey);

        byte[] sessionKey = new byte[32];
        for (int i = 0; i < sessionKey.length; i++) {
            sessionKey[i] = (byte) (0x40 + i);
        }
        byte[] encryptionKey = AppleWidevineCdm.aesCmac(sessionKey, concat(
                new byte[]{1},
                "ENCRYPTION".getBytes(StandardCharsets.UTF_8),
                new byte[]{0},
                request,
                new byte[]{0, 0, 0, (byte) 128}));
        byte[] contentKey = HEX.parseHex("10fedcba9876543210fedcba98765432");
        byte[] iv = HexFormat.of().parseHex("a1b2c3d4e5f60718293a4b5c6d7e8f90");

        Cipher cbc = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cbc.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(encryptionKey, "AES"),
                new IvParameterSpec(iv));
        byte[] encryptedKey = cbc.doFinal(contentKey);
        byte[] keyMessage = concat(
                protobufBytes(1, kid),
                protobufBytes(2, iv),
                protobufBytes(3, encryptedKey),
                protobufVarint(4, 2));
        byte[] body = protobufBytes(3, keyMessage);

        Cipher oaep = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding");
        oaep.init(Cipher.ENCRYPT_MODE, pair.getPublic());
        byte[] encryptedSessionKey = oaep.doFinal(sessionKey);
        byte[] license = concat(
                protobufVarint(1, 2),
                protobufBytes(2, body),
                protobufBytes(4, encryptedSessionKey));

        assertArrayEquals(contentKey,
                AppleWidevineCdm.contentKey(challenge, license, kid));
    }

    private static int keySize(BigInteger modulus) {
        return (modulus.bitLength() + 7) / 8;
    }

    private static byte[] protobufVarint(int field, long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
        return out.toByteArray();
    }

    private static byte[] protobufBytes(int field, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, value.length);
        out.writeBytes(value);
        return out.toByteArray();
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
}
