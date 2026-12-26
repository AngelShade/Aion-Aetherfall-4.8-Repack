package com.aionemu.gameserver.services;

import java.util.regex.Pattern;

/** Adds the optional desktop stylesheet to an existing web window. */
final class Aion2WebAppearance {
	private static final Pattern ENABLED = Pattern.compile("(?:^|&)appearance=aion2(?:&|$)");

	private Aion2WebAppearance() {}

	static boolean enabled(String query) {
		return query != null && ENABLED.matcher(query).find();
	}

	static String decorate(String page, String href, String openingTag, String themedTag) {
		return page.replace("</head>", "<link rel=\"stylesheet\" href=\"" + href + "\"></head>")
			.replace(openingTag, themedTag);
	}
}

