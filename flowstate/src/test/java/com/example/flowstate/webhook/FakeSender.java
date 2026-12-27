package com.example.flowstate.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Signs requests the way a Standard Webhooks sender does. */
final class FakeSender {

	static final String SECRET_FIRST = "whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItb25lISE=";
	static final String SECRET_SECOND = "whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItdHdvISE=";

	private FakeSender() {
	}

	static String sign(String secret, String id, long timestamp, byte[] body) throws GeneralSecurityException {
		var mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(Base64.getDecoder().decode(secret.substring("whsec_".length())), "HmacSHA256"));
		mac.update((id + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
		return "v1," + Base64.getEncoder().encodeToString(mac.doFinal(body));
	}
}
