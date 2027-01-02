package com.aionemu.gameserver.services;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.HexFormat;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import com.aionemu.commons.utils.ServerAddress;
import com.aionemu.gameserver.configs.main.GSConfig;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

/** Per-installation HTTPS identity. The private key never enters the portable server or its patches. */
final class SharedWindows {
	private static final int PORT = 8443;
	private static volatile String endpoint;
	private static HttpsServer listener;

	private SharedWindows() {}

	static String endpoint() {
		return endpoint;
	}

	static void start() throws Exception {
		String id = GSConfig.WEB_SHARE;
		String host = ServerAddress.configured();
		if (!id.matches("[A-F0-9]{16}/[0-9a-f]{32}") || host == null || !host.matches("[0-9.]{7,15}"))
			throw new IllegalArgumentException("Invalid sharing settings. Stop sharing and start it again in the Hub.");
		Path directory = Path.of(System.getenv("LOCALAPPDATA"), "Aetherfall", "ShareServer", id);
		var keys = KeyStore.getInstance("PKCS12");
		var factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		char[] password = Files.readString(directory.resolve("identity.txt")).trim().toCharArray();
		try (var stream = Files.newInputStream(directory.resolve("identity.pfx"))) {
			keys.load(stream, password);
			factory.init(keys, password);
		} finally {
			Arrays.fill(password, '\0');
		}
		var alias = keys.aliases().nextElement();
		var certificate = (X509Certificate) keys.getCertificate(alias);
		certificate.checkValidity();
		if (keys.size() != 1 || !keys.isKeyEntry(alias) || certificate.getSubjectAlternativeNames().stream()
				.noneMatch(entry -> Integer.valueOf(7).equals(entry.get(0)) && host.equals(entry.get(1))))
			throw new IllegalArgumentException("Sharing identity does not match server.address.");
		String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(factory.getKeyManagers(), null, null);
		HttpsServer server = HttpsServer.create();
		server.setHttpsConfigurator(new HttpsConfigurator(context));
		MarketplaceService.registerWindows(server);
		server.bind(new InetSocketAddress("0.0.0.0", PORT), 32);
		server.start();
		listener = server;
		endpoint = "https://" + host + ":" + PORT + "#sha256=" + fingerprint;
	}

	static void stop() {
		endpoint = null;
		if (listener != null) {
			listener.stop(0);
			listener = null;
		}
	}
}
