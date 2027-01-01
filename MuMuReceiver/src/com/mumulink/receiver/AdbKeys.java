package com.mumulink.receiver;

import android.content.SharedPreferences;
import android.util.Base64;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.Cipher;

/**
 * ADB 用的 RSA 密钥（直连掌机模式）。
 * 首次直连时生成一对 2048 位密钥并存到 SharedPreferences；掌机记住这把公钥后，
 * 以后再连它就直接认签名，不用再点「允许 USB 调试」。
 */
final class AdbKeys {
    private static final String K_PRIV = "adb_priv";
    private static final String K_PUB = "adb_pub";
    static final String IDENTITY = "mumulink@android";

    private AdbKeys() {
    }

    static synchronized KeyPair loadOrCreate(SharedPreferences prefs) throws Exception {
        String priv = prefs.getString(K_PRIV, null);
        String pub = prefs.getString(K_PUB, null);
        if (priv != null && pub != null) {
            try {
                KeyFactory kf = KeyFactory.getInstance("RSA");
                PrivateKey pk = kf.generatePrivate(
                        new PKCS8EncodedKeySpec(Base64.decode(priv, Base64.NO_WRAP)));
                PublicKey uk = kf.generatePublic(
                        new X509EncodedKeySpec(Base64.decode(pub, Base64.NO_WRAP)));
                return new KeyPair(uk, pk);
            } catch (Exception ignored) {
                // 存坏的旧密钥：下面重新生成
            }
        }
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        prefs.edit()
                .putString(K_PRIV, Base64.encodeToString(kp.getPrivate().getEncoded(), Base64.NO_WRAP))
                .putString(K_PUB, Base64.encodeToString(kp.getPublic().getEncoded(), Base64.NO_WRAP))
                .apply();
        return kp;
    }

    /**
     * 用私钥给 adbd 发来的 20 字节 token 签名（PKCS#1 v1.5 + SHA1）。
     * 手写签名填充（RSA/ECB/NoPadding），和 adb 自己的实现一致，不依赖 JCA 的 SHA1withRSA。
     */
    static byte[] signToken(KeyPair kp, byte[] token) throws Exception {
        // DigestInfo(SHA1) 前缀：30 21 30 09 06 05 2b 0e 03 02 1a 05 00 04 14
        final byte[] digestInfo = {
                0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        };
        byte[] pad = new byte[256];
        int pos = 0;
        pad[pos++] = 0x00;
        pad[pos++] = 0x01;
        while (pos < 256 - digestInfo.length - token.length - 1) pad[pos++] = (byte) 0xFF;
        pad[pos++] = 0x00;
        System.arraycopy(digestInfo, 0, pad, pos, digestInfo.length);
        pos += digestInfo.length;
        System.arraycopy(token, 0, pad, pos, token.length);

        Cipher c = Cipher.getInstance("RSA/ECB/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, kp.getPrivate());
        return c.doFinal(pad);
    }

    /**
     * 按 adb 的 RSAPublicKey 结构（524 字节）编码公钥：
     * len(4) n0inv(4) n[64](256) rr[64](256) exponent(4)，全部小端；
     * 再 base64（不换行）+ " 账号\0"。
     */
    static byte[] adbPublicKeyPayload(KeyPair kp) {
        RSAPublicKey rk = (RSAPublicKey) kp.getPublic();
        BigInteger n = rk.getModulus();
        BigInteger base = BigInteger.ONE.shiftLeft(32);
        BigInteger r = BigInteger.ONE.shiftLeft(64 * 32);
        BigInteger rr = r.modPow(BigInteger.valueOf(2), n);
        BigInteger n0inv = n.mod(base).modInverse(base);

        ByteBuffer b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64);                                    // 模长按 32 位字计
        b.putInt(n0inv.negate().intValue());             // -1/n[0] mod 2^32
        BigInteger v = n;
        for (int i = 0; i < 64; i++) {
            BigInteger[] qr = v.divideAndRemainder(base);
            b.putInt(qr[1].intValue());
            v = qr[0];
        }
        v = rr;
        for (int i = 0; i < 64; i++) {
            BigInteger[] qr = v.divideAndRemainder(base);
            b.putInt(qr[1].intValue());
            v = qr[0];
        }
        b.putInt(rk.getPublicExponent().intValue());
        String s = Base64.encodeToString(b.array(), Base64.NO_WRAP) + " " + IDENTITY + "\0";
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
