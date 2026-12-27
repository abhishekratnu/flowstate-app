package com.example.flowstate.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VaultTest {

	private static final String KEY = key('a');

	private final Vault vault = new Vault(KEY);

	@Test
	void whatIsLockedCanBeOpenedAgain() {
		assertThat(vault.open(vault.lock("tökén", "connection 1"), "connection 1")).isEqualTo("tökén");
	}

	@Test
	void theSameTextNeverLooksTheSameTwice() {
		var locked = vault.lock("token", "a");

		assertThat(locked).isNotEqualTo(vault.lock("token", "a"));
		assertThat(new String(locked, StandardCharsets.ISO_8859_1)).doesNotContain("token");
	}

	@Test
	void anythingChangedOrMovedIsRefused() {
		var locked = vault.lock("token", "connection 1");
		assertThatThrownBy(() -> vault.open(locked, "connection 2")).isInstanceOf(Vault.Unreadable.class);
		assertThatThrownBy(() -> new Vault(key('b')).open(locked, "connection 1")).isInstanceOf(Vault.Unreadable.class);
		for (int i = 0; i < locked.length; i++) {
			var changed = locked.clone();
			changed[i] ^= 1;
			assertThatThrownBy(() -> vault.open(changed, "connection 1")).isInstanceOf(Vault.Unreadable.class);
		}
		assertThatThrownBy(() -> vault.open(new byte[3], "connection 1")).isInstanceOf(Vault.Unreadable.class);
	}

	@ParameterizedTest
	@ValueSource(strings = { "my-secret-words", "c2hvcnQ=" })
	void aBadKeyStopsTheAppWithoutBeingRepeated(String bad) {
		assertThatThrownBy(() -> new Vault(bad)).hasMessageContaining("FLOWSTATE_ENCRYPTION_KEY")
				.hasMessageNotContaining(bad)
				.hasNoCause();
	}

	@Test
	void withoutAKeyTheAppStartsButNothingCanBeStored() {
		assertThatCode(() -> new Vault("")).doesNotThrowAnyException();
		assertThat(new Vault("").isReady()).isFalse();
		assertThatThrownBy(() -> new Vault("").lock("x", "y")).hasMessageContaining("FLOWSTATE_ENCRYPTION_KEY");
	}

	private static String key(char letter) {
		return Base64.getEncoder().encodeToString(String.valueOf(letter).repeat(32).getBytes(StandardCharsets.UTF_8));
	}
}
