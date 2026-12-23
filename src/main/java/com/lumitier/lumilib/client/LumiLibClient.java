package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;
import com.lumitier.lumilib.api.LumiLibApi;
import com.lumitier.lumilib.api.LumiMod;
import com.lumitier.lumilib.api.SettingsPage;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

/**
 * Client-Entrypoint von LumiLib.
 *
 * Aufgaben: Config laden, Taste registrieren, sich selbst beim eigenen Hub
 * anmelden.
 *
 * Die Taste laeuft ueber Fabric API (KeyBindingHelper, ClientTickEvents).
 * Das ist der Grund, warum LumiLib - anders als die einzelnen Mods - Fabric
 * API wirklich braucht und nicht nur zum Bauen.
 */
public class LumiLibClient implements ClientModInitializer {

	/** Kategorie, damit die Taste in den Steuerungen gruppiert steht. */
	public static final KeyBinding.Category CATEGORY =
		KeyBinding.Category.create(Identifier.of(LumiLib.MOD_ID, "main"));

	public static KeyBinding openHub;
	/** Taste je Mod (siehe onInitializeClient). */
	private static final java.util.Map<String, KeyBinding> MOD_KEYS = new java.util.LinkedHashMap<>();

	@Override
	public void onInitializeClient() {
		LumiLib.load();

		// Palette setzen, BEVOR irgendetwas zeichnet. Danach waere der
		// erste Bildaufbau noch in der anderen Palette.
		applyTheme();

		// Empfang fuer LumiLibControlPlugin. Kostet nichts, solange kein
		// Server das Plugin hat - dann kommt einfach nie ein Paket.
		ServerRules.init();

		// Serverprofile: laden beim Betreten, zuruecksetzen beim Verlassen.
		Profiles.init();

		// Klang im Verzeichnis anmelden, bevor ihn jemand abspielen will.
		HubSound.init();

		// Knopf im Haupt- und Pausemenue.
		MenuButtons.init();

		openHub = KeyBindingHelper.registerKeyBinding(new KeyBinding(
			"key.lumilib.open_hub",
			InputUtil.Type.KEYSYM,
			GLFW.GLFW_KEY_L,
			CATEGORY));

		// Je bekannter Mod eine eigene Taste, die direkt deren Seite im
		// LumiLib-Menue oeffnet. Ab Werk unbelegt - der Spieler legt sie
		// unter Steuerung selbst fest.
		// Nur fuer installierte Mods - sonst stuenden unter Steuerung Tasten
		// fuer Mods, die es gar nicht gibt.
		for (com.lumitier.lumilib.api.LumiCatalog.Entry e : com.lumitier.lumilib.api.LumiCatalog.KNOWN) {
			if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded(e.modId())) {
				continue;
			}
			MOD_KEYS.put(e.modId(), KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.lumilib.open." + e.modId(),
				InputUtil.Type.KEYSYM,
				GLFW.GLFW_KEY_UNKNOWN,
				CATEGORY)));
		}

		// AM ANFANG DES TICKS, nicht am Ende.
		//
		// Vanilla legt die Fortschritte (Advancements) ebenfalls auf L. Seit
		// 1.21.9 bekommen BEIDE Belegungen den Tastendruck, und Vanilla
		// wertet seine Tasten mitten im Tick aus - also vor END_CLIENT_TICK.
		// Dann war der Fortschritte-Bildschirm schon offen, und der Hub kam
		// nicht mehr dran.
		//
		// Jetzt ist LumiLib zuerst dran und nimmt den anderen Belegungen
		// auf derselben Taste den Druck weg. An den Einstellungen des
		// Spielers aendert sich nichts - wer die Fortschritte auf L haben
		// will, legt LumiLib auf eine andere Taste.
		ClientTickEvents.START_CLIENT_TICK.register(client -> {
			// VOR den Abbruchbedingungen weiter unten: Die Spielmusik
			// soll stumm sein, solange der Hub zu sehen ist, und danach
			// wieder laufen. Haengte das an den Methoden des Fensters,
			// bliebe die Musik stumm, sobald der Hub einmal auf einem
			// unerwarteten Weg verlassen wird. Hier richtet sie sich
			// jeden Tick nach dem, was wirklich auf dem Schirm ist.
			HubSound.updateMusic(client);

			// while statt if: wurde die Taste in einem Tick mehrfach
			// gedrueckt, leert die Schleife den Puffer sauber.
			if (client.currentScreen == null) {
				for (var en : MOD_KEYS.entrySet()) {
					boolean hit = false;
					while (en.getValue().wasPressed()) {
						hit = true;
					}
					if (hit) {
						client.setScreen(LumiHubScreen.openAt(null, en.getKey()));
						return;
					}
				}
			}
			boolean open = false;
			while (openHub.wasPressed()) {
				open = true;
			}
			if (!open || client.currentScreen != null) {
				return;
			}
			for (KeyBinding other : client.options.allKeys) {
				if (other != openHub && other.equals(openHub)) {
					while (other.wasPressed()) {
						// nur leeren
					}
				}
			}
			client.setScreen(new LumiHubScreen(null));
		});

		// LumiLib meldet sich selbst an. Ohne das waere der Hub leer, solange
		// keine andere Mod umgebaut ist - und ein leerer Hub sieht aus wie
		// ein Fehler, auch wenn er korrekt ist.
		LumiLibApi.register(new LumiMod(
			LumiLib.MOD_ID,
			Text.translatable("lumilib.title"),
			LumiLib.version(),
			Text.translatable("lumilib.summary"),
			// null, und zwar bewusst: Der Hub liest das Icon jetzt aus dem
			// Jar - dieselbe icon.png, die auch Mod Menu und Modrinth
			// zeigen. Damit laeuft LumiLib durch denselben Weg wie jede
			// andere Mod und bekommt runde Ecken statt eines Quadrats.
			// Ein Sprite hier wuerde den Weg ueberspringen.
			null,
			// YACL bleibt als Rueckfallebene angemeldet - aber NUR, wenn
			// es ueberhaupt installiert ist. Seit YACL keine harte
			// Abhaengigkeit mehr ist, wuerde eine direkte Referenz auf
			// LumiLibScreen hier beim Anmelden einen NoClassDefFoundError
			// ausloesen. Warum das so ist, steht in Yacl.
			Yacl.screenFactory(),
			LumiLibClient::settings));

		LumiLib.LOGGER.info("[LumiLib] Client init done. Hub is on the L key.");
	}

	/**
	 * Die eigenen Einstellungen, wie der Hub sie zeichnet.
	 *
	 * WARUM LUMILIB DAS SELBST BENUTZT: Dieselbe Regel wie bei JsonConfig
	 * und Options - was die Bibliothek anbietet, muss sie selbst benutzen
	 * koennen. Faellt hier etwas unangenehm auf, faellt es auf, bevor vier
	 * andere Mods darauf gebaut haben.
	 *
	 * Die Texte stehen in der Sprachdatei unter lumilib.group.* und
	 * lumilib.option.*, nicht hier.
	 */
	private static SettingsPage settings() {
		SettingsPage.Builder b = SettingsPage.builder(LumiLib.MOD_ID)
			.section("hub")
				// Die Standardwerte stehen hier GENAUSO wie im Config-Feld.
				// Zwei Quellen fuer dieselbe Zahl - aber die Alternative
				// waere gewesen, LumiLib ein frisches Config-Objekt bauen
				// zu lassen, und das kann es bei fremden Mods ohnehin
				// nicht. Lieber ein ehrliches Duplikat als eine Mechanik,
				// die nur im eigenen Haus funktioniert.
				.toggle("show_session",
					() -> LumiLib.cfg.showSession,
					v -> LumiLib.cfg.showSession = v, true)
				.toggle("show_missing",
					() -> LumiLib.cfg.showMissing,
					v -> LumiLib.cfg.showMissing = v, true)
				.toggle("menu_button",
					() -> LumiLib.cfg.menuButton,
					v -> LumiLib.cfg.menuButton = v, true)
				.toggle("site_feed",
					() -> LumiLib.cfg.siteFeed,
					v -> {
						LumiLib.cfg.siteFeed = v;
						SiteFeed.refresh();
					}, true)
			.section("appearance")
				.choice("language", LangOverride.VALUES,
					LangOverride::index, LangOverride::set, 0)
				.toggle("dark_theme",
					() -> LumiLib.cfg.darkTheme,
					v -> {
						LumiLib.cfg.darkTheme = v;
						applyTheme();
					}, true)
				// Eigene Farbe ueber den Farbwaehler (Flaeche, Farbton, Hexwert).
				// Deckkraft zaehlt beim Akzent nicht - er ist immer deckend.
				.row(new SettingsPage.Colour(
						net.minecraft.text.Text.translatable("lumilib.option.accent"),
						net.minecraft.text.Text.translatable("lumilib.option.accent.desc"),
						() -> 0xFF000000 | Accent.current(),
						Accent::set).opaque(),
					Accent::reset, Accent::isDefault)
				// Nur Schriften unter freier Lizenz (OFL), siehe Fonts.
				.choice("font", Fonts.keys(), Fonts::index, Fonts::set, 0)
				.choice("gui_scale", GUI_SCALES,
					() -> Math.max(0, Math.min(4, LumiLib.cfg.guiScale)),
					v -> {
						LumiLib.cfg.guiScale = v;
						// Sofort umsetzen, nicht erst beim naechsten Oeffnen -
						// sonst klickt man und sieht nichts passieren.
						if (MinecraftClient.getInstance().currentScreen instanceof ScaledScreen s) {
							s.rescale();
						}
					}, 2)
				.choice("notice_corner", NOTICE_CORNERS,
					() -> Math.max(0, Math.min(3, LumiLib.cfg.noticeCorner)),
					v -> {
						LumiLib.cfg.noticeCorner = v;
						// Gleich zeigen, wo die Meldung landet.
						ServerToast.preview();
					}, 3)
				.toggle("animations",
					() -> LumiLib.cfg.animations,
					v -> LumiLib.cfg.animations = v, true)
				.intSlider("hub_sound_volume", 0, 100, 5,
					() -> LumiLib.cfg.hubSoundVolume,
					v -> {
						LumiLib.cfg.hubSoundVolume = v;
						HubSound.settingChanged();
					}, 50);

		// Teilen und Serverprofile: alles, was ueber LumiLib-Seiten laeuft.
		b.section("share")
			.action("share_export", Profiles::exportToClipboard)
			.action("share_import", Profiles::importFromClipboard)
			.action("profile_save", Profiles::saveForServer)
			.action("profile_delete", Profiles::deleteForServer);

		// Die Zeile entsteht gar nicht erst, wenn Mod Menu fehlt. Ein
		// Knopf, der nichts tun kann, ist schlimmer als keiner.
		if (FabricLoader.getInstance().isModLoaded("modmenu")) {
			b.section("tools").action("open_mod_menu", LumiLibClient::openModMenu);
		}
		return b.save(LumiLib::save).build();
	}

	/**
	 * Setzt die Palette nach dem, was in der Einstellung steht.
	 *
	 * Steht an einer Stelle und nicht an zweien: Beim Start und beim
	 * Umschalten muss dasselbe passieren, und die Shader-Pipelines haengen
	 * daran. Zwei Aufrufstellen, die auseinanderlaufen, waeren ein
	 * Fehlerbild, das man erst nach dem Neustart sieht.
	 */
	/** Werte der GUI-Groesse: Index = gespeicherte Zahl, 0 ist automatisch. */
	private static final String[] NOTICE_CORNERS = {"top_left", "top_right", "bottom_left", "bottom_right"};
	private static final String[] GUI_SCALES = {"auto", "1", "2", "3", "4"};

	private static void applyTheme() {
		Theme.apply(LumiLib.cfg.darkTheme ? Theme.Variant.DARK : Theme.Variant.LIGHT);
		Accent.apply();
		Fonts.apply();
	}

	/**
	 * Oeffnet Mod Menu mit dem Hub als Rueckweg.
	 *
	 * Der Verweis auf ModMenuUpdates steht im RUMPF, nicht im Kopf: So
	 * wird die Klasse erst angefasst, wenn jemand wirklich klickt - und
	 * ohne Mod Menu gibt es die Zeile ohnehin nicht.
	 */
	private static void openModMenu() {
		MinecraftClient mc = MinecraftClient.getInstance();
		mc.setScreen(ModMenuUpdates.screen(mc.currentScreen));
	}
}
