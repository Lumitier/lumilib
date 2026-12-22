package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;

/**
 * Die waehlbaren Akzentfarben.
 *
 * Nur Vorgaben, kein freier Farbwaehler: Auf allen davon bleiben der
 * weisse Schalterknopf und die Schrift lesbar - in beiden Paletten.
 * Platz 0 ist der Akzent der Palette und folgt dem Wechsel hell/dunkel.
 */
public final class Accent {

	private Accent() {}

	private static final String[] KEYS = {
		"standard", "violet", "pink", "red", "orange", "gold", "green", "teal"
	};
	private static final int[] RGB = {
		0, 0x7C4DFF, 0xE0457B, 0xE5484D, 0xF07F2E, 0xE8A33D, 0x2FB46E, 0x12A8B8
	};

	/** Schluessel fuer die Auswahlzeile: lumilib.option.accent.&lt;key&gt;. */
	public static String[] keys() {
		return KEYS.clone();
	}

	/** Setzt die gespeicherte Wahl in Theme um. */
	/** Die eingestellte Farbe als 0xRRGGBB (Standard: das Blau der Palette). */
	public static int current() {
		if (LumiLib.cfg.accentColor >= 0) {
			return LumiLib.cfg.accentColor & 0xFFFFFF;
		}
		int i = Math.max(0, Math.min(RGB.length - 1, LumiLib.cfg.accentPreset));
		return RGB[i] != 0 ? RGB[i] : (Theme.defaultAccent() & 0xFFFFFF);
	}

	public static void set(int argb) {
		// Die Grundfarbe nicht festschreiben - sonst bliebe beim Wechsel
		// auf hell das dunkle Blau stehen statt des hellen.
		int rgb = argb & 0xFFFFFF;
		LumiLib.cfg.accentColor = rgb == (Theme.defaultAccent() & 0xFFFFFF) ? -1 : rgb;
		apply();
	}

	public static void reset() {
		LumiLib.cfg.accentColor = -1;
		LumiLib.cfg.accentPreset = 0;
		apply();
	}

	public static boolean isDefault() {
		return current() == (Theme.defaultAccent() & 0xFFFFFF);
	}

	public static void apply() {
		int c = current();
		// Mit Deckkraft: setAccent versteht 0 als "Standard", reines Schwarz wurde sonst Blau.
		Theme.setAccent(c == (Theme.defaultAccent() & 0xFFFFFF) ? 0 : 0xFF000000 | c);
	}
}
