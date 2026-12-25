package com.lumitier.lumilib.client;

import com.google.gson.Gson;
import com.lumitier.lumilib.LumiLib;
import net.fabricmc.loader.api.FabricLoader;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Neuigkeiten von lumitier.dev: neueste Versionen, neue Mods, Changelogs.
 *
 * EINE STATISCHE DATEI (lumitier.dev/lumilib/feed.json), die die Website
 * beim Bauen erzeugt. LumiLib laedt sie hoechstens alle zehn Minuten im
 * Hintergrund und schickt dabei nichts mit - keine Kennung, keine
 * Modliste. Ist die Seite nicht erreichbar, gilt die zuletzt geladene
 * Fassung von der Festplatte. Abschaltbar in den LumiLib-Einstellungen.
 */
public final class SiteFeed {

	private SiteFeed() {}

	public record Rel(String version, String date, boolean prerelease, String url) {}

	public record Release(String version, String date, boolean prerelease, String url, String notes) {}

	public record Mod(String id, String name, String kind, String category,
	                  Map<String, String> summary, String page, String version,
	                  @Nullable Rel stable, @Nullable Rel testing, List<Release> releases) {

		public String summaryFor(String lang) {
			if (summary == null) {
				return "";
			}
			String s = summary.get(lang.startsWith("de") ? "de" : "en");
			return s == null ? summary.getOrDefault("en", "") : s;
		}
	}

	private record Feed(int format, String generated, List<Mod> mods) {}

	private static final Gson GSON = new Gson();
	private static volatile List<Mod> mods = List.of();
	private static volatile boolean loading;
	private static volatile long fetchedAt;
	private static volatile boolean failed;
	private static volatile boolean online;

	/** Fuer Tests gegen eine Vorschau: -Dlumilib.site=https://... */
	private static String base() {
		return System.getProperty("lumilib.site", "https://lumitier.dev");
	}

	private static Path cache() {
		return FabricLoader.getInstance().getConfigDir().resolve("lumilib-feed.json");
	}

	public static List<Mod> mods() {
		return mods;
	}

	/**
	 * Hat lumitier.dev in dieser Sitzung geantwortet?
	 *
	 * Solange nicht, zeigt das Menue keine Links dorthin: Ein Knopf, der auf
	 * eine Fehlerseite fuehrt, ist schlechter als keiner.
	 */
	public static boolean online() {
		return online;
	}

	/** Link, oder null, wenn er auf die gerade nicht erreichbare Seite zeigt. */
	@Nullable
	public static String usable(@Nullable String link) {
		return link != null && !online && link.startsWith("https://lumitier.dev") ? null : link;
	}

	public static boolean loading() {
		return loading;
	}

	public static boolean failed() {
		return failed && mods.isEmpty();
	}

	@Nullable
	public static Mod get(String id) {
		for (Mod m : mods) {
			if (m.id().equals(id)) {
				return m;
			}
		}
		return null;
	}

	/** Im Hintergrund nachladen, falls aelter als zehn Minuten. */
	public static void refresh() {
		if (!LumiLib.cfg.siteFeed) {
			mods = List.of();
			return;
		}
		if (mods.isEmpty()) {
			readCache();
		}
		long now = System.currentTimeMillis();
		if (loading || now - fetchedAt < 10 * 60_000L) {
			return;
		}
		loading = true;
		fetchedAt = now;
		Thread t = new Thread(() -> {
			try {
				HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
				HttpRequest req = HttpRequest.newBuilder(URI.create(base() + "/lumilib/feed.json"))
					.timeout(Duration.ofSeconds(8))
					.header("User-Agent", "LumiLib/" + LumiLib.version())
					.GET().build();
				HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
				if (res.statusCode() == 200) {
					Feed f = GSON.fromJson(res.body(), Feed.class);
					if (f != null && f.mods() != null) {
						mods = List.copyOf(f.mods());
						failed = false;
						online = true;
						try {
							Files.writeString(cache(), res.body(), StandardCharsets.UTF_8);
						} catch (Exception ignored) {
							// Zwischenspeicher ist nur Bequemlichkeit.
						}
					}
				} else {
					failed = true;
					online = false;
				}
			} catch (Exception e) {
				failed = true;
				online = false;
				LumiLib.LOGGER.info("[LumiLib] lumitier.dev feed not reachable: {}", e.toString());
			} finally {
				loading = false;
			}
		}, "LumiLib feed");
		t.setDaemon(true);
		t.start();
	}

	private static void readCache() {
		try {
			Path p = cache();
			if (Files.exists(p)) {
				Feed f = GSON.fromJson(Files.readString(p, StandardCharsets.UTF_8), Feed.class);
				if (f != null && f.mods() != null) {
					mods = List.copyOf(f.mods());
				}
			}
		} catch (Exception ignored) {
			// kaputter Zwischenspeicher: beim naechsten Laden ueberschrieben
		}
	}

	// ------------------------------------------------------------------
	// Versionen vergleichen: "2.10.0" > "2.9.1", "2.4.0" > "2.4.0-beta.1"
	// ------------------------------------------------------------------

	public static String core(String v) {
		if (v == null) {
			return "";
		}
		String s = v.trim();
		if (s.startsWith("v")) {
			s = s.substring(1);
		}
		int plus = s.indexOf('+');
		return plus >= 0 ? s.substring(0, plus) : s;
	}

	public static int compare(String a, String b) {
		String[] pa = core(a).split("-", 2);
		String[] pb = core(b).split("-", 2);
		String[] na = pa[0].split("\\.");
		String[] nb = pb[0].split("\\.");
		for (int i = 0; i < Math.max(na.length, nb.length); i++) {
			int x = i < na.length ? num(na[i]) : 0;
			int y = i < nb.length ? num(nb[i]) : 0;
			if (x != y) {
				return Integer.compare(x, y);
			}
		}
		boolean preA = pa.length > 1;
		boolean preB = pb.length > 1;
		if (preA != preB) {
			return preA ? -1 : 1;
		}
		if (preA) {
			return compareLoose(pa[1], pb[1]);
		}
		return 0;
	}

	private static int compareLoose(String a, String b) {
		String[] x = a.split("\\.");
		String[] y = b.split("\\.");
		for (int i = 0; i < Math.max(x.length, y.length); i++) {
			String u = i < x.length ? x[i] : "";
			String w = i < y.length ? y[i] : "";
			int c = (u.matches("\\d+") && w.matches("\\d+")) ? Integer.compare(num(u), num(w)) : u.compareTo(w);
			if (c != 0) {
				return c;
			}
		}
		return 0;
	}

	private static int num(String s) {
		try {
			return Integer.parseInt(s.replaceAll("\\D.*$", ""));
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	/**
	 * Neuere Version fuer eine installierte, oder null. Wer eine Testversion
	 * faehrt, bekommt auch neuere Testversionen angeboten; sonst nur stabile.
	 */
	@Nullable
	public static Rel newer(Mod m, String installed) {
		if (installed == null || installed.isEmpty()) {
			return null;
		}
		boolean onTest = core(installed).contains("-");
		Rel best = null;
		if (m.stable() != null && compare(m.stable().version(), installed) > 0) {
			best = m.stable();
		}
		if (onTest && m.testing() != null && compare(m.testing().version(), installed) > 0
			&& (best == null || compare(m.testing().version(), best.version()) > 0)) {
			best = m.testing();
		}
		return best;
	}
}
