package util.Encrypt;

import java.nio.charset.StandardCharsets;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA256 签名（全局大模型本地↔云端接口的请求签名用）。
 */
public class HMACSHA256 {

	/** 返回十六进制小写签名串 */
	public static String hex(String secret, String data) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(
					(secret == null ? "" : secret).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			byte[] out = mac.doFinal((data == null ? "" : data).getBytes(StandardCharsets.UTF_8));
			return util.HexString.toHex(out);
		} catch (Exception e) {
			throw new IllegalStateException("HmacSHA256 不可用", e);
		}
	}

	/** 十六进制串常量时间比对 */
	public static boolean verifyHex(String secret, String data, String expectedHex) {
		if (expectedHex == null || expectedHex.length() % 2 != 0) {
			return false;
		}
		byte[] expected;
		try {
			expected = util.HexString.fromHex(expectedHex);
		} catch (Exception e) {
			return false;
		}
		byte[] actual = util.HexString.fromHex(hex(secret, data));
		return AES.constantTimeEquals(actual, expected);
	}
}
