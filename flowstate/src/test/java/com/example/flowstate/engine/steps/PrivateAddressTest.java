package com.example.flowstate.engine.steps;

import static com.example.flowstate.engine.steps.Contexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;
import com.example.flowstate.user.CurrentUser;
import com.sun.net.httpserver.HttpServer;

@IntegrationTest
@org.springframework.context.annotation.Import(NoWorker.class)
class PrivateAddressTest {

	@Autowired
	HttpStep step;

	@Autowired
	CurrentUser user;

	@Autowired
	JdbcClient jdbc;

	private final AtomicInteger received = new AtomicInteger();
	private HttpServer server;
	private long stranger;

	@BeforeEach
	void start() throws IOException {
		jdbc.sql("delete from app_user where not owner").update();
		stranger = jdbc.sql("insert into app_user (login, password_hash) values ('s@example.com', 'x') returning id")
				.query(Long.class).single();
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			received.incrementAndGet();
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	@ParameterizedTest
	@ValueSource(strings = { "127.0.0.1", "localhost", "[::1]", "0.0.0.0", "10.0.0.1", "192.168.1.1",
			"169.254.169.254", "[::ffff:127.0.0.1]", "2130706433" })
	void anotherUsersRequestNeverReachesThePrivateNetwork(String host) {
		var url = "http://" + host + ":" + server.getAddress().getPort() + "/";

		assertThatThrownBy(() -> user.as(stranger, () -> step.run(context(Map.of("url", url), Map.of()))))
				.isInstanceOf(IOException.class);
		assertThat(received).hasValue(0);
	}

	@Test
	void theOwnerMayCallTheirOwnNetwork() throws Exception {
		var url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";

		step.run(context(Map.of("url", url), Map.of()));

		assertThat(received).hasValue(1);
	}

	@ParameterizedTest
	@ValueSource(strings = { "127.0.0.1", "0.1.2.3", "10.1.2.3", "100.64.0.1", "172.16.0.1", "172.31.255.255",
			"192.168.0.1", "169.254.169.254", "192.0.0.8", "192.0.2.1", "198.18.0.1", "198.51.100.1", "203.0.113.1",
			"224.0.0.1", "240.0.0.1", "255.255.255.255", "::", "::1", "fe80::1", "fc00::1", "fd12:3456::1", "fec0::1",
			"ff02::1", "64:ff9b::7f00:1", "2002:7f00:1::", "2001:0:4136:e378::1", "2001:db8::1", "::7f00:1" })
	void notAnAddressOfTheInternet(String address) throws Exception {
		assertThat(Addresses.isPublic(InetAddress.getByName(address))).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = { "1.1.1.1", "140.82.112.3", "172.32.0.1", "100.128.0.1", "2606:4700:4700::1111",
			"2a00:1450:4001::200e" })
	void anAddressOfTheInternet(String address) throws Exception {
		assertThat(Addresses.isPublic(InetAddress.getByName(address))).isTrue();
	}
}
