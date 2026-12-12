package com.lumitier.lumilib.client;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.lumitier.lumilib.LumiLib;
import com.lumitier.lumilib.api.LumiLibApi;
import com.lumitier.lumilib.api.LumiMod;
import com.lumitier.lumilib.api.SettingsPage;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * Momentaufnahme aller Einstellungen, die ueber LumiLib-Seiten laufen.
 *
 * GRUNDLAGE FUER Teilen (Export/Import), Serverprofile und den Verlauf.
 * Gelesen und geschrieben wird ueber die Zeilen der Seiten selbst (Getter
 * und Setter) - nicht ueber die Dateien der Mods. Dadurch wirkt alles
 * sofort, ohne dass eine Mod ihre Datei neu laden muesste, und jede Mod,
 * die eine LumiLib-Seite hat, ist automatisch dabei.
 *
 * SCHLUESSEL einer Zeile ist der Uebersetzungsschluessel ihres Namens
 * ("xporbtweaks.option.scale"). Der ist stabil ueber Sprachen und
 * Versionen hinweg - anders als der angezeigte Text.
 */
public final class SettingsSnapshot {

	private SettingsSnapshot() {}

	private static final Gson GSON = new Gson();
	private static final String PREFIX = "LL1.";

	/** Stabiler Schluessel einer Zeile. */
	public static String key(SettingsPage.Row row) {
		if (row.label().getContents() instanceof TranslatableContents t) {
			return t.getKey();
		}
		return row.label().getString();
	}

	/** Werte einer Seite: Schalter, Regler, Farben, Auswahl. */
	public static Map<String, Object> fromNamespaceAndPath(@Nullable SettingsPage page) {
		Map<String, Object> out = new LinkedHashMap<>();
		if (page == null) {
			return out;
		}
		for (SettingsPage.Section s : page.sections()) {
			for (SettingsPage.Row r : s.rows()) {
				Object v = value(r);
				if (v != null) {
					out.put(key(r), v);
				}
			}
		}
		return out;
	}

	@Nullable
	public static Object value(SettingsPage.Row r) {
		try {
			if (r instanceof SettingsPage.Toggle t) {
				return t.getter().getAsBoolean();
			}
			if (r instanceof SettingsPage.Slider s) {
				return s.getter().getAsDouble();
			}
			if (r instanceof SettingsPage.Colour c) {
				return c.getter().getAsInt();
			}
			if (r instanceof SettingsPage.Choice c) {
				return c.getter().getAsInt();
			}
		} catch (Throwable ignored) {
			// Eine kaputte Zeile soll den Rest nicht verhindern.
		}
		return null;
	}

	/** Setzt einen Wert; true, wenn die Zeile ihn angenommen hat. */
	public static boolean set(SettingsPage.Row r, Object v) {
		try {
			if (r instanceof SettingsPage.Toggle t && v instanceof Boolean b) {
				t.setter().accept(b);
				return true;
			}
			if (v instanceof Number n) {
				if (r instanceof SettingsPage.Slider s) {
					s.setter().accept(s.clamp(n.doubleValue()));
					return true;
				}
				if (r instanceof SettingsPage.Colour c) {
					int argb = (int) n.longValue();
					c.setter().accept(SettingsPage.Colour.isOpaque(c) ? argb | 0xFF000000 : argb);
					return true;
				}
				if (r instanceof SettingsPage.Choice c) {
					int i = n.intValue();
					if (i >= 0 && i < c.options().size()) {
						c.setter().accept(i);
						return true;
					}
				}
			}
		} catch (Throwable t) {
			LumiLib.LOGGER.warn("[LumiLib] Could not apply {}.", key(r), t);
		}
		return false;
	}

	/** Lesbarer Wert fuer Verlauf und Suche. */
	public static String display(SettingsPage.Row r, @Nullable Object v) {
		if (v == null) {
			return "";
		}
		if (r instanceof SettingsPage.Toggle) {
			return Component.translatable(Boolean.TRUE.equals(v) ? "lumilib.value.on" : "lumilib.value.off").getString();
		}
		if (r instanceof SettingsPage.Colour && v instanceof Number n) {
			return String.format(Locale.ROOT, "#%06X", n.intValue() & 0xFFFFFF);
		}
		if (r instanceof SettingsPage.Choice c && v instanceof Number n) {
			int i = n.intValue();
			return i >= 0 && i < c.options().size() ? c.options().get(i).getString() : "?";
		}
		if (r instanceof SettingsPage.Slider s && v instanceof Number n) {
			double d = n.doubleValue();
			if (s.integer() || Math.abs(d - Math.rint(d)) < 1e-9) {
				return Long.toString(Math.round(d));
			}
			String t = String.format(Locale.ROOT, "%.2f", d);
			return t.replaceAll("0+$", "").replaceAll("\\.$", "");
		}
		return String.valueOf(v);
	}

	// ------------------------------------------------------------------
	// Alle Mods
	// ------------------------------------------------------------------

	@Nullable
	public static SettingsPage pageOf(LumiMod m) {
		if (m == null || !m.hasInlineSettings()) {
			return null;
		}
		try {
			return m.settings().get();
		} catch (Throwable t) {
			return null;
		}
	}

	@Nullable
	public static LumiMod mod(String id) {
		for (LumiMod m : LumiLibApi.mods()) {
			if (m.id().equals(id)) {
				return m;
			}
		}
		return null;
	}

	public static Map<String, Map<String, Object>> all() {
		Map<String, Map<String, Object>> out = new LinkedHashMap<>();
		for (LumiMod m : LumiLibApi.mods()) {
			Map<String, Object> vals = fromNamespaceAndPath(pageOf(m));
			if (!vals.isEmpty()) {
				out.put(m.id(), vals);
			}
		}
		return out;
	}

	/** Wendet an und speichert; Rueckgabe = Zahl der gesetzten Werte. */
	public static int apply(Map<String, Map<String, Object>> data) {
		int n = 0;
		for (LumiMod m : LumiLibApi.mods()) {
			Map<String, Object> vals = data.get(m.id());
			if (vals == null) {
				continue;
			}
			SettingsPage page = pageOf(m);
			if (page == null) {
				continue;
			}
			int before = n;
			for (SettingsPage.Section s : page.sections()) {
				for (SettingsPage.Row r : s.rows()) {
					Object v = vals.get(key(r));
					if (v != null && !same(v, value(r)) && set(r, v)) {
						n++;
					}
				}
			}
			if (n > before) {
				page.saveNow();
			}
		}
		return n;
	}

	/** Gleich, auch wenn eine Seite 3 und die andere 3.0 sagt (JSON kennt nur Kommazahlen). */
	public static boolean same(Object a, Object b) {
		if (a instanceof Number x && b instanceof Number y) {
			return Math.abs(x.doubleValue() - y.doubleValue()) < 1e-9;
		}
		return java.util.Objects.equals(a, b);
	}

	// ------------------------------------------------------------------
	// Code zum Teilen: "LL1." + Base64(deflate(JSON))
	// ------------------------------------------------------------------

	public static String encode(Map<String, Map<String, Object>> data) {
		try {
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			try (DeflaterOutputStream z = new DeflaterOutputStream(bytes)) {
				z.write(GSON.toJson(data).getBytes(StandardCharsets.UTF_8));
			}
			return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.toByteArray());
		} catch (Exception e) {
			return "";
		}
	}

	@Nullable
	public static Map<String, Map<String, Object>> decode(@Nullable String code) {
		if (code == null) {
			return null;
		}
		String c = code.trim();
		if (!c.startsWith(PREFIX)) {
			return null;
		}
		try {
			byte[] raw = Base64.getUrlDecoder().decode(c.substring(PREFIX.length()));
			try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(raw))) {
				// Hoechstens 1 MB entpacken - ein Code aus der Zwischenablage darf
				// den Speicher nicht fluten.
				byte[] data = in.readNBytes(1 << 20);
				if (in.read() != -1) {
					return null;
				}
				String json = new String(data, StandardCharsets.UTF_8);
				Map<String, Map<String, Object>> m = GSON.fromJson(json,
					new TypeToken<Map<String, Map<String, Object>>>() {}.getType());
				return m;
			}
		} catch (Exception e) {
			return null;
		}
	}
}
