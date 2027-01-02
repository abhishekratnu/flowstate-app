package com.example.flowstate.engine.steps;

import java.net.Inet4Address;
import java.net.InetAddress;

/** Which addresses are on the internet, and not this server, its network or its host. */
final class Addresses {

	private Addresses() {
	}

	static boolean isPublic(InetAddress address) {
		var b = address.getAddress();
		int first = b[0] & 0xff;
		int second = b[1] & 0xff;
		int third = b[2] & 0xff;
		if (address instanceof Inet4Address) {
			return !(first == 0 || first == 10 || first == 127 || first >= 224
					|| first == 100 && second >= 64 && second < 128
					|| first == 169 && second == 254
					|| first == 172 && second >= 16 && second < 32
					|| first == 192 && second == 168
					|| first == 192 && second == 0 && (third == 0 || third == 2)
					|| first == 198 && (second == 18 || second == 19)
					|| first == 198 && second == 51 && third == 100
					|| first == 203 && second == 0 && third == 113);
		}
		// IPv6: only global unicast, less what carries an IPv4 address inside it or is for documents
		var globalUnicast = (first & 0xe0) == 0x20;
		var teredo = first == 0x20 && second == 0x01 && third == 0 && b[3] == 0;
		var documents = first == 0x20 && second == 0x01 && third == 0x0d && (b[3] & 0xff) == 0xb8;
		var sixToFour = first == 0x20 && second == 0x02;
		return globalUnicast && !teredo && !documents && !sixToFour;
	}
}
