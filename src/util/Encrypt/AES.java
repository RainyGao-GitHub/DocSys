package util.Encrypt;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-GCM 对称加解密（全局大模型 APIKey 的传输加扰用）。
 *
 * <p>密文格式：{@code Base64(12字节随机IV + GCM密文+tag)}。密钥由调用方给定
 * （如 SHA-256(siteSecret)），本类只负责密码学原语，不管理密钥。</p>
 */
public class AES {

	private static final String TRANSFORM = "AES/GCM/NoPadding";
	private static final int IV_BYTES = 12;
	private static final int TAG_BITS = 128;
	private static final SecureRandom RANDOM = new SecureRandom();

	/** 明文 → Base64(IV + 密文)。key 长度须为 16/24/32 字节（AES-128/192/256） */
	public static String encrypt(String plain, byte[] key) throws Exception {
		if (plain == null) {
			plain = "";
		}
		byte[] iv = new byte[IV_BYTES];
		RANDOM.nextBytes(iv);
		Cipher cipher = Cipher.getInstance(TRANSFORM);
		cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
		byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
		byte[] out = new byte[iv.length + ct.length];
		System.arraycopy(iv, 0, out, 0, iv.length);
		System.arraycopy(ct, 0, out, iv.length, ct.length);
		return Base64.getEncoder().encodeToString(out);
	}

	/** {@link #encrypt} 的逆运算；密钥不符/密文损坏抛异常 */
	public static String decrypt(String base64, byte[] key) throws Exception {
		if (base64 == null || base64.isEmpty()) {
			return "";
		}
		byte[] all = Base64.getDecoder().decode(base64);
		if (all.length <= IV_BYTES) {
			throw new IllegalArgumentException("AES密文长度非法");
		}
		GCMParameterSpec spec = new GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES);
		Cipher cipher = Cipher.getInstance(TRANSFORM);
		cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), spec);
		byte[] plain = cipher.doFinal(all, IV_BYTES, all.length - IV_BYTES);
		return new String(plain, StandardCharsets.UTF_8);
	}

	/**
	 * 由任意长度的口令派生 16 字节 AES-128 密钥（SHA-256 取前 16 字节）。
	 * 用 128 位而非 256 位：兼容未装 JCE Unlimited Policy 的旧 JRE 8（Tomcat 自带 JRE 常见）。
	 */
	public static byte[] deriveKey(String secret) {
		try {
			byte[] seed = (secret == null ? "" : secret).getBytes(StandardCharsets.UTF_8);
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(seed);
			byte[] key = new byte[16];
			System.arraycopy(digest, 0, key, 0, 16);
			return key;
		} catch (Exception e) {
			throw new IllegalStateException("SHA-256 不可用", e);
		}
	}

	/** 生成 64 位十六进制字符（32 字节）随机密钥串 */
	public static String randomSecret() {
		byte[] buf = new byte[32];
		RANDOM.nextBytes(buf);
		return util.HexString.toHex(buf);
	}

	/** 常量时间比较，防时序侧信道（长度不同直接 false，不泄漏内容） */
	public static boolean constantTimeEquals(byte[] a, byte[] b) {
		if (a == null || b == null || a.length != b.length) {
			return false;
		}
		int diff = 0;
		for (int i = 0; i < a.length; i++) {
			diff |= a[i] ^ b[i];
		}
		return diff == 0;
	}
}
