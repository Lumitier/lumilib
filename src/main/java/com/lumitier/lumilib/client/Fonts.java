package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;
import com.lumitier.lumilib.client.gpu.SdfText;

/**
 * Waehlbare Schriftfamilien fuer LumiLib.
 *
 * NUR SCHRIFTEN UNTER DER SIL OPEN FONT LICENSE: Die darf man frei mit
 * einer Mod ausliefern, solange die Lizenz beiliegt (LICENSE-*.txt im
 * Jar). Minecrafts eigene Schrift steht bewusst nicht zur Wahl - die
 * gehoert Mojang und darf nicht mitgeliefert werden.
 */
public final class Fonts {

	private Fonts() {}

	private static final String[] KEYS = { "poppins", "inter", "nunito" };

	public static String[] keys() {
		return KEYS.clone();
	}

	public static int index() {
		for (int i = 0; i < KEYS.length; i++) {
			if (KEYS[i].equals(LumiLib.cfg.font)) {
				return i;
			}
		}
		return 0;
	}

	public static void set(int i) {
		LumiLib.cfg.font = KEYS[Math.max(0, Math.min(KEYS.length - 1, i))];
		apply();
	}

	/** Poppins ist die Grundschrift ohne Zusatz im Dateinamen. */
	private static String suffix() {
		int i = index();
		return i == 0 ? "" : "_" + KEYS[i];
	}

	public static void apply() {
		String s = suffix();
		Ui.setFamily(s);
		SdfText.setFamily(s);
	}
}
