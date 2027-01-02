package com.aionemu.commons.utils;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.slf4j.LoggerFactory;

/**
 * One address for players to reach this server, shared by the login, game and chat servers. Blank or missing
 * keeps every server on this PC, as configured.
 */
public final class ServerAddress {

	private static final Path FILE = Path.of("../server-address.properties");
	private static final String KEY = "server.address";
	private static boolean sharedListener;

	private ServerAddress() {}

	/** @return the IP or hostname players use, or null when this server stays on this PC */
	public static String configured() {
		return configured(FILE);
	}

	static String configured(Path file) {
		if (!Files.isRegularFile(file))
			return null;
		Properties properties = new Properties();
		try (var in = Files.newBufferedReader(file)) {
			properties.load(in);
		} catch (IOException e) {
			throw new Error("Can't read " + file, e);
		}
		String host = properties.getProperty(KEY, "").trim();
		if (host.isEmpty())
			return null;
		if (!host.matches("[A-Za-z0-9.-]{1,253}"))
			throw new Error(KEY + " must be an IP address or hostname, without a port: " + host);
		return host;
	}

	/** Opens a listener to the network and points clients at the shared address; its port stays as configured. */
	public static String apply(Properties properties, String socketKey, String connectKey) {
		String host = apply(properties, socketKey, connectKey, configured());
		sharedListener = host != null;
		return host;
	}

	/**
	 * Use the interface reached by a local client when the next service also runs on this machine.
	 * The shared listeners accept that address; other clients receive the advertised endpoint.
	 */
	public static byte[] clientAddress(byte[] advertised, Socket client, Socket nextService) {
		InetAddress local = client.getLocalAddress();
		if (sharedListener && advertised.length == 4 && local instanceof Inet4Address
			&& isSameMachine(client) && isSameMachine(nextService))
			return local.getAddress();
		return advertised;
	}

	private static boolean isSameMachine(Socket socket) {
		if (socket == null || socket.isClosed())
			return false;
		InetAddress peer = socket.getInetAddress();
		return peer != null && (peer.isLoopbackAddress() || peer.equals(socket.getLocalAddress()));
	}

	static String apply(Properties properties, String socketKey, String connectKey, String host) {
		if (host == null)
			return null;
		String socket = properties.getProperty(socketKey, "");
		String port = socket.substring(socket.lastIndexOf(':') + 1);
		if (!port.matches("\\d{1,5}"))
			throw new Error("Can't read the port of " + socketKey + ": " + socket);
		properties.setProperty(socketKey, "0.0.0.0:" + port);
		if (connectKey != null)
			properties.setProperty(connectKey, host + ":" + port);
		LoggerFactory.getLogger(ServerAddress.class).info("Players connect through {}:{}", host, port);
		return host;
	}
}
