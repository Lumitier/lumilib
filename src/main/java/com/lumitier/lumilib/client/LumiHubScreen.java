package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;
import com.lumitier.lumilib.api.LumiLibApi;
import com.lumitier.lumilib.api.SettingsPage;
import com.lumitier.lumilib.api.LumiMod;
import net.fabricmc.loader.api.FabricLoader;
import com.lumitier.lumilib.client.gpu.Backdrop;
import com.lumitier.lumilib.client.gpu.Sdf;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.ScreenRect;
import net.minecraft.client.gui.PlayerSkinDrawer;
import net.minecraft.client.gui.screen.ConfirmLinkScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.util.DefaultSkinHelper;
import net.minecraft.entity.player.SkinTextures;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Der LumiLib-Hub: Uebersicht aller angemeldeten Mods.
 *
 * Masse stehen in {@link Metrics} und sind aus einer Referenzoberflaeche
 * abgemessen, nicht geschaetzt. Schriftgroessen in {@link Ui}.
 *
 * GELERNTE FALLEN, alle hier beruecksichtigt:
 *
 * 1. Screen.render zeichnet den Hintergrund NICHT - renderWithTooltip ruft
 *    vorher renderBackground auf, und das blurrt in der Welt nicht. Wer dort
 *    Milchglas will, ruft ctx.applyBlur() selbst auf.
 *
 * 2. Nur EINMAL pro Bild blurren. GuiRenderState wirft sonst hart.
 *
 * 3. Keine festen Pixelmasse fuer die Fenstergroesse - die logische
 *    Bildschirmbreite haengt an der GUI-Skalierung und liegt meist um 960.
 *
 * 4. Nine-Slice KACHELT die Raender, es streckt sie nicht. Texturen mit
 *    einem Verlauf ueber die Kante erzeugen dadurch Streifen.
 *
 * 5. Eingabesignaturen in 1.21.11: keyPressed(KeyInput),
 *    mouseClicked(Click, boolean).
 */
public class LumiHubScreen extends ScaledScreen implements LumiScreen {

	/** Wuerfel fuer Mods ohne eigenes Icon - GUI-Sprite, also ohne Pfad. */
	private static final Identifier ICON_MOD_DEFAULT =
		Identifier.of(LumiLib.MOD_ID, "mod_default");

	private final Screen parent;

	/**
	 * Ob der Oeffnungsklang fuer dieses Fenster schon gelaufen ist.
	 *
	 * Noetig, weil init() nicht nur beim Oeffnen laeuft, sondern auch
	 * bei JEDER Groessenaenderung des Spielfensters. Ohne diese Sperre
	 * ertoent der Klang beim Ziehen am Fensterrand im Dauerfeuer.
	 *
	 * Am Objekt und nicht statisch: Wer auf die Einstellungsseite einer
	 * Mod wechselt und zurueckkommt, landet auf DEMSELBEN Objekt - der
	 * Klang soll dabei nicht noch einmal kommen. Ein neuer Hub dagegen
	 * ist ein neues Objekt und bekommt seinen Klang.
	 */
	private boolean greeted;

	/** Fenster. */
	private int px, py, pw, ph;
	/** Sidebar-Karte. */
	private int sx, sy, sw, sh;
	/** Inhaltsbereich. */
	private int cx, cy, cw, ch;
	/** Kartenraster. */
	private int cols, colW, listTop, listBottom;

	/**
	 * Welche Seite rechts offen ist.
	 *
	 * null bedeutet die Uebersicht mit allen Karten. Sonst die Kennung
	 * der Mod, deren Seite gezeigt wird. Bewusst die KENNUNG und nicht
	 * das Objekt: Mods koennen sich waehrend der Sitzung anmelden, und
	 * ein gehaltenes Objekt wuerde dann veralten.
	 */
	private String selectedId;

	/** Lage des Knopfs auf der Mod-Seite, fuer den Klick. */
	private int settingsBtnX, settingsBtnY, settingsBtnW, settingsBtnH;
	private boolean settingsBtnShown;

	/** Lage der Update-Zeile - eine Quelle fuer Zeichnen und Klicken. */
	private int updatesRowY;
	private boolean updatesClickable;

	private int scroll;
	private int contentHeight;

	private final SearchField search = new SearchField();
	private List<HubEntry> visible = List.of();

	// ------------------------------------------------------------------
	// Kacheln der Uebersicht: Reiter, Sortierung (wie OneClient)
	// ------------------------------------------------------------------

	/**
	 * Offener Reiter und Sortierung. STATISCH: gilt fuer die ganze
	 * Spielsitzung - wer "Optik" gewaehlt hat, findet beim naechsten
	 * Oeffnen wieder "Optik" vor.
	 */
	private static String tab = "all";
	private static int sortMode;
	private static final String[] SORT_KEYS = {
		"lumilib.sort.recommended", "lumilib.sort.az", "lumilib.sort.za"
	};
	/** Was in der Uebersicht steht: Suche + Reiter + Sortierung. */
	private List<HubEntry> cards = List.of();
	private int tileCols, tileW, tileH;
	/** Klickflaechen der Reiter: x, y, w, h - in derselben Reihenfolge wie tabIds. */
	private final List<int[]> tabHits = new ArrayList<>();
	private final List<String> tabIds = new ArrayList<>();
	private int sortX, sortY, sortW, sortH;
	/** Klickflaeche des Sterns je Kachel (nur bei Mausberuehrung sichtbar). */
	private static final int STAR = 14;

	// ------------------------------------------------------------------
	// Bewegung (siehe Anim)
	// ------------------------------------------------------------------

	/** Wann der Hub aufging. 0 = noch nie gezeichnet. */
	private long openedAt;
	/** Wann Schliessen begann, sonst -1. Waehrenddessen nimmt der Hub nichts mehr an. */
	private long closingAt = -1L;
	/** Zeit seit dem letzten Bild, fuer alles, was auf ein Ziel zulaeuft. */
	private long lastFrame;
	private float frameDt = 16.0F;
	/** Welche Seite rechts steht - wechselt sie, faehrt die neue herein. */
	private String pageKey = "";
	private long pageAt;
	/**
	 * Hover-Stand je Zeile und Karte, nach Position in der Liste.
	 *
	 * Nach POSITION und nicht nach Mod: Ein Array fester Groesse kostet
	 * pro Bild nichts. Verschiebt sich die Liste, blendet eine Zeile eben
	 * einmal kurz falsch - das ist bei Hover keinem Auge einen Map-Eintrag
	 * pro Mod wert.
	 */
	private final float[] rowHover = new float[256];
	private final float[] rowShift = new float[256];
	private final float[] cardHover = new float[256];
	private float allModsHover;
	private float updatesHover;

	// ------------------------------------------------------------------
	// Ziehen in der Seitenleiste
	// ------------------------------------------------------------------

	/** Zeile, auf der die Maus gedrueckt wurde. Erst beim Loslassen klar: Klick oder Ziehen. */
	private String pressId;
	private int pressIndex;
	private int pressY;
	/** Abstand vom Zeilenanfang zum Griffpunkt, damit die Zeile nicht springt. */
	private int pressOffset;
	private boolean rowDragging;
	/** Ab so viel Bewegung ist es kein Klick mehr. */
	private static final int DRAG_SLOP = 4;

	// ------------------------------------------------------------------
	// Updates
	// ------------------------------------------------------------------

	/** Rechts steht die Update-Liste statt Uebersicht oder Mod-Seite. */
	private boolean showUpdates;
	private List<ModMenuUpdates.Item> updateItems = List.of();
	private long updatesFetchedAt;
	/** Lage der Knoepfe der Update-Seite, fuer Klicks. */
	private final int[] updBtnX = new int[64];
	private final int[] updBtnY = new int[64];
	private final int[] updBtnW = new int[64];
	private int updBtnCount;
	private int updMenuX, updMenuY, updMenuW;
	private boolean updMenuShown;

	public LumiHubScreen(Screen parent) {
		super(Text.translatable("lumilib.hub.title"));
		this.parent = parent;
	}

	// ------------------------------------------------------------------
	// Aufbau
	// ------------------------------------------------------------------

	@Override
	protected void init() {
		// ZUERST: legt width/height auf die eigene Groesse (siehe
		// ScaledScreen). Alles darunter rechnet damit.
		super.init();
		layoutLauncher();

		// Die Klangschleife startet nicht mehr hier, sondern in
		// HubSound.updateMusic - fuer jedes LumiLib-Fenster gleich.

		// Der Einzelklang ist NICHT idempotent, deshalb die Sperre. Er
		// laeuft gleichzeitig mit dem Start der Flaeche, nicht davor:
		// Seine zwei Sekunden verdecken deren Einblendung.
		if (!this.greeted) {
			this.greeted = true;
			HubSound.playOpen();
			this.openedAt = Anim.now();
		}

		// Spalten fuer die alten Karten (Updates-Seite) aus dem neuen Inhaltsbereich.
		this.cols = 3;
		this.colW = (cw - Metrics.CARD_GAP * 2) / 3;
		this.scroll = 0;
	}

	@Override
	public boolean shouldPause() {
		return false;
	}

	/** Der Hub bewegt nur seine Flaeche, nicht den ganzen Bildschirm - siehe renderScaled. */
	@Override
	protected boolean animatesItself() {
		return true;
	}

	@Override
	public void close() {
		// Zweites Escape waehrend des Schliessens: sofort weg. Wer zweimal
		// drueckt, will nicht auf eine Bewegung warten.
		if (this.closingAt >= 0L) {
			finishClose();
			return;
		}
		// Hier und nicht in removed(): removed() laeuft auch, wenn man
		// auf die Einstellungsseite einer Mod wechselt, und dort waere
		// ein Schliessklang falsch - geschlossen wird ja nichts. close()
		// ist der Weg nach draussen, ueber Escape oder den Zurueckknopf.
		HubSound.playClose();
		if (Anim.enabled()) {
			// Der eigentliche Wechsel kommt in renderScaled, wenn die
			// Bewegung durch ist.
			this.closingAt = Anim.now();
			return;
		}
		finishClose();
	}

	private void finishClose() {
		this.closingAt = -1L;
		if (this.client != null) {
			this.client.setScreen(this.parent);
		}
	}

	// Kein removed() mehr, das den Hintergrundton stoppt: Das macht jetzt
	// HubSound.updateMusic jeden Tick anhand dessen, was wirklich auf dem
	// Bildschirm ist. Der Hub selbst muss dafuer nichts tun - und wer von
	// hier in den Item-Waehler oder ins Resource Pack Studio geht, hoert
	// die Schleife einfach weiter.

	private List<HubEntry> filtered() {
		List<HubEntry> all = HubEntry.all();
		String q = this.search.text().trim().toLowerCase(Locale.ROOT);
		if (q.isEmpty()) {
			return all;
		}
		List<HubEntry> out = new ArrayList<>();
		for (HubEntry e : all) {
			if (e.name().getString().toLowerCase(Locale.ROOT).contains(q)
				|| e.id().toLowerCase(Locale.ROOT).contains(q)) {
				out.add(e);
			}
		}
		return out;
	}

	// ------------------------------------------------------------------
	// Zeichnen
	// ------------------------------------------------------------------

	@Override
	protected void renderScaled(DrawContext ctx, int mouseX, int mouseY, float delta) {
		// ZUERST, vor allem anderen: Der Bildschirm wird kopiert, solange
		// nur die Welt darauf ist. Danach zeichnet der Hub darueber, und
		// die Glasflaeche liest in dieser Kopie nach, was hinter ihr
		// liegt. Spaeter kopiert waere der Hub mit drauf - Glas, das
		// sich selbst bricht.
		Backdrop.capture();

		long now = Anim.now();
		this.frameDt = this.lastFrame == 0L ? 16.0F : Math.min(100.0F, now - this.lastFrame);
		this.lastFrame = now;

		// Schliessen fertig? Dann jetzt wechseln und nichts mehr zeichnen -
		// ein letztes Bild des Hubs ueber dem naechsten Bildschirm waere ein
		// sichtbares Flackern.
		if (this.closingAt >= 0L && Anim.progress(this.closingAt, Anim.CLOSE_MS) >= 1.0F) {
			finishClose();
			return;
		}

		this.visible = filtered();
		this.cards = tabbed(this.visible);
		this.lastMouseY = mouseY;
		updateDrag(mouseX);
		updateRowDrag(mouseY);

		// WIE WEIT DER HUB DA IST: 0 = weg, 1 = ganz da. Oeffnen und
		// Schliessen sind dieselbe Bewegung in zwei Richtungen.
		float in = Anim.easeOut(Anim.progress(this.openedAt, Anim.OPEN_MS));
		float out = this.closingAt >= 0L
			? Anim.easeIn(Anim.progress(this.closingAt, Anim.CLOSE_MS)) : 0.0F;
		float shown = in * (1.0F - out);

		maybeBlur(ctx);
		ctx.fill(0, 0, this.width, this.height, Anim.alpha(Theme.SCRIM, shown));

		// Die Flaeche waechst aus 96 % und kommt 8 Pixel von unten. Mehr
		// nicht: Bei mehr Weg wirkt ein Menue verspielt, bei weniger sieht
		// man nichts. Skaliert um die Mitte der Flaeche, nicht um die Ecke -
		// sonst zieht sie nach links oben.
		var pose = ctx.getMatrices();
		pose.pushMatrix();
		if (shown < 1.0F) {
			float k = 0.96F + 0.04F * shown;
			float mx = px + pw / 2.0F;
			float my = py + ph / 2.0F;
			pose.translate(mx, my + (1.0F - shown) * 8.0F);
			pose.scale(k, k);
			pose.translate(-mx, -my);
		}
		try {
			renderPanel(ctx, mouseX, mouseY);
		} finally {
			pose.popMatrix();
		}
	}

	/**
	 * Milchglas, hoechstens einmal pro Bild.
	 *
	 * Im Hauptmenue hat Vanilla in renderBackground bereits geblurrt; in der
	 * Welt nicht. Das try/catch faengt den Fall, dass eine fremde Mod im
	 * selben Bild schneller war - Unschaerfe ist Optik und darf niemandem
	 * das Spiel abschiessen.
	 */
	private void maybeBlur(DrawContext ctx) {
		if (this.client == null || this.client.world == null) {
			return;
		}
		try {
			ctx.applyBlur();
		} catch (IllegalStateException ignored) {
		}
	}

	private int sessionBlockHeight() {
		// ACCOUNT_H, nicht HEAD. Gezeichnet wird die Kontozeile mit
		// ACCOUNT_H; stuende hier weiter HEAD, laegen alle Klickbereiche
		// der Mod-Zeilen acht Pixel ueber dem, was man sieht.
		return LumiLib.cfg.showSession ? (Metrics.ACCOUNT_H + 10 + 9) : 0;
	}

	/**
	 * Zahl der Mods mit Update, oder 0 wenn nicht feststellbar.
	 *
	 * Die Abfrage von Mod Menu liegt in ModMenuUpdates - einer eigenen
	 * Klasse, die nur angefasst wird, wenn Mod Menu geladen ist. Stuende
	 * der Verweis hier direkt, koennte dieser Bildschirm ohne Mod Menu
	 * nicht einmal geoeffnet werden.
	 *
	 * Der Fang um Throwable ist Absicht: Mod Menu ist fremder Code mit
	 * eigenem Versionsrhythmus. Aendert sich dort etwas, soll der Hub eine
	 * Zeile weniger anzeigen und nicht abstuerzen.
	 */
	private int updateCount() {
		if (!FabricLoader.getInstance().isModLoaded("modmenu")) {
			return 0;
		}
		try {
			return ModMenuUpdates.count();
		} catch (Throwable t) {
			return 0;
		}
	}

	/** Hoehe des Fussblocks - wie der Kontoblock oben. */
	private int footerHeight() {
		return Math.max(Metrics.ACCOUNT_H,
			Math.max(Metrics.HEAD, Ui.advance(Ui.BODY_H, Ui.BODY_D, 2) + Ui.SMALL_H));
	}

	/**
	 * Unterkante der Mod-Liste - EINE Quelle fuer Zeichnen und Klicken.
	 *
	 * Muss den Fussblock mitrechnen, sonst laufen Mod-Zeilen darunter
	 * durch und man klickt auf etwas, das verdeckt ist.
	 */
	private int sidebarListBottom() {
		return sy + sh - Metrics.PAD - footerHeight() - 14;
	}

	/** Y des All-Mods-Knopfs. */
	private int allModsRowY() {
		return sidebarModsTop();
	}

	/** Y der ersten Mod-Zeile, unterhalb des All-Mods-Knopfs. */
	/** Y des Trennstrichs unter dem All-Mods-Knopf. */
	private int allModsDividerY() {
		return allModsRowY() + Metrics.ROW_H + 4;
	}

	private int modRowsTop() {
		// Trennstrich dazwischen, nicht nur Abstand.
		//
		// Mehr Luft allein reicht nicht - der Knopf sah weiter wie die
		// erste Mod der Liste aus, nur mit groesserem Abstand. Die
		// Sidebar trennt ihre Bloecke ohnehin ueberall mit einer Linie:
		// Kontoblock, Updates, Fussblock. Der gleiche Strich macht hier
		// sofort klar, dass "All Mods" UEBER der Liste steht.
		return allModsDividerY() + 9;
	}

	/**
	 * Eine Zeile der Navigation - Symbol, Beschriftung, Zustand.
	 *
	 * EINE Stelle fuer alle Zeilen, damit Auswahl und Mausberuehrung
	 * ueberall gleich aussehen. Die Klickbereiche kommen aus denselben
	 * Y-Werten, nicht aus einer zweiten Rechnung.
	 */
	private void drawNavRow(DrawContext ctx, int x, int y, int w,
	                        int mouseX, int mouseY, boolean selected,
	                        Identifier icon, HubEntry entry, String label,
	                        boolean boldLabel, boolean dimmed, boolean header,
	                        float hoverAmt) {
		boolean hover = Draw.inside(mouseX, mouseY, x - 4, y, w + 8, Metrics.ROW_H);
		if (selected) {
			Surface.row(ctx, x - 4, y, w + 8, Metrics.ROW_H, Theme.ROW_SELECTED);
			// Ein Hauch Akzent ueber der Auswahl - dieselbe Farbe wie die
			// Schalter rechts.
			Surface.row(ctx, x - 4, y, w + 8, Metrics.ROW_H, Theme.ACCENT_SOFT);
		} else if (hoverAmt > 0.01F) {
			// Blendet ein und aus statt umzuschalten. Faehrt man schnell
			// ueber die Liste, zieht ein kurzer Schweif mit - so sieht man,
			// wo die Maus war.
			Surface.row(ctx, x - 4, y, w + 8, Metrics.ROW_H,
				Anim.alpha(Theme.ROW_HOVER, hoverAmt));
		}
		// Symbol auf die SICHTBARE Mitte der Beschriftung, nicht auf die
		// Mitte der Zeile.
		int mid = y + Metrics.ROW_H / 2;
		int isz = Metrics.ROW_ICON;

		// REIHENFOLGE: erst der Text, dann das Symbol darauf.
		//
		// Der Text bekommt die Mitte der Zeile, gemessen am Versalblock -
		// das ist die Schreiblinie, die ALLE Zeilen der Liste teilen.
		// Das Symbol richtet sich danach, nicht umgekehrt.
		int lineY = header
			? mid
			: Ui.lineCentreIn(y, Metrics.ROW_H, Ui.BODY_H, Ui.BODY_D,
				Ui.TOP_BODY, boldLabel);

		// Die Kachel auf die Mitte des VERSALBLOCKS - dann ragt sie oben
		// und unten gleich weit ueber den Text hinaus. Ungleiche
		// Ueberstaende sind das, was man als "sitzt zu hoch" oder "zu
		// tief" liest.
		//
		// UND ZWAR MIT HALBEM PIXEL:
		// Die richtige Stelle liegt bei 12,5 Pixeln Schrift auf einem
		// halben Pixel. Ein ganzzahliges Runden hiesse hier, genau diesen
		// halben Pixel danebenzuliegen - zu beiden Seiten gleich weit,
		// deshalb half auch jedes Verschieben um eins nichts, es kippte
		// nur die Richtung. Der Rest wird darum ueber die Matrix
		// geschoben. Der Kasten wird ohnehin kantengeglaettet gezeichnet,
		// das kostet also keine Schaerfe, die es vorher gab.
		float iconYf = header
			? mid - isz / 2.0F
			: Ui.capBlockCentreOf(lineY, Ui.BODY_H, Ui.BODY_D,
				Ui.TOP_BODY, boldLabel) - isz / 2.0F;
		int iconY = (int) Math.floor(iconYf);
		float iconFrac = iconYf - iconY;

		if (entry != null || icon != null) {
			var pose = ctx.getMatrices();
			pose.pushMatrix();
			pose.translate(0.0F, iconFrac);
			if (entry != null) {
				drawModIcon(ctx, entry, x, iconY, isz);
			} else {
				Surface.icon(ctx, icon, x, iconY, isz, Theme.TEXT_MUTED);
			}
			pose.popMatrix();
		}
		// Fehlende Mods ausgegraut - sie sind anklickbar, aber sichtbar
		// nicht dasselbe wie die laufenden.
		// Gewaehlte Zeile NICHT schwarz: Die helle Flaeche dahinter zeigt
		// schon, was offen ist. Schwarz neben lauter Grau wirkte wie ein
		// Fehler.
		int textColour = dimmed ? Theme.TEXT_FAINT : Theme.TEXT_MUTED;

		// Nur Mod-Zeilen lassen sich anpinnen. "All Mods" und der
		// Aktualisierungs-Knopf sind Navigation, keine Mods.
		boolean pinnable = entry != null;
		boolean pinned = pinnable && LumiLib.cfg.pinned.contains(entry.id());

		int room = w - isz - Metrics.ROW_ICON_GAP
			- (pinnable ? Metrics.PIN_SLOT : 0);
		String shown = boldLabel
			? Ui.fitBold(this.textRenderer, label, room)
			: Ui.fit(this.textRenderer, label, room);
		Text drawn = boldLabel ? Ui.bold(shown) : Ui.text(shown);
		int tx = x + isz + Metrics.ROW_ICON_GAP;

		// ZWEI REGELN, UND DAS IST ABSICHT:
		//
		// Die Mod-Liste bekommt eine gemeinsame Schreiblinie. Wuerde dort
		// jede Zeile nach ihrer eigenen Tinte gemittet, saesse "Perpetual
		// Snow" wegen des p knapp zwei Pixel tiefer als "LumiLib" - in
		// einer Liste untereinander sieht man das sofort.
		//
		// "All Mods" steht allein zwischen zwei Trennstrichen und muss mit
		// nichts fluchten. Dort zaehlt nur, dass oben und unten gleich
		// viel Luft bleibt - gemessen sass es sonst 0,98 Pixel zu hoch.
		if (header) {
			Ui.drawCenteredIn(ctx, this.textRenderer, drawn, tx,
				y, Metrics.ROW_H, Ui.BODY_H, Ui.BODY_D, Ui.TOP_BODY, textColour);
		} else {
			Ui.drawCenteredLine(ctx, this.textRenderer, drawn, tx, lineY,
				Ui.BODY_H, Ui.BODY_D, Ui.TOP_BODY, textColour);
		}

		// STECKNADEL.
		//
		// Angepinnt: immer sichtbar, sonst waere nicht zu erkennen, warum
		// eine Mod oben steht. Nicht angepinnt: nur unter der Maus oder bei
		// Auswahl - sonst haette jede Zeile ein Zeichen, das nichts sagt.
		if (pinnable && (pinned || hover || selected)) {
			int pxi = pinX(x, w);
			boolean overPin = Draw.inside(mouseX, mouseY,
				pxi - 3, y, Metrics.PIN + 6, Metrics.ROW_H);
			// Auf einer ausgegrauten Zeile darf die Nadel nicht dunkler sein
			// als der Mod-Name daneben - sonst zieht das Symbol den Blick
			// auf eine Mod, die gar nicht installiert ist.
			int pinColour = dimmed
				? (overPin ? Theme.TEXT_MUTED : Theme.TEXT_FAINT)
				: pinned
					? (overPin ? Theme.TEXT_MUTED : Theme.TEXT)
					: (overPin ? Theme.TEXT : Theme.TEXT_FAINT);
			Surface.icon(ctx, Identifier.of(LumiLib.MOD_ID, "pin"),
				pxi, mid - Metrics.PIN / 2, Metrics.PIN, pinColour);
		}
	}

	// ------------------------------------------------------------------
	// Ziehen in der Seitenleiste
	// ------------------------------------------------------------------

	/** Keine Zeile in der Hand - dann gilt Hover wie immer. */
	private boolean rowPressFree() {
		return !this.rowDragging;
	}

	/**
	 * Wie viele Zeilen oben angepinnt sind.
	 *
	 * Die Sortierung stellt alle Angepinnten nach vorn, also reicht es,
	 * von oben zu zaehlen, bis die erste nicht angepinnte kommt.
	 */
	private int pinnedCount() {
		int k = 0;
		for (HubEntry e : this.visible) {
			if (!LumiLib.cfg.pinned.contains(e.id())) {
				break;
			}
			k++;
		}
		return k;
	}

	/** Wie viele Mod-Zeilen in die Seitenleiste passen. */
	private int fittingRows() {
		int fit = (sidebarListBottom() - modRowsTop()) / Metrics.ROW_H;
		return Math.min(this.visible.size(), Math.max(0, fit));
	}

	/**
	 * Erste und letzte Position der Gruppe von Zeile i.
	 *
	 * ZWEI GRUPPEN, und gezogen wird nur innerhalb: Angepinnte bleiben
	 * oben, der Rest darunter. Sonst hiesse "angepinnt" nichts mehr - eine
	 * Mod koennte darueber stehen, ohne angepinnt zu sein.
	 */
	private int groupStart(int i) {
		int k = pinnedCount();
		return i < k ? 0 : k;
	}

	private int groupEnd(int i) {
		int k = pinnedCount();
		return i < k ? k - 1 : fittingRows() - 1;
	}

	/** Oberkante der gezogenen Zeile, festgehalten in ihrer Gruppe. */
	private int dragRowY(int mouseY, int top, int limit) {
		int lo = top + groupStart(this.pressIndex) * Metrics.ROW_H;
		int hi = top + groupEnd(this.pressIndex) * Metrics.ROW_H;
		int y = mouseY - this.pressOffset;
		return Math.max(lo, Math.min(hi, y));
	}

	/** Wohin die gezogene Zeile fiele, wenn man jetzt losliesse. */
	private int dropIndex(int mouseY) {
		int top = modRowsTop();
		int gy = dragRowY(mouseY, top, 0);
		int idx = Math.round((gy - top) / (float) Metrics.ROW_H);
		return Math.max(groupStart(this.pressIndex), Math.min(groupEnd(this.pressIndex), idx));
	}

	/**
	 * Entscheidet jedes Bild, ob aus einem Druck ein Ziehen wird.
	 *
	 * Erst nach DRAG_SLOP Pixeln: Eine Hand zittert beim Klicken, und ein
	 * Klick, der versehentlich ein Ziehen wird, oeffnet die Mod nicht.
	 * Losgelassen ausserhalb des Fensters kommt kein Ereignis an - deshalb
	 * fragt diese Stelle die Maustaste selbst ab.
	 */
	private void updateRowDrag(int mouseY) {
		if (this.pressId == null) {
			return;
		}
		if (!mouseDown()) {
			releaseRow(mouseY);
			return;
		}
		if (!this.rowDragging && Math.abs(mouseY - this.pressY) > DRAG_SLOP && canDragRows()) {
			this.rowDragging = true;
		}
	}

	/**
	 * Ziehen geht nur ohne Suche: Gefiltert fehlen Zeilen, und dann waere
	 * unklar, wohin die verschobene Mod in der vollen Liste gehoert.
	 */
	private boolean canDragRows() {
		if (!this.search.text().trim().isEmpty()) {
			return false;
		}
		int i = this.pressIndex;
		return i >= 0 && i < fittingRows() && groupEnd(i) > groupStart(i);
	}

	/** Maus los: entweder war es ein Klick (Mod oeffnen) oder ein Ziehen. */
	private void releaseRow(int mouseY) {
		String id = this.pressId;
		boolean dragged = this.rowDragging;
		int from = this.pressIndex;
		int to = dragged ? dropIndex(mouseY) : from;
		this.pressId = null;
		this.rowDragging = false;
		if (id == null) {
			return;
		}
		if (!dragged) {
			this.selectedId = id;
			this.showUpdates = false;
			// Oben anfangen. Ohne das uebernimmt die neue Seite
			// den Rollstand der Uebersicht und startet mittendrin.
			this.scroll = 0;
			return;
		}
		if (to != from) {
			commitOrder(from, to);
		}
		// Die Zeilen stehen jetzt schon da, wo sie hin sollten. Liefe der
		// Versatz weiter, glitten sie erst zurueck und dann wieder hin.
		java.util.Arrays.fill(this.rowShift, 0.0F);
	}

	/** Neue Reihenfolge speichern - fuer die Gruppe, in der gezogen wurde. */
	private void commitOrder(int from, int to) {
		int k = pinnedCount();
		boolean pinnedGroup = from < k;
		int gs = pinnedGroup ? 0 : k;
		int ge = pinnedGroup ? k : this.visible.size();

		List<String> ids = new ArrayList<>();
		for (int i = gs; i < ge; i++) {
			ids.add(this.visible.get(i).id());
		}
		String moved = ids.remove(from - gs);
		ids.add(Math.max(0, Math.min(ids.size(), to - gs)), moved);

		// Was gerade nicht sichtbar ist (etwa ausgeblendete fehlende Mods),
		// behaelt seinen Platz hinten in der Liste, statt verloren zu gehen.
		List<String> old = pinnedGroup ? LumiLib.cfg.pinned : LumiLib.cfg.order;
		for (String id : old) {
			if (!ids.contains(id)) {
				ids.add(id);
			}
		}
		if (pinnedGroup) {
			LumiLib.cfg.pinned = ids;
		} else {
			LumiLib.cfg.order = ids;
		}
		LumiLib.save();
	}

	/**
	 * X der Stecknadel - EINE Quelle fuer Zeichnen und Klicken.
	 *
	 * Steht hier und nicht zweimal im Code, weil genau dort frueher schon
	 * Zeichnung und Klickbereich auseinandergelaufen sind.
	 */
	private static int pinX(int x, int w) {
		return x + w - Metrics.PIN;
	}

	/** Anpinnen oder loesen, sofort gespeichert. */
	private void togglePin(String modId) {
		if (!LumiLib.cfg.pinned.remove(modId)) {
			LumiLib.cfg.pinned.add(modId);
		}
		LumiLib.save();
	}

	/** Y der ersten Mod-Zeile - EINE Quelle fuer Zeichnen und Klicken. */
	private int sidebarModsTop() {
		// OHNE SECTION_H. Die zwanzig Pixel hielten frueher Platz fuer die
		// Beschriftung "MODS" ueber der Liste frei. Die ist jetzt ein
		// Knopf, also stand der Platz unbegruendet als Luecke herum - in
		// der Vorschau sofort zu sehen gewesen.
		return sy + Metrics.PAD
			+ sessionBlockHeight()
			+ Metrics.ROW_H + 9;
	}

	private void renderSidebar(DrawContext ctx, int mouseX, int mouseY) {
		int x = sx + Metrics.PAD;
		int w = sw - Metrics.PAD * 2;
		int y = sy + Metrics.PAD;

		if (LumiLib.cfg.showSession) {
			int h = Metrics.HEAD;
			int tx0 = x + h + 8;

			// GEMEINSAME MITTELLINIE fuer Kopf und Textblock. Feste Versaetze
			// gehen nie auf, weil jede Schriftgroesse eine andere Zeilenhoehe
			// hat - das war die Ursache fast aller Fehlstellungen im ersten
			// Entwurf.
			// Zeilenabstand MIT Unterlaenge - siehe Ui.BODY_D. Ohne sie lief
			// die Statuszeile in das y von "Player314".
			int blockH = Ui.advance(Ui.BODY_H, Ui.BODY_D, 2) + Ui.SMALL_H;
			int rowH = Math.max(Metrics.ACCOUNT_H, Math.max(h, blockH));
			int rowMid = y + rowH / 2;

			PlayerSkinDrawer.draw(ctx, sessionSkin(), x, rowMid - h / 2, h);

			// EINE Zeile, auf dieselbe Mittellinie wie der Kopf.
			//
			// Die Statuszeile ist raus. Sie hat nichts gezeigt, was man
			// nicht ohnehin weiss - und zwei Zeilen neben einem 22 Pixel
			// hohen Kopf wirken gedraengt. Mittig zu zentrieren geht nur
			// bei einer Zeile sauber auf.
			Ui.drawCenteredLine(ctx, this.textRenderer,
				Ui.bold(Ui.fitBold(this.textRenderer, LumiLib.sessionName(), w - h - 8)),
				tx0, rowMid, Ui.BODY_H, Ui.BODY_D, Ui.TOP_BODY, Theme.TEXT);

			y += rowH + 10;
			Draw.hLine(ctx, x, y, w, Theme.DIVIDER);
			y += 9;
		}

		// UPDATE-ZEILE
		//
		// Vorher stand hier fest "Updates via Mod Menu" - eine Beschriftung
		// ohne Funktion. Jetzt wird wirklich gezaehlt. Die Zahl kommt von
		// Mod Menus eigener Pruefung, die beim Start ohnehin laeuft; eine
		// zweite eigene Abfrage waere nur unnoetiger Netzverkehr.
		int updates = updateCount();
		this.updatesRowY = y;
		// Klickbar, sobald Mod Menu da ist - auch ohne Updates. Dann sagt
		// die Seite eben, dass alles aktuell ist. Vorher war die Zeile bei
		// null tot, und man wusste nicht, ob ueberhaupt geprueft wurde.
		this.updatesClickable = FabricLoader.getInstance().isModLoaded("modmenu");

		boolean updHover = this.updatesClickable && this.rowPressFree()
			&& mouseX >= x - 4 && mouseX < x + w + 4
			&& mouseY >= y && mouseY < y + Metrics.ROW_H;
		this.updatesHover = Anim.approach(this.updatesHover, updHover ? 1.0F : 0.0F,
			this.frameDt, Anim.HOVER_MS);
		if (this.showUpdates) {
			Surface.row(ctx, x - 4, y, w + 8, Metrics.ROW_H, Theme.ROW_SELECTED);
			Surface.row(ctx, x - 4, y, w + 8, Metrics.ROW_H, Theme.ACCENT_SOFT);
		} else if (this.updatesHover > 0.01F) {
			Surface.row(ctx, x - 4, y, w + 8, Metrics.ROW_H,
				Anim.alpha(Theme.ROW_HOVER, this.updatesHover));
		}

		Text label;
		int colour;
		if (updates > 0) {
			label = Text.translatable(updates == 1
				? "lumilib.updates.one" : "lumilib.updates.many", updates);
			colour = updHover ? Theme.TEXT : Theme.TEXT_MUTED;
		} else {
			label = Text.translatable("lumilib.updates.none");
			colour = updHover ? Theme.TEXT_MUTED : Theme.TEXT_FAINT;
		}
		Ui.drawTop(ctx, this.textRenderer, Ui.of(label),
			x, y + 3, Ui.TOP_BODY, this.showUpdates ? Theme.TEXT : colour);

		if (updates > 0) {
			// Punkt rechts aussen statt eines Pfeils - ein Pfeil sieht nach
			// Aufklappen aus, hier wird aber ein anderer Bildschirm geoeffnet.
			// Gerechnet statt als Bild: Draw.dot geht ueber dieselbe
			// Abstandsfunktion wie die Flaechen. Ein 4 Pixel grosses PNG
			// war bei GUI-Skalierung 3 ein Quadrat mit abgeschnittenen
			// Ecken, kein Punkt.
			// Mitte der Kleinbuchstaben, nicht der Versalhoehe - die Zeile
			// besteht fast nur aus Kleinbuchstaben, daran misst das Auge.
			Draw.dot(ctx, x + w - 3, y + 3 + Ui.BODY_H - 3, 2, Theme.OK);
		}

		y += Metrics.ROW_H + 4;
		Draw.hLine(ctx, x, y, w, Theme.DIVIDER);

		// ALL-MODS-KNOPF statt der frueheren Beschriftung "MODS".
		//
		// Vorher stand dort ein totes Woertchen. Jetzt ist es der Weg
		// zurueck zur Uebersicht - und die Sidebar wird damit zu dem,
		// was sie ohnehin aussah: eine Navigation.
		y = allModsRowY();
		boolean allHover = rowPressFree()
			&& Draw.inside(mouseX, mouseY, x - 4, y, w + 8, Metrics.ROW_H);
		this.allModsHover = Anim.approach(this.allModsHover, allHover ? 1.0F : 0.0F,
			this.frameDt, Anim.HOVER_MS);
		drawNavRow(ctx, x, y, w, mouseX, mouseY, selectedId == null && !showUpdates,
			Identifier.of(LumiLib.MOD_ID, "loader"), null,
			Text.translatable("lumilib.content.all_mods").getString(),
			true, false, true, this.allModsHover);
		Draw.hLine(ctx, x, allModsDividerY(), w, Theme.DIVIDER);

		y = modRowsTop();
		int limit = sidebarListBottom();
		int top = y;

		// ZIEHEN: Die gezogene Zeile haengt an der Maus, die anderen ihrer
		// Gruppe ruecken zur Seite, wohin sie fallen wuerde. Gezeichnet
		// wird sie zuletzt, damit sie ueber allem liegt.
		int from = this.rowDragging ? this.pressIndex : -1;
		int to = this.rowDragging ? dropIndex(mouseY) : -1;
		HubEntry dragged = from >= 0 && from < visible.size() ? visible.get(from) : null;

		int n = Math.min(visible.size(), this.rowHover.length);
		for (int i = 0; i < n; i++) {
			HubEntry e = visible.get(i);
			if (y + Metrics.ROW_H > limit) {
				break;
			}
			float shiftTarget = 0.0F;
			if (dragged != null && i != from) {
				if (from < to && i > from && i <= to) {
					shiftTarget = -Metrics.ROW_H;
				} else if (from > to && i < from && i >= to) {
					shiftTarget = Metrics.ROW_H;
				}
			}
			this.rowShift[i] = Anim.approach(this.rowShift[i], shiftTarget,
				this.frameDt, Anim.SLIDE_MS);
			int ry = y + Math.round(this.rowShift[i]);

			boolean hover = dragged == null && rowPressFree()
				&& Draw.inside(mouseX, mouseY, x - 4, y, w + 8, Metrics.ROW_H);
			this.rowHover[i] = Anim.approach(this.rowHover[i], hover ? 1.0F : 0.0F,
				this.frameDt, Anim.HOVER_MS);

			if (i != from) {
				drawNavRow(ctx, x, ry, w, mouseX, mouseY,
					!showUpdates && e.id().equals(selectedId), null, e, e.name().getString(),
					false, e.state() == HubEntry.State.MISSING, false, this.rowHover[i]);
			}
			y += Metrics.ROW_H;
		}

		if (dragged != null) {
			int gy = dragRowY(mouseY, top, limit);
			// Angehoben: Schatten darunter, Auswahlfarbe dahinter. So ist
			// klar, welche Zeile man gerade in der Hand hat.
			Surface.shadowCard(ctx, x - 4, gy, w + 8, Metrics.ROW_H, 4, 2, Theme.SHADOW_CARD);
			drawNavRow(ctx, x, gy, w, -1, -1, true, null, dragged,
				dragged.name().getString(), false,
				dragged.state() == HubEntry.State.MISSING, false, 0.0F);
		}

		if (visible.isEmpty()) {
			Ui.drawTop(ctx, this.textRenderer,
				Ui.text(Ui.fit(this.textRenderer,
					Text.translatable("lumilib.sidebar.empty").getString(), w)),
				x, y + 4, Ui.TOP_BODY, Theme.TEXT_FAINT);
		}

		// FUSSBLOCK - gleicher Aufbau wie der Kontoblock oben: Symbol links,
		// zwei Zeilen rechts. Dadurch rahmen beide Bloecke die Mod-Liste
		// symmetrisch ein, statt dass unten eine einsame Zeile steht.
		int blockH = Ui.advance(Ui.BODY_H, Ui.BODY_D, 2) + Ui.SMALL_H + Ui.SMALL_D;
		int rowH = footerHeight();
		int fy = sy + sh - Metrics.PAD - rowH;
		// ZEHN, nicht neun. Der Kontoblock oben setzt seinen Trennstrich
		// mit zehn Abstand; mit neun stand das Fussymbol 13 Pixel unter
		// dem Strich, aber 14 ueber der Sidebar-Unterkante. Ein Pixel
		// Unterschied - sichtbar genug, um zu stoeren.
		Draw.hLine(ctx, x, fy - 10, w, Theme.DIVIDER);

		int mid = fy + rowH / 2;
		int iy = mid - Metrics.HEAD / 2;
		Identifier loaderTex = LoaderIcon.get();
		if (loaderTex != null) {
			// Echtes Laderlogo, in Originalfarbe - nicht eingefaerbt,
			// aber mit runden Ecken wie die Mod-Icons.
			if (!Sdf.roundedTexture(ctx, loaderTex, x, iy,
					Metrics.HEAD, Metrics.HEAD, 6, -1)) {
				ctx.drawTexture(RenderPipelines.GUI_TEXTURED, loaderTex,
					x, iy, 0.0F, 0.0F, Metrics.HEAD, Metrics.HEAD,
					Metrics.HEAD, Metrics.HEAD);
			}
		} else {
			Surface.icon(ctx, Identifier.of(LumiLib.MOD_ID, "loader"),
				x, iy, Metrics.HEAD, Theme.TEXT_MUTED);
		}

		int tx = x + Metrics.HEAD + 8;
		int tTop = mid - blockH / 2;
		Ui.drawTop(ctx, this.textRenderer,
			Ui.bold("Fabric " + LumiLib.minecraftVersion()),
			tx, tTop, Ui.TOP_BODY, Theme.TEXT);
		Ui.drawTop(ctx, this.textRenderer,
			Ui.small("LumiLib " + LumiLib.version()),
			tx, tTop + Ui.advance(Ui.BODY_H, Ui.BODY_D, 2),
			Ui.TOP_SMALL, Theme.TEXT_FAINT);
	}

	private void renderContent(DrawContext ctx, int mouseX, int mouseY) {
		// SEITENWECHSEL: Die neue Seite faehrt 10 Pixel von rechts herein.
		// Wenig Weg, kurz - genug, damit man sieht, dass etwas Neues kam,
		// zu wenig, um beim schnellen Durchklicken zu stoeren.
		// Auch eine aufgeschlagene Unterseite (etwa eine Regel in Item Drop
		// Tweaks) ist ein Seitenwechsel und faehrt herein.
		String key = this.showUpdates ? "#updates"
			: (this.selectedId == null ? "" : this.selectedId + "/" + SettingsList.subPage());
		if (!key.equals(this.pageKey)) {
			this.pageKey = key;
			this.pageAt = Anim.now();
		}
		float pg = Anim.easeOut(Anim.progress(this.pageAt, Anim.PAGE_MS));
		var pose = ctx.getMatrices();
		pose.pushMatrix();
		pose.translate((1.0F - pg) * 10.0F, 0.0F);
		try {
			renderContentInner(ctx, mouseX, mouseY);
		} finally {
			pose.popMatrix();
		}
	}

	private void renderContentInner(DrawContext ctx, int mouseX, int mouseY) {
		renderHeaderNav(ctx, mouseX, mouseY);
		this.settingsBtnShown = false;
		this.updMenuShown = false;
		this.updBtnCount = 0;
		if (this.showUpdates) {
			this.search.setFocused(false);
			this.pageSearch.setFocused(false);
			renderUpdates(ctx, mouseX, mouseY);
			return;
		}
		HubEntry open = selected();
		// Auf einer Mod-Seite gibt es kein Suchfeld - dann auch keinen
		// Fokus, sonst frisst es weiter Tastendruecke.
		if (open != null) {
			this.search.setFocused(false);
		} else {
			// Umgekehrt genauso: Das Suchfeld der Mod-Seite darf auf der
			// Uebersicht keine Tasten mehr abfangen.
			this.pageSearch.setFocused(false);
		}
		if (open != null) {
			renderModPage(ctx, open, mouseX, mouseY);
			return;
		}
		renderOverview(ctx, mouseX, mouseY);
	}

	/**
	 * Die Update-Seite: welche Mod, welche Version jetzt, welche neu.
	 *
	 * DIE ZAHLEN KOMMEN VON MOD MENU. Es prueft beim Start auf Modrinth;
	 * eine zweite eigene Abfrage waere nur doppelter Netzverkehr. Ohne Mod
	 * Menu gibt es die Seite nicht - die Zeile in der Seitenleiste ist dann
	 * nicht anklickbar.
	 *
	 * Neu geholt alle zwei Sekunden, nicht jedes Bild: Mod Menu traegt seine
	 * Ergebnisse nach und nach ein, waehrend die Seite offen ist.
	 */
	private void renderUpdates(DrawContext ctx, int mouseX, int mouseY) {
		long now = Anim.now();
		if (now - this.updatesFetchedAt > 2000L) {
			this.updatesFetchedAt = now;
			try {
				this.updateItems = ModMenuUpdates.list();
			} catch (Throwable t) {
				this.updateItems = List.of();
			}
		}

		int headY = cy + 6;
		Ui.drawTop(ctx, this.textRenderer,
			Ui.titleOf(Text.translatable("lumilib.updates.title")), titleX(), headY,
			Ui.TOP_TITLE, Theme.TEXT);

		// Rechts oben: der Weg zu Mod Menu, fuer alles, was diese Seite
		// nicht kann - Changelogs, Filter, Updates abschalten.
		String menuLabel = Text.translatable("lumilib.updates.open_mod_menu").getString();
		int bw = Ui.widthBold(this.textRenderer, menuLabel) + 28;
		int bh = 22;
		int bx = headerRight() - bw;
		int by = cy + (Metrics.TITLE_H - bh) / 2;
		boolean overMenu = Draw.inside(mouseX, mouseY, bx, by, bw, bh);
		int menuFill = overMenu ? Theme.CARD_HOVER : Theme.CARD;
		if (!Surface.glassCard(ctx, bx, by, bw, bh, menuFill)) {
			Surface.card(ctx, bx, by, bw, bh, menuFill);
		}
		Ui.drawCenteredLine(ctx, this.textRenderer, Ui.bold(menuLabel),
			bx + 14, by + bh / 2, Ui.BODY_H, Ui.BODY_D, Ui.TOP_BODY,
			overMenu ? Theme.TEXT : Theme.TEXT_MUTED);
		this.updMenuX = bx;
		this.updMenuY = by;
		this.updMenuW = bw;
		this.updMenuShown = true;

		List<ModMenuUpdates.Item> items = this.updateItems;
		int rowH = 40;
		int gap = Metrics.CARD_GAP;
		this.contentHeight = items.isEmpty() ? 0 : items.size() * (rowH + gap) - gap;
		int maxScroll = Math.max(0, contentHeight - (listBottom - listTop));
		if (scroll > maxScroll) {
			scroll = maxScroll;
		}

		if (items.isEmpty()) {
			Ui.drawTop(ctx, this.textRenderer,
				Ui.text(Ui.fit(this.textRenderer,
					Text.translatable("lumilib.updates.all_current").getString(), cw)),
				cx, listTop + 4, Ui.TOP_BODY, Theme.TEXT_MUTED);
			Ui.drawTop(ctx, this.textRenderer,
				Ui.small(Ui.fitSmall(this.textRenderer,
					Text.translatable("lumilib.updates.source").getString(), cw)),
				cx, listTop + 4 + Ui.advance(Ui.BODY_H, Ui.BODY_D, 2), Ui.TOP_SMALL,
				Theme.TEXT_FAINT);
			return;
		}

		ctx.enableScissor(cx, listTop, cx + cw, listBottom);
		Sdf.clip(new ScreenRect(cx, listTop, cw, listBottom - listTop));
		String dlLabel = Text.translatable("lumilib.updates.download").getString();
		int p = Metrics.CARD_PAD;
		for (int i = 0; i < items.size(); i++) {
			ModMenuUpdates.Item it = items.get(i);
			int ry = listTop + i * (rowH + gap) - scroll;
			if (ry + rowH < listTop || ry > listBottom) {
				continue;
			}
			boolean hover = Draw.inside(mouseX, mouseY, cx, ry, cw, rowH)
				&& mouseY >= listTop && mouseY < listBottom;
			float amt = hover ? 1.0F : 0.0F;
			if (i < this.cardHover.length) {
				this.cardHover[i] = Anim.approach(this.cardHover[i], amt,
					this.frameDt, Anim.HOVER_MS);
				amt = this.cardHover[i];
			}
			int fill = Anim.mix(Theme.CARD, Theme.CARD_HOVER, amt);
			if (!Surface.glassCard(ctx, cx, ry, cw, rowH, fill)) {
				Surface.card(ctx, cx, ry, cw, rowH, fill);
			}

			// Rechts der Knopf, falls Mod Menu einen Link kennt.
			int right = cx + cw - p;
			if (!it.link().isEmpty() && i < this.updBtnX.length) {
				int dw = Ui.widthBold(this.textRenderer, dlLabel) + 20;
				int dh = 18;
				int dx = right - dw;
				int dy = ry + (rowH - dh) / 2;
				boolean overDl = Draw.inside(mouseX, mouseY, dx, dy, dw, dh)
					&& mouseY >= listTop && mouseY < listBottom;
				Surface.row(ctx, dx, dy, dw, dh, overDl ? Theme.FIELD_HOVER : Theme.FIELD);
				Ui.drawCenteredLine(ctx, this.textRenderer, Ui.bold(dlLabel),
					dx + 10, dy + dh / 2, Ui.BODY_H, Ui.BODY_D, Ui.TOP_BODY,
					overDl ? Theme.TEXT : Theme.TEXT_MUTED);
				this.updBtnX[i] = dx;
				this.updBtnY[i] = dy;
				this.updBtnW[i] = dw;
				this.updBtnCount = i + 1;
				right = dx - 10;
			} else if (i < this.updBtnX.length) {
				this.updBtnW[i] = 0;
				this.updBtnCount = i + 1;
			}

			int tx = cx + p;
			int tw = right - tx;
			int top = ry + (rowH - (Ui.advance(Ui.BODY_H, Ui.BODY_D, 2) + Ui.SMALL_H)) / 2;
			String name = Ui.fitBold(this.textRenderer, it.name(), tw);
			Ui.drawTop(ctx, this.textRenderer, Ui.bold(name), tx, top, Ui.TOP_BODY, Theme.TEXT);

			// Vorabversionen bekommen ihren Kanal dazu, in Akzentfarbe. Wer
			// "Beta" sieht, entscheidet anders als bei einem fertigen Release.
			if (!"RELEASE".equals(it.channel())) {
				String ch = Text.translatable("lumilib.updates.channel."
					+ it.channel().toLowerCase(java.util.Locale.ROOT)).getString();
				Ui.drawTop(ctx, this.textRenderer, Ui.small(ch),
					tx + Ui.widthBold(this.textRenderer, name) + 8,
					top + Ui.BODY_H - Ui.SMALL_H, Ui.TOP_SMALL, Theme.ACCENT);
			}

			String versions = it.latest().isEmpty()
				? Text.translatable("lumilib.updates.installed_only", it.installed()).getString()
				: Text.translatable("lumilib.updates.from_to", it.installed(), it.latest()).getString();
			Ui.drawTop(ctx, this.textRenderer,
				Ui.small(Ui.fitSmall(this.textRenderer, versions, tw)),
				tx, top + Ui.advance(Ui.BODY_H, Ui.BODY_D, 2), Ui.TOP_SMALL, Theme.TEXT_FAINT);
		}
		Sdf.clip(null);
		ctx.disableScissor();
	}

	/** Die ausgewaehlte Mod, oder null fuer die Uebersicht. */
	private HubEntry selected() {
		if (selectedId == null) {
			return null;
		}
		for (HubEntry e : HubEntry.all()) {
			if (e.id().equals(selectedId)) {
				return e;
			}
		}
		// Kennung zeigt ins Leere - zurueck auf die Uebersicht statt
		// eine leere Seite zu zeigen.
		selectedId = null;
		return null;
	}

	// ------------------------------------------------------------------
	// Seitenleiste und Kopfzeile im Launcher-Aufbau
	// ------------------------------------------------------------------


	// ==================================================================
	// LAUNCHER-LAYOUT (Polyfrost/OneClient-Aufbau, eigene Umsetzung)
	//
	// Alle Masse stammen aus einem Entwurf mit 1487 x 756 Pixeln und
	// werden mit k = Fensterbreite / 1487 umgerechnet. So stimmen die
	// Verhaeltnisse bei jeder Aufloesung und GUI-Groesse.
	// ==================================================================

	/**
	 * Feiner zeichnen als die anderen LumiLib-Fenster: Bei 1080p kommen 1,2
	 * statt 2 Bildschirmpixel auf einen eigenen. Die Uebersicht rechnet mit
	 * k ohnehin von der Fensterbreite aus; die Einstellungsseiten bekommen
	 * dadurch dieselben Proportionen wie die Kacheln daneben.
	 */
	@Override
	protected float densityFactor() {
		return 0.6F;
	}

	private static final float REF_W = 1487.0F;
	private static final float REF_H = 756.0F;
	/** Umrechnung Entwurfspixel -> logische Pixel. */
	private float k = 1.0F;
	private int s(float v) {
		return Math.round(v * k);
	}

	/** Akzent aus den Einstellungen (Farbwaehler). */
	private static int ocAccent() {
		return Theme.TOGGLE_ON | 0xFF000000;
	}

	private static int withAlpha(int rgb, int a) {
		return (a << 24) | (rgb & 0x00FFFFFF);
	}
	private static final int OC_PANEL = 0xEB1B1F27;
	private static final int OC_SIDEBAR = 0xF014191F;
	private static final int OC_LINE = 0x12FFFFFF;
	private static final int OC_TEXT = 0xFFE6E9F2;
	private static final int OC_ROW = 0xFFC9CFDB;
	private static final int OC_ICON = 0xFFB6BDCA;
	private static final int OC_MUTED = 0xFF9AA2B0;
	private static final int OC_FAINT = 0xFF6E7685;
	private static final int OC_STAR = 0xFFFFD21F;

	/** Text mit sichtbarer Oberkante bei top, in beliebiger Groesse. */
	private void txt(DrawContext ctx, String str, float x, float top, float px, int argb, boolean bold) {
		if (!com.lumitier.lumilib.client.gpu.SdfText.drawTop(ctx, str, x, top, px, argb, bold)) {
			ctx.drawText(this.textRenderer, str, Math.round(x), Math.round(top), argb, false);
		}
	}

	private float txtW(String str, float px, boolean bold) {
		float w = com.lumitier.lumilib.client.gpu.SdfText.width(str, px, bold);
		return w >= 0.0F ? w : this.textRenderer.getWidth(str);
	}

	private float capH(float px, boolean bold) {
		com.lumitier.lumilib.client.gpu.SdfFont f = com.lumitier.lumilib.client.gpu.SdfText.font(bold);
		return f == null ? 7.0F : f.capHeight(px);
	}

	/** Text senkrecht mittig auf centerY. */
	private void txtMid(DrawContext ctx, String str, float x, float centerY, float px, int argb, boolean bold) {
		txt(ctx, str, x, centerY - capH(px, bold) / 2.0F, px, argb, bold);
	}

	private void icon(DrawContext ctx, String name, float x, float y, float size, int argb) {
		com.lumitier.lumilib.client.gpu.SdfIcons.draw(ctx, name, x, y, size, argb);
	}

	private boolean rrect(DrawContext ctx, int x, int y, int w, int h, int r, int argb) {
		if (!Sdf.roundedRect(ctx, Sdf.Style.FLAT, x, y, w, h, r, argb)) {
			Draw.roundedRect(ctx, x, y, w, h, r, argb);
		}
		return true;
	}

	/** Umrandung ohne Treppen: aussen die Randfarbe, innen die Flaeche (deckend). */
	private void outline(DrawContext ctx, int x, int y, int w, int h, int r, int argb, int inside, float width) {
		rrect(ctx, x, y, w, h, r, argb);
		int b = Math.max(1, Math.round(width));
		rrect(ctx, x + b, y + b, w - 2 * b, h - 2 * b, Math.max(0, r - b), inside);
	}

	private static final int OC_BG = 0xFF1C2029;
	private static final int OC_SIDE_BG = 0xFF161A20;

	/** Fenster, Seitenleiste und Inhaltsbereich nach dem Entwurf. */
	private void layoutLauncher() {
		float pwF = this.width * 0.775F;
		float phF = pwF * (REF_H / REF_W);
		if (phF > this.height * 0.92F) {
			phF = this.height * 0.92F;
			pwF = phF * (REF_W / REF_H);
		}
		this.pw = Math.round(pwF);
		this.ph = Math.round(phF);
		this.px = (this.width - this.pw) / 2;
		this.py = (this.height - this.ph) / 2;
		this.k = this.pw / REF_W;

		this.sx = this.px;
		this.sy = this.py;
		this.sw = s(290);
		this.sh = this.ph;

		this.cx = this.sx + this.sw + s(26);
		this.cy = this.py + s(26);
		this.cw = this.px + this.pw - s(26) - this.cx;
		this.ch = this.ph - s(26);

		this.tileCols = 4;
		this.tileW = (this.cw - s(21) * 3) / 4;
		this.tileH = s(146);

		this.listTop = cy + s(48) + s(14);
		this.listBottom = py + ph - s(10);
	}

	private void renderPanel(DrawContext ctx, int mouseX, int mouseY) {
		int r = s(22);
		Surface.shadowPanel(ctx, px, py, pw, ph, Theme.SHADOW_SPREAD, Theme.SHADOW_OFFSET, Theme.SHADOW);
		Sdf.glass(ctx, px, py, pw, ph, r, Theme.GLASS_TINT);
		rrect(ctx, px, py, pw, ph, r, OC_PANEL);

		// Seitenleiste: links rund wie das Fenster, rechts gerade
		rrect(ctx, sx, sy, sw + r, sh, r, OC_SIDEBAR);
		ctx.fill(sx + sw, sy + 1, sx + sw + r, sy + sh - 1, OC_PANEL);
		ctx.fill(sx + sw, sy + 1, sx + sw + 1, sy + sh - 1, 0x0AFFFFFF);

		renderNav(ctx, mouseX, mouseY);
		renderContent(ctx, mouseX, mouseY);
	}

	// ------------------------------------------------------------------
	// Seitenleiste
	// ------------------------------------------------------------------

	private record NavHit(int x, int y, int w, int h, String action) {}
	private final List<NavHit> navHits = new ArrayList<>();

	private void renderNav(DrawContext ctx, int mouseX, int mouseY) {
		this.navHits.clear();
		int x = sx + s(22);
		int w = sw - s(44);

		// Wortmarke in der Anzeigeschrift (Archivo Expanded, kraeftig), mittig, leicht gesperrt, mit Schein.
		String word = "LUMILIB";
		com.lumitier.lumilib.client.gpu.SdfFont disp = com.lumitier.lumilib.client.gpu.SdfText.display();
		float lpx = 25 * k;
		float spacing = 2.4F * k;
		if (disp != null) {
			float ww = 0;
			for (int i = 0; i < word.length(); i++) {
				ww += disp.width(String.valueOf(word.charAt(i)), lpx) + (i < word.length() - 1 ? spacing : 0);
			}
			float lx = sx + (sw - ww) / 2.0F;
			float ly = sy + 34 * k + (40 * k - disp.capHeight(lpx)) / 2.0F;
			// Leuchten: dieselbe Schrift, schwach und ringfoermig versetzt -
			// ergibt den weichen Schein um die Buchstaben wie beim Vorbild.
			float[][] ring = new float[16][];
			for (int r = 0; r < 2; r++) {
				float rad = (r == 0 ? 2.5F : 5.0F) * k;
				for (int a = 0; a < 8; a++) {
					double ang = Math.PI / 4 * a + (r == 0 ? 0 : Math.PI / 8);
					ring[r * 8 + a] = new float[]{(float) Math.cos(ang) * rad, (float) Math.sin(ang) * rad};
				}
			}
			int glow = withAlpha(ocAccent(), 0x07);
			float gx = lx;
			for (int i = 0; i < word.length(); i++) {
				String ch = String.valueOf(word.charAt(i));
				for (float[] o : ring) {
					com.lumitier.lumilib.client.gpu.SdfText.drawTop(ctx, ch, gx + o[0], ly + o[1], lpx, glow, disp);
				}
				gx += disp.width(ch, lpx) + spacing;
			}
			for (int i = 0; i < word.length(); i++) {
				String ch = String.valueOf(word.charAt(i));
				com.lumitier.lumilib.client.gpu.SdfText.drawTop(ctx, ch, lx, ly, lpx, ocAccent(), disp);
				lx += disp.width(ch, lpx) + spacing;
			}
		} else {
			float ww = txtW(word, lpx, true);
			txt(ctx, word, sx + (sw - ww) / 2.0F, sy + 44 * k, lpx, ocAccent(), true);
		}

		int y = sy + s(108);
		// Suche
		navRowOC(ctx, x, y, w, "search", Text.translatable("lumilib.search").getString(), false, 0, "search", mouseX, mouseY);
		String kbd = "Ctrl K";
		float kpx = 11.5F * k;
		int kw = Math.round(txtW(kbd, kpx, false) + 14 * k);
		int kh = s(20);
		int kx = x + w - s(14) - kw;
		int ky = y + (s(42) - kh) / 2;
		outline(ctx, kx, ky, kw, kh, s(8), 0xFF3A3F48, OC_SIDE_BG, k);
		txtMid(ctx, kbd, kx + 7 * k, ky + kh / 2.0F, kpx, 0xFF7C8594, false);
		y += s(42);

		y = navSectionOC(ctx, x, y + s(22), w, "lumilib.nav.section_mods");
		boolean overview = selectedId == null && !showUpdates;
		y = navRowOC(ctx, x, y, w, "sliders", Text.translatable("lumilib.nav.mods").getString(),
			overview && !"favorites".equals(tab), 0, "mods", mouseX, mouseY);
		y = navRowOC(ctx, x, y, w, "star", Text.translatable("lumilib.nav.favorites").getString(),
			overview && "favorites".equals(tab), 0, "favorites", mouseX, mouseY);
		if (FabricLoader.getInstance().isModLoaded("modmenu")) {
			y = navRowOC(ctx, x, y, w, "download", Text.translatable("lumilib.nav.updates").getString(),
				showUpdates, updateCount(), "updates", mouseX, mouseY);
		}
		y = navSectionOC(ctx, x, y + s(22), w, "lumilib.nav.section_lumilib");
		y = navRowOC(ctx, x, y, w, "settings", Text.translatable("lumilib.nav.settings").getString(),
			"lumilib".equals(selectedId), 0, "settings", mouseX, mouseY);
		navRowOC(ctx, x, y, w, "globe", Text.translatable("lumilib.nav.website").getString(),
			false, 0, "website", mouseX, mouseY);

		// Konto unten
		int fy = sy + sh - s(18) - s(34);
		ctx.fill(x, fy - s(14), x + w, fy - s(14) + 1, 0x0FFFFFFF);
		int av = s(34);
		int ax = x + s(8);
		if (LumiLib.cfg.showSession) {
			PlayerSkinDrawer.draw(ctx, sessionSkin(), ax, fy, av);
		} else {
			Identifier loaderTex = LoaderIcon.get();
			if (loaderTex != null) {
				ctx.drawTexture(RenderPipelines.GUI_TEXTURED, loaderTex, ax, fy, 0.0F, 0.0F, av, av, av, av);
			}
		}
		String name = LumiLib.cfg.showSession ? LumiLib.sessionName() : "LumiLib " + LumiLib.version();
		float tx = ax + av + 12 * k;
		txt(ctx, name, tx, fy + 4 * k, 15 * k, OC_TEXT, false);
		txt(ctx, "Fabric " + LumiLib.minecraftVersion(), tx, fy + 22 * k, 12 * k, 0xFF8A93A1, false);
		int isz = s(19);
		int ix = x + w - s(8) - isz;
		int iy = fy + (av - isz) / 2;
		boolean overInfo = Draw.inside(mouseX, mouseY, ix - 3, iy - 3, isz + 6, isz + 6);
		icon(ctx, "info", ix, iy, isz, overInfo ? OC_TEXT : OC_MUTED);
		this.navHits.add(new NavHit(ix - 3, iy - 3, isz + 6, isz + 6, "info"));
	}

	private int navSectionOC(DrawContext ctx, int x, int y, int w, String key) {
		String label = Text.translatable(key).getString().toUpperCase(Locale.ROOT);
		float px = 11.5F * k;
		txt(ctx, label, x + 6 * k, y, px, 0xFF8D95A3, false);
		float c = capH(px, false);
		icon(ctx, "open", x + w - s(6) - s(14), y + c / 2.0F - 7 * k, 14 * k, 0xFF6C7480);
		return y + Math.round(c) + s(16);
	}

	private int navRowOC(DrawContext ctx, int x, int y, int w, String iconName, String label, boolean selected,
	                     int count, String action, int mouseX, int mouseY) {
		int h = s(42);
		boolean over = Draw.inside(mouseX, mouseY, x, y, w, h);
		if (selected) {
			Surface.shadowCard(ctx, x, y + 2, w, h, 6, 3, withAlpha(ocAccent(), 0x55));
			rrect(ctx, x, y, w, h, s(9), ocAccent());
		} else if (over) {
			rrect(ctx, x, y, w, h, s(9), 0x0FFFFFFF);
		}
		int fg = selected ? 0xFFFFFFFF : over ? OC_TEXT : OC_ROW;
		float is = 19 * k;
		icon(ctx, iconName, x + 14 * k, y + (h - is) / 2.0F, is, selected ? 0xFFFFFFFF : over ? OC_TEXT : OC_ICON);
		txtMid(ctx, label, x + 50 * k, y + h / 2.0F, 15.5F * k, fg, false);
		if (count > 0) {
			String c = Integer.toString(count);
			float cpx = 11.5F * k;
			int cw0 = Math.round(txtW(c, cpx, false) + 14 * k);
			int ch0 = s(20);
			int bx = x + w - s(12) - cw0;
			rrect(ctx, bx, y + (h - ch0) / 2, cw0, ch0, ch0 / 2, selected ? 0x33FFFFFF : withAlpha(ocAccent(), 0x33));
			txtMid(ctx, c, bx + 7 * k, y + h / 2.0F, cpx, 0xFFFFFFFF, false);
		}
		this.navHits.add(new NavHit(x, y, w, h, action));
		return y + h;
	}

	private boolean clickNav(double mx, double my) {
		for (NavHit h : this.navHits) {
			if (!Draw.inside(mx, my, h.x(), h.y(), h.w(), h.h())) {
				continue;
			}
			switch (h.action()) {
				case "search" -> {
					selectedId = null;
					showUpdates = false;
					this.search.setFocused(true);
				}
				case "mods" -> {
					selectedId = null;
					showUpdates = false;
					tab = "all";
					this.cards = tabbed(this.visible);
				}
				case "favorites" -> {
					selectedId = null;
					showUpdates = false;
					tab = "favorites";
					this.cards = tabbed(this.visible);
				}
				case "updates" -> {
					showUpdates = true;
					selectedId = null;
					updatesFetchedAt = 0L;
				}
				case "settings" -> {
					selectedId = "lumilib";
					showUpdates = false;
				}
				case "website" -> openLink("https://lumitier.dev");
				case "info" -> openLink("https://lumitier.dev/docs/library");
				default -> {
					return false;
				}
			}
			scroll = 0;
			return true;
		}
		return false;
	}

	// ------------------------------------------------------------------
	// Kopfzeile
	// ------------------------------------------------------------------

	/** Zuletzt verlassene Seite - fuer den Vorwaerts-Pfeil. */
	private String forwardId;
	private int filterX, filterY, filterW, filterH;

	private int titleX() {
		return cx + s(20) + s(22) + s(20) + s(18);
	}

	private int headerRight() {
		return cx + cw - s(20) - s(22);
	}

	private boolean canBack() {
		return selectedId != null || showUpdates;
	}

	private boolean canForward() {
		return selectedId == null && !showUpdates && forwardId != null;
	}

	private float headMid() {
		return cy + 24 * k;
	}

	private void renderHeaderNav(DrawContext ctx, int mouseX, int mouseY) {
		float sz = 20 * k;
		float y = headMid() - sz / 2.0F;
		headIcon(ctx, "back", cx, y, sz, canBack(), mouseX, mouseY);
		headIcon(ctx, "forward", cx + 42 * k, y, sz, canForward(), mouseX, mouseY);
		headIcon(ctx, "close", cx + cw - sz, y, sz, true, mouseX, mouseY);
	}

	private void headIcon(DrawContext ctx, String name, float x, float y, float sz, boolean on, int mouseX, int mouseY) {
		boolean over = on && Draw.inside(mouseX, mouseY, Math.round(x) - 4, Math.round(y) - 4, Math.round(sz) + 8, Math.round(sz) + 8);
		if (over) {
			rrect(ctx, Math.round(x) - 5, Math.round(y) - 5, Math.round(sz) + 10, Math.round(sz) + 10, s(8), 0x14FFFFFF);
		}
		icon(ctx, name, x, y, sz, !on ? 0xFF4A515E : over ? OC_TEXT : 0xFF8F97A6);
	}

	private boolean clickHeaderNav(double mx, double my) {
		int sz = s(20);
		int y = Math.round(headMid() - sz / 2.0F);
		if (Draw.inside(mx, my, cx - 5, y - 5, sz + 10, sz + 10) && canBack()) {
			if (SettingsList.inSubPage()) {
				SettingsList.back();
			} else {
				forwardId = showUpdates ? "#updates" : selectedId;
				selectedId = null;
				showUpdates = false;
			}
			scroll = 0;
			return true;
		}
		int fx = cx + s(42);
		if (Draw.inside(mx, my, fx - 5, y - 5, sz + 10, sz + 10) && canForward()) {
			if ("#updates".equals(forwardId)) {
				showUpdates = true;
				updatesFetchedAt = 0L;
			} else {
				selectedId = forwardId;
			}
			forwardId = null;
			scroll = 0;
			return true;
		}
		if (Draw.inside(mx, my, cx + cw - sz - 5, y - 5, sz + 10, sz + 10)) {
			close();
			return true;
		}
		return false;
	}

	private static boolean ctrlDown() {
		long w = net.minecraft.client.MinecraftClient.getInstance().getWindow().getHandle();
		return org.lwjgl.glfw.GLFW.glfwGetKey(w, org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_CONTROL) == org.lwjgl.glfw.GLFW.GLFW_PRESS
			|| org.lwjgl.glfw.GLFW.glfwGetKey(w, org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT_CONTROL) == org.lwjgl.glfw.GLFW.GLFW_PRESS
			|| org.lwjgl.glfw.GLFW.glfwGetKey(w, org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_SUPER) == org.lwjgl.glfw.GLFW.GLFW_PRESS;
	}

	// ------------------------------------------------------------------
	// Uebersicht: Titel, Filter, Sortierung, Reiter, Kacheln
	// ------------------------------------------------------------------

	private record TileHit(int x, int y, int w, int h, String id) {}
	private final List<TileHit> tileHits = new ArrayList<>();

	private int gridTop() {
		return cy + s(48) + s(20) + s(37) + s(21);
	}

	private void renderOverview(DrawContext ctx, int mouseX, int mouseY) {
		// Titel
		txtMid(ctx, Text.translatable("lumilib.nav.mods").getString(), titleX(), headMid(), 26 * k, OC_TEXT, false);

		// Sortierung (rechts) und Filterfeld davor - wie im Entwurf: Filter, dann Sortierung, dann X
		String sortLabel = Text.translatable(SORT_KEYS[sortMode]).getString();
		float spx = 14 * k;
		int sortW0 = Math.round(12 * k + 16 * k + 9 * k + txtW(sortLabel, spx, false) + 9 * k + 15 * k + 12 * k);
		int bh = s(36);
		int by = Math.round(headMid() - bh / 2.0F);
		this.sortW = sortW0;
		this.sortH = bh;
		this.sortX = headerRight() - sortW0;
		this.sortY = by;
		boolean overSort = Draw.inside(mouseX, mouseY, sortX, sortY, sortW, sortH);
		outline(ctx, sortX, sortY, sortW, sortH, s(8), 0xFF363B45, overSort ? 0xFF252A33 : OC_BG, k);
		icon(ctx, "sort", sortX + 12 * k, headMid() - 8 * k, 16 * k, 0xFFC7CDD8);
		txtMid(ctx, sortLabel, sortX + 37 * k, headMid(), spx, 0xFFC7CDD8, false);
		icon(ctx, "open", sortX + sortW - 12 * k - 15 * k, headMid() - 7.5F * k, 15 * k, 0xFFC7CDD8);

		this.filterW = s(252);
		this.filterH = bh;
		this.filterX = sortX - s(22) - filterW;
		this.filterY = by;
		boolean focused = this.search.focused();
		outline(ctx, filterX, filterY, filterW, filterH, s(8), ocAccent(), 0xFF1E232C, 1.5F * k);
		icon(ctx, "filter", filterX + 12 * k, headMid() - 8 * k, 16 * k, 0xFF7D8696);
		String q = this.search.text();
		float fpx = 14.5F * k;
		float qx = filterX + 38 * k;
		if (q.isEmpty() && !focused) {
			txtMid(ctx, Text.translatable("lumilib.nav.filter").getString(), qx, headMid(), fpx, 0xFF7D8696, false);
		} else {
			txtMid(ctx, q, qx, headMid(), fpx, OC_TEXT, false);
			if (focused && (System.currentTimeMillis() / 530L) % 2L == 0L) {
				float cxp = qx + txtW(q, fpx, false) + 1;
				ctx.fill(Math.round(cxp), Math.round(headMid() - 8 * k), Math.round(cxp) + 1, Math.round(headMid() + 8 * k), OC_TEXT);
			}
		}

		renderTabs(ctx, mouseX, mouseY);

		// Kacheln
		this.tileHits.clear();
		int top = gridTop();
		int gapX = s(21);
		int gapY = s(22);
		int rows = (cards.size() + tileCols - 1) / tileCols;
		this.contentHeight = rows * (tileH + gapY);
		int maxScroll = Math.max(0, contentHeight - (listBottom - top));
		if (scroll > maxScroll) {
			scroll = maxScroll;
		}
		if (cards.isEmpty()) {
			String empty = Text.translatable("favorites".equals(tab) ? "lumilib.tabs.empty_favorites" : "lumilib.tabs.empty").getString();
			txt(ctx, empty, cx, top + 10 * k, 15 * k, OC_MUTED, false);
			return;
		}
		ctx.enableScissor(cx - 8, top - 6, cx + cw + 8, listBottom);
		Sdf.clip(new ScreenRect(cx - 8, top - 6, cw + 16, listBottom - top + 6));
		for (int i = 0; i < cards.size(); i++) {
			int bx = cx + (i % tileCols) * (tileW + gapX);
			int by0 = top + (i / tileCols) * (tileH + gapY) - scroll;
			if (by0 + tileH < top || by0 > listBottom) {
				continue;
			}
			boolean hover = Draw.inside(mouseX, mouseY, bx, by0, tileW, tileH) && mouseY >= top && mouseY < listBottom;
			float amt = hover ? 1.0F : 0.0F;
			if (i < this.cardHover.length) {
				this.cardHover[i] = Anim.approach(this.cardHover[i], amt, this.frameDt, Anim.HOVER_MS);
				amt = this.cardHover[i];
			}
			drawTile(ctx, cards.get(i), bx, by0, tileW, amt, mouseX, mouseY);
			this.tileHits.add(new TileHit(bx, by0, tileW, tileH, cards.get(i).id()));
		}
		Sdf.clip(null);
		ctx.disableScissor();
	}

	private void renderTabs(DrawContext ctx, int mouseX, int mouseY) {
		this.tabHits.clear();
		this.tabIds.clear();
		List<String> ids = new ArrayList<>();
		ids.add("all");
		ids.add("favorites");
		ids.addAll(com.lumitier.lumilib.api.LumiCatalog.CATEGORIES);

		int y = cy + s(48) + s(20);
		int h = s(37);
		float x = cx;
		float tpx = 15 * k;
		float cpx = 11.5F * k;
		for (String id : ids) {
			int n = 0;
			for (HubEntry e : this.visible) {
				if (inTab(e, id)) {
					n++;
				}
			}
			if (n == 0 && !"all".equals(id) && !"favorites".equals(id)) {
				continue;
			}
			String label = Text.translatable("lumilib.tabs." + id).getString();
			String count = Integer.toString(n);
			boolean on = id.equals(tab);
			float lw = txtW(label, tpx, false);
			float cwid = txtW(count, cpx, false);
			float w = 13 * k + lw + 8 * k + cwid + 13 * k;
			if (x + w > cx + cw) {
				break;
			}
			boolean over = Draw.inside(mouseX, mouseY, Math.round(x), y, Math.round(w), h);
			float mid = y + 9 * k + capH(tpx, false) / 2.0F + 2 * k;
			txtMid(ctx, label, x + 13 * k, mid, tpx, on || over ? 0xFFFFFFFF : OC_MUTED, false);
			txt(ctx, count, x + 13 * k + lw + 8 * k, mid + capH(tpx, false) / 2.0F - capH(cpx, false), cpx,
				on ? 0xFFB4BBC8 : OC_FAINT, false);
			if (on) {
				ctx.fill(Math.round(x), y + h - s(2), Math.round(x + w), y + h, ocAccent());
			}
			this.tabHits.add(new int[] { Math.round(x), y, Math.round(w), h });
			this.tabIds.add(id);
			x += w + 6 * k;
		}
		ctx.fill(cx, y + h, cx + cw, y + h + 1, OC_LINE);
	}

	private boolean clickTabs(double mx, double my) {
		for (int i = 0; i < tabHits.size(); i++) {
			int[] r = tabHits.get(i);
			if (Draw.inside(mx, my, r[0], r[1], r[2], r[3])) {
				tab = tabIds.get(i);
				this.scroll = 0;
				this.cards = tabbed(this.visible);
				return true;
			}
		}
		if (Draw.inside(mx, my, sortX, sortY, sortW, sortH)) {
			sortMode = (sortMode + 1) % SORT_KEYS.length;
			this.cards = tabbed(this.visible);
			return true;
		}
		if (Draw.inside(mx, my, filterX, filterY, filterW, filterH)) {
			this.search.setFocused(true);
			return true;
		}
		return false;
	}

	/** Klick auf eine Kachel: Stern merkt, sonst Seite der Mod oeffnen. */
	private boolean clickTiles(double mx, double my) {
		for (TileHit t : this.tileHits) {
			if (!Draw.inside(mx, my, t.x(), t.y(), t.w(), t.h()) || my < gridTop() || my >= listBottom) {
				continue;
			}
			if (Draw.inside(mx, my, t.x(), t.y(), s(36), s(36))) {
				togglePin(t.id());
				this.visible = filtered();
				this.cards = tabbed(this.visible);
				return true;
			}
			selectedId = t.id();
			showUpdates = false;
			scroll = 0;
			return true;
		}
		return false;
	}

	/**
	 * Kachel: helle Glaskarte, Symbol mittig, Name auf dem Akzent-Balken.
	 * Punkt oben rechts (blau leuchtend = an LumiLib angebunden), Stern oben
	 * links fuer Favoriten. Fehlende Mods mit grauem Balken.
	 */
	private void drawTile(DrawContext ctx, HubEntry mod, int x, int y, int w, float hover, int mouseX, int mouseY) {
		int h = this.tileH;
		int r = s(14);
		var pose = ctx.getMatrices();
		pose.pushMatrix();
		pose.translate(0.0F, -hover * 1.5F);
		Surface.shadowCard(ctx, x, y, w, h, s(10), s(6), 0x40000000);
		// Rand als zweite, eine Spur hellere Flaeche darunter - glatter als eine Linie.
		rrect(ctx, x, y, w, h, r, 0x16FFFFFF);
		rrect(ctx, x + 1, y + 1, w - 2, h - 2, r - 1, Anim.mix(0xFF262B35, 0xFF2C323D, hover));

		boolean missing = mod.state() == HubEntry.State.MISSING;
		int bar = s(38);
		int artH = h - bar;
		int isz = s(51);
		drawModIcon(ctx, mod, x + (w - isz) / 2, y + (artH - isz) / 2, isz);

		int barColor = missing ? 0xFF303440 : ocAccent();
		rrect(ctx, x, y + h - bar, w, bar, r, barColor);
		ctx.fill(x, y + h - bar, x + w, y + h - bar + r, barColor);
		String name = mod.name().getString();
		float npx = 14.5F * k;
		while (txtW(name, npx, false) > w - 16 * k && name.length() > 3) {
			name = name.substring(0, name.length() - 2) + "…";
			if (name.endsWith("……")) {
				name = name.substring(0, name.length() - 1);
			}
		}
		float nw = txtW(name, npx, false);
		txtMid(ctx, name, x + (w - nw) / 2.0F, y + h - bar / 2.0F, npx, missing ? OC_MUTED : 0xFFFFFFFF, false);

		// Punkt oben rechts, mit Schein wenn angebunden
		boolean on = mod.state() == HubEntry.State.REGISTERED;
		int dcx = x + w - s(18);
		int dcy = y + s(18);
		if (on) {
			Draw.dot(ctx, dcx, dcy, Math.max(3, s(9)), withAlpha(ocAccent(), 0x30));
			Draw.dot(ctx, dcx, dcy, Math.max(2, s(6)), withAlpha(ocAccent(), 0x60));
		}
		Draw.dot(ctx, dcx, dcy, Math.max(2, s(4)), on ? ocAccent() : 0xFF4D525E);

		// Stern oben links
		boolean pinned = LumiLib.cfg.pinned.contains(mod.id());
		if (pinned || hover > 0.5F) {
			float ssz = 16 * k;
			float stx = x + 11 * k;
			float sty = y + 10 * k;
			if (pinned) {
				Draw.dot(ctx, Math.round(stx + ssz / 2), Math.round(sty + ssz / 2), Math.max(3, s(11)), 0x22FFD21F);
			}
			boolean overStar = Draw.inside(mouseX, mouseY, x, y, s(36), s(36));
			icon(ctx, "star", stx, sty, ssz, pinned ? OC_STAR : overStar ? OC_TEXT : 0xFF6E7685);
			if (pinned) {
				icon(ctx, "star_fill", stx, sty, ssz, OC_STAR);
			}
		}
		pose.popMatrix();
	}

	/** Reiter, Sortierung - und die gefilterte, sortierte Kachelliste. */
	private List<HubEntry> tabbed(List<HubEntry> in) {
		List<HubEntry> out = new ArrayList<>();
		for (HubEntry e : in) {
			if (inTab(e, tab)) {
				out.add(e);
			}
		}
		if (sortMode == 1) {
			out.sort((x, y) -> x.name().getString().compareToIgnoreCase(y.name().getString()));
		} else if (sortMode == 2) {
			out.sort((x, y) -> y.name().getString().compareToIgnoreCase(x.name().getString()));
		}
		return out;
	}

	private static boolean inTab(HubEntry e, String t) {
		return switch (t) {
			case "all" -> true;
			case "favorites" -> LumiLib.cfg.pinned.contains(e.id());
			default -> t.equals(com.lumitier.lumilib.api.LumiCatalog.category(e.id()));
		};
	}


	/**
	 * Die Seite EINER Mod.
	 *
	 * Aufbau wie die Uebersicht: Ueberschrift auf derselben Zeile, darunter
	 * der Inhalt. Dadurch springt beim Wechseln nichts.
	 *
	 * ZUM KNOPF:
	 * Er oeffnet vorerst den EIGENEN Einstellungsbildschirm der Mod - also
	 * YACL ueber Mod Menu. Das ist bewusst eine Zwischenloesung und steht
	 * deshalb als Knopf da und nicht als eingebaute Liste: eigene
	 * Bedienelemente - Schalter, Schieber, Farbwaehler - sind ein eigenes
	 * Stueck Arbeit. Bis dahin funktioniert die Navigation schon
	 * vollstaendig.
	 */
	private void renderModPage(DrawContext ctx, HubEntry mod, int mouseX, int mouseY) {
		int headY = cy + 6;
		Ui.drawTop(ctx, this.textRenderer, Ui.titleOf(mod.name()), titleX(), headY,
			Ui.TOP_TITLE, Theme.TEXT);

		// Kopfzeile rechts: Zuruecksetzen ganz aussen, Suchfeld davor.
		//
		// NUR BEI EINER SEITE, DIE DER HUB SELBST ZEICHNET. Bei einer Mod
		// mit fremdem Screen gibt es hier nichts zu durchsuchen und nichts
		// zurueckzusetzen - ein Knopf, der nichts tut, ist schlimmer als
		// keiner.
		SettingsPage page = settingsPage(mod);
		this.pageResetShown = false;
		this.pageSearchShown = false;
		if (page != null) {
			int top = cy + (Metrics.TITLE_H - Metrics.SEARCH_H) / 2;
			int right = headerRight();

			if (page.canResetAny()) {
				this.pageResetX = right - Metrics.RESET_ALL;
				this.pageResetY = top + (Metrics.SEARCH_H - Metrics.RESET_ALL) / 2;
				this.pageResetShown = true;
				boolean all = !anyOffDefault(page);
				boolean over = Draw.inside(mouseX, mouseY,
					this.pageResetX - 5, top, Metrics.RESET_ALL + 10, Metrics.SEARCH_H);
				Surface.icon(ctx, Identifier.of(LumiLib.MOD_ID, "undo"),
					this.pageResetX, this.pageResetY, Metrics.RESET_ALL,
					all ? Theme.TEXT_FAINT : (over ? Theme.TEXT : Theme.TEXT_MUTED));
				right -= Metrics.RESET_ALL + 12;
			}

			int fieldW = Math.min(Metrics.SEARCH_W, Math.max(80, cw / 3));
			// Nur anbieten, wenn es ueberhaupt etwas zu sieben gibt. Bei
			// drei Zeilen ist ein Suchfeld Dekoration.
			if (countRows(page) >= 6) {
				this.pageSearchShown = true;
				this.pageSearch.render(ctx, this.textRenderer,
					right - fieldW, top, fieldW, Metrics.SEARCH_H, mouseX, mouseY);
			} else {
				this.pageSearch.clear();
			}
		}
		// Nur wenn es wirklich eine Version gibt. Eine fehlende Mod hat
		// keine - dann stand dort ein nacktes "v".
		if (!mod.version().isEmpty()) {
			Ui.drawTop(ctx, this.textRenderer, Ui.small("v" + mod.version()),
				titleX() + Ui.widthTitle(this.textRenderer, mod.name().getString()) + 8,
				headY + Ui.TITLE_H - Ui.SMALL_H, Ui.TOP_SMALL, Theme.TEXT_FAINT);
		}

		// ROLLEN WIE BEI DER UEBERSICHT, mit demselben Schnittfenster.
		// Die Ueberschrift bleibt stehen, alles darunter faehrt darunter
		// durch - ohne das Fenster wuerde eine Gruppe beim Hochrollen ueber
		// den Titel laufen.
		int maxScroll = Math.max(0, contentHeight - (listBottom - listTop));
		if (scroll > maxScroll) {
			scroll = maxScroll;
		}
		// BEIDES setzen: enableScissor schneidet Minecrafts Aufrufe,
		// Sdf.clip die eigenen Flaechen und Buchstaben. Fehlt das zweite,
		// laeuft die gerollte Seite ueber den Fensterrand und zeichnet
		// ueber die Ueberschrift.
		// VORSCHAU (SettingsPage.preview): eine Spalte rechts, die beim
		// Rollen stehen bleibt. Die Einstellungen werden dafuer schmaler.
		// Ist das Fenster zu schmal, gibt es keine Vorschau - die
		// Einstellungen sind wichtiger als die Figur.
		int bodyW = cw;
		this.previewShown = false;
		SettingsPage shownPage = page == null ? null : SettingsList.shown(page);
		SettingsPage previewPage = shownPage != null && shownPage.hasPreview() ? shownPage
			: (page != null && page.hasPreview() ? page : null);
		int pw = previewPage == null ? 0 : Preview.columnWidth(cw);
		if (pw > 0) {
			bodyW = cw - pw - Metrics.CARD_GAP;
			this.previewX = cx + bodyW + Metrics.CARD_GAP;
			this.previewY = listTop;
			this.previewW = pw;
			this.previewH = Math.min(listBottom - listTop, Math.max(220, pw * 2 + 40));
			this.previewShown = true;
			Preview.updateDrag(mouseX, mouseY, mouseDown());
		}

		ctx.enableScissor(cx, listTop, cx + bodyW, listBottom);
		Sdf.clip(new ScreenRect(cx, listTop, bodyW, listBottom - listTop));
		int bottom = renderModBody(ctx, mod, cx, listTop - scroll, bodyW, mouseX, mouseY);
		Sdf.clip(null);
		ctx.disableScissor();
		contentHeight = bottom - (listTop - scroll);

		if (this.previewShown) {
			Preview.render(ctx, this.textRenderer, previewX, previewY, previewW, previewH,
				previewPage.previewEntity(), previewPage.previewsPlayer(),
				previewPage.previewPlayerName(), mouseX, mouseY);
		}

		// AUSSERHALB des Schnittfensters: Der Farbwaehler liegt ueber der
		// Seite und soll ueber deren Rand hinausragen duerfen. Innerhalb
		// waere er an derselben Kante abgeschnitten wie die Liste.
		ColourPopup.render(ctx, this.textRenderer, mouseX, mouseY);
	}

	/**
	 * Der rollbare Teil der Mod-Seite.
	 *
	 * Gibt die Unterkante des Gezeichneten zurueck - daraus entsteht die
	 * Rollhoehe. Sie hier zu MESSEN statt getrennt auszurechnen ist der
	 * Grund, warum sie nicht auseinanderlaufen kann.
	 */
	private int renderModBody(DrawContext ctx, HubEntry mod, int x, int y, int w,
	                          int mouseX, int mouseY) {
		// ZUERST zuruecksetzen: Die Methode hat mehrere Ausgaenge. Wuerde
		// das Merkmal nur im Erfolgsfall gesetzt, bliebe bei einer Mod ohne
		// Einstellungen die Lage der vorigen stehen - und ein Klick ins
		// Leere wuerde dort einen Schalter umlegen.
		this.pageListShown = false;

		// Kopfbereich: grosses Symbol und Beschreibung nebeneinander.
		int isz = 32;
		int pad = Metrics.CARD_PAD;
		java.util.List<String> lines = Ui.wrap(this.textRenderer,
			mod.description().getString(), w - pad * 2 - isz - 12);
		int textH = lines.size() * Ui.advance(Ui.BODY_H, Ui.BODY_D, 3);
		int boxH = Math.max(isz, textH) + pad * 2;

		if (!Surface.glassCard(ctx, x, y, w, boxH, Theme.CARD)) {
			Surface.card(ctx, x, y, w, boxH, Theme.CARD);
			Surface.rimCard(ctx, x, y, w, boxH, Theme.RIM_CARD);
		}
		drawModIcon(ctx, mod, x + pad, y + pad, isz);

		int tx = x + pad + isz + 12;
		// Kurzer Text mittig zum Symbol statt oben buendig - sonst klebt
		// eine einzelne Zeile an der Oberkante eines 32 Pixel hohen
		// Symbols.
		int ty = y + pad + Math.max(0, (isz - textH) / 2);
		for (String line : lines) {
			Ui.drawTop(ctx, this.textRenderer, Ui.text(line),
				tx, ty, Ui.TOP_BODY, Theme.TEXT_MUTED);
			ty += Ui.advance(Ui.BODY_H, Ui.BODY_D, 3);
		}

		y += boxH + Metrics.CARD_GAP;

		// Je nach Zustand ein anderer Knopf - oder keiner.
		if (mod.state() == HubEntry.State.MISSING) {
			if (mod.modrinth() != null) {
				drawActionButton(ctx, x, y, w, mouseX, mouseY,
					Text.translatable("lumilib.mod.get").getString(),
					ButtonAction.MODRINTH);
				return y + 22;
			}
			Ui.drawTop(ctx, this.textRenderer,
				Ui.text(Text.translatable("lumilib.mod.no_link").getString()),
				x, y + 3, Ui.TOP_BODY, Theme.TEXT_FAINT);
			return y + 3 + Ui.BODY_H;
		}
		if (mod.state() == HubEntry.State.PRESENT) {
			Ui.drawTop(ctx, this.textRenderer,
				Ui.text(Text.translatable("lumilib.mod.not_linked").getString()),
				x, y + 3, Ui.TOP_BODY, Theme.TEXT_FAINT);
			return y + 3 + Ui.BODY_H;
		}

		// EINSTELLUNGEN IM HUB SELBST - der eigentliche Weg.
		//
		// Ein Knopf, der einen zweiten Bildschirm aufmacht, war immer nur
		// ein Platzhalter: Man verlaesst den Hub, sieht eine fremde
		// Oberflaeche und muss sich zurueckdruecken. Bringt die Mod eine
		// SettingsPage mit, steht alles hier.

		// Vom Server abgeschaltet: oben eine rote Zeile, darunter die
		// Einstellungen wie immer. Die bleiben bedienbar - sie gelten
		// wieder, sobald man den Server verlaesst, und genau das sagt der
		// Text. Bei jedem Bild gelesen: Schickt der Server neue Regeln,
		// waehrend der Hub offen ist, stimmt die Zeile sofort.
		if (ServerRules.disabled(mod.id())) {
			String line = Ui.fit(this.textRenderer,
				Text.translatable("lumilib.server.disabled").getString(), w);
			Ui.drawTop(ctx, this.textRenderer, Ui.text(line),
				x, y + 3, Ui.TOP_BODY, Theme.WARN);
			y += 3 + Ui.advance(Ui.BODY_H, Ui.BODY_D, 6);
		}

		SettingsPage page = settingsPage(mod);
		if (page != null) {
			// Lage MERKEN statt beim Klick neu ausrechnen. Genau diese
			// zweite Rechnung hat im Hub schon einmal Klickflaechen um acht
			// Pixel verschoben.
			this.pageListX = x;
			this.pageListY = y;
			this.pageListW = w;
			this.pageListShown = true;
			String q = pageQuery();
			// Eine leere Liste ohne Erklaerung sieht aus wie ein Fehler.
			if (SettingsList.empty(page, q)) {
				this.pageListShown = false;
				Ui.drawTop(ctx, this.textRenderer,
					Ui.text(Text.translatable("lumilib.search.empty").getString()),
					x + Metrics.SET_INSET, y + 6, Ui.TOP_BODY, Theme.TEXT_FAINT);
				return y + 6 + Ui.advance(Ui.BODY_H, Ui.BODY_D, 3);
			}
			SettingsList.render(ctx, this.textRenderer, page, x, y, w, mouseX, mouseY, q);
			return y + SettingsList.height(page, w, q);
		}

		// Knopf - nur wenn die Mod ueberhaupt Einstellungen mitbringt.
		if (mod.mod() != null && mod.mod().hasSettings()) {
			String label = Text.translatable("lumilib.mod.open_settings").getString();
			drawActionButton(ctx, x, y, w, mouseX, mouseY, label,
				ButtonAction.SETTINGS);
			return y + 22;
		}
		Ui.drawTop(ctx, this.textRenderer,
			Ui.text(Text.translatable("lumilib.mod.no_settings").getString()),
			x, y + 3, Ui.TOP_BODY, Theme.TEXT_FAINT);
		return y + 3 + Ui.BODY_H;
	}

	/** Ist die linke Maustaste gerade gedrueckt? */
	private boolean mouseDown() {
		long handle = this.client == null ? 0L : this.client.getWindow().getHandle();
		return handle != 0L
			&& org.lwjgl.glfw.GLFW.glfwGetMouseButton(handle,
				org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT)
				== org.lwjgl.glfw.GLFW.GLFW_PRESS;
	}

	/** Letzte bekannte Mausposition - der Waehler braucht beide Achsen. */
	private int lastMouseY;

	/**
	 * Fuehrt einen gezogenen Regler nach und beendet das Ziehen.
	 *
	 * WARUM HIER UND NICHT IN mouseDragged: Minecraft hat die Signatur
	 * dieser Methode in den letzten Versionen mehrfach geaendert. Der
	 * Zustand der Maustaste laesst sich direkt bei GLFW erfragen - das
	 * ist seit Jahren dieselbe Funktion und haengt an keiner
	 * Minecraft-Version.
	 */
	private void updateDrag(int mouseX) {
		if (ColourPopup.dragging()) {
			if (mouseDown()) {
				ColourPopup.drag(mouseX, lastMouseY);
			} else {
				ColourPopup.endDrag();
				SettingsPage p = pageCache;
				if (p != null) {
					p.saveNow();
				}
			}
			return;
		}
		if (this.dragging == null) {
			return;
		}
		boolean down = mouseDown();

		HubEntry open = selected();
		SettingsPage page = open == null ? null : settingsPage(open);

		if (!down || page == null) {
			// Einmal am Ende speichern, nicht in jedem Bild.
			if (page != null) {
				page.saveNow();
			}
			this.dragging = null;
			return;
		}
		SettingsList.drag(this.dragging, mouseX);
	}

	/**
	 * Die Einstellungsseite der gewaehlten Mod, einmal gebaut.
	 *
	 * ZWISCHENSPEICHER, UND ZWAR ZWINGEND: Der Erbauer legt bei jedem Aufruf
	 * neue Listen an. Ohne Speicher waere das sechzig Mal pro Sekunde -
	 * Muell, den niemand braucht. Der Schluessel ist die Mod-Kennung; wechselt
	 * die Auswahl, wird neu gebaut.
	 */
	private String pageOwner;
	private SettingsPage pageCache;

	/** Lage der zuletzt gezeichneten Einstellungsliste. */
	private int pageListX, pageListY, pageListW;

	/** Lage der Vorschau-Spalte - gemerkt fuer den Klick, wie pageListX. */
	private boolean previewShown;
	private int previewX, previewY, previewW, previewH;
	private boolean pageListShown;

	/** Suchfeld im Kopf der Mod-Seite - eigenes, nicht das der Uebersicht. */
	private final SearchField pageSearch = new SearchField();
	private boolean pageSearchShown;
	private boolean pageResetShown;
	private int pageResetX, pageResetY;

	/**
	 * Nach jeder Eingabe im Suchfeld der Mod-Seite.
	 *
	 * Der Farbwaehler MUSS zu: Er haengt an der Lage einer bestimmten
	 * Zeile, und die verschiebt sich beim Filtern - oder verschwindet.
	 * Stehen bliebe ein Waehler, der auf eine andere Farbe schreibt.
	 */
	private void onPageSearchChanged() {
		this.scroll = 0;
		SettingsList.reset();
		this.dragging = null;
	}

	/** Die Suche der Mod-Seite, oder "" wenn gerade keine sichtbar ist. */
	private String pageQuery() {
		return pageSearchShown ? this.pageSearch.text() : "";
	}

	/** Steht irgendeine Zeile der Seite NICHT auf ihrem Standardwert? */
	private static boolean anyOffDefault(SettingsPage page) {
		for (SettingsPage.Section s : page.sections()) {
			for (SettingsPage.Row r : s.rows()) {
				if (page.canReset(r) && !page.isDefault(r)) {
					return true;
				}
			}
		}
		return false;
	}

	private static int countRows(SettingsPage page) {
		int n = 0;
		for (SettingsPage.Section s : page.sections()) {
			n += s.rows().size();
		}
		return n;
	}

	/**
	 * Der Regler, an dem gerade gezogen wird.
	 *
	 * Beim Ziehen verlaesst der Zeiger staendig die Zeile. Wuerde bei jeder
	 * Bewegung neu gesucht, welche Zeile getroffen ist, bliebe der Regler
	 * beim ersten Ausrutscher nach oben oder unten stehen.
	 */
	private SettingsList.Hit dragging;

	private SettingsPage settingsPage(HubEntry mod) {
		if (mod.mod() == null || !mod.mod().hasInlineSettings()) {
			return null;
		}
		if (!mod.id().equals(pageOwner)) {
			// Aufgeklappte Farbzeile der VORIGEN Mod schliessen - sonst
			// bliebe eine Zeile offen, die es auf dieser Seite nicht gibt.
			SettingsList.reset();
			// Suche der vorigen Mod loeschen. Sonst landet man auf der
			// neuen Seite in einer gefilterten Liste, ohne zu sehen,
			// warum die Haelfte fehlt.
			this.pageSearch.clear();
			this.pageSearch.setFocused(false);
			// Faellt der Erbauer der Mod um, soll das den Hub nicht
			// mitreissen - dann eben der Knopf als Rueckfallebene.
			try {
				pageCache = mod.mod().settings().get();
			} catch (Throwable t) {
				LumiLib.LOGGER.warn("[LumiLib] Could not build the settings page for "
					+ mod.id() + ".", t);
				pageCache = null;
			}
			pageOwner = mod.id();
			pageRules = ServerRules.version();
			pageRefresh = pageCache == null ? 0 : pageCache.refreshKey();
		} else if (pageRules != ServerRules.version()
				|| (pageCache != null && pageCache.refreshKey() != pageRefresh)) {
			// Der Server hat neue Regeln geschickt, waehrend diese Seite
			// offen ist. Neu bauen, damit Seiten, deren Inhalt davon
			// abhaengt (LumiLibControl), sofort stimmen. Suche und
			// Bildlauf bleiben - es ist dieselbe Seite, nur aktueller.
			pageRules = ServerRules.version();
			try {
				pageCache = mod.mod().settings().get();
			} catch (Throwable t) {
				LumiLib.LOGGER.warn("[LumiLib] Could not rebuild the settings page for "
					+ mod.id() + ".", t);
				pageCache = null;
			}
			pageRefresh = pageCache == null ? 0 : pageCache.refreshKey();
		}
		return pageCache;
	}

	/** Stand der Server-Regeln, mit dem pageCache gebaut wurde. */
	private int pageRules = -1;

	/** refreshKey() der Seite beim Bauen - siehe SettingsPage.refreshWhen. */
	private int pageRefresh;

	/** Was der Knopf auf der Mod-Seite tut. */
	private enum ButtonAction { SETTINGS, MODRINTH }

	private ButtonAction buttonAction = ButtonAction.SETTINGS;

	/**
	 * Der eine Knopf der Mod-Seite.
	 *
	 * EINE Stelle fuer Zeichnen UND Lage - die Klickpruefung liest
	 * dieselben Felder. Zwei getrennte Rechnungen waeren genau der
	 * Fehlertyp, der uns die verschobenen Klickbereiche eingebracht hat.
	 */
	private void drawActionButton(DrawContext ctx, int x, int y, int w,
	                              int mouseX, int mouseY, String label,
	                              ButtonAction action) {
		int bw = Math.min(w, Ui.widthBold(this.textRenderer, label) + 28);
		int bh = 22;
		boolean hover = Draw.inside(mouseX, mouseY, x, y, bw, bh);
		int fill = hover ? Theme.CARD_HOVER : Theme.CARD;
		if (!Surface.glassCard(ctx, x, y, bw, bh, fill)) {
			Surface.card(ctx, x, y, bw, bh, fill);
		}
		Ui.drawCenteredLine(ctx, this.textRenderer, Ui.bold(label),
			x + (bw - Ui.widthBold(this.textRenderer, label)) / 2,
			y + bh / 2, Ui.BODY_H, Ui.BODY_D, Ui.TOP_BODY,
			hover ? Theme.TEXT : Theme.TEXT_MUTED);

		this.settingsBtnX = x;
		this.settingsBtnY = y;
		this.settingsBtnW = bw;
		this.settingsBtnH = bh;
		this.settingsBtnShown = true;
		this.buttonAction = action;
	}

	/**
	 * Icon einer Mod.
	 *
	 * VIER STUFEN, in dieser Reihenfolge:
	 * 1. Ein bei der Anmeldung ausdruecklich angegebenes Sprite. Steht
	 *    vorn, weil "ausdruecklich" sonst nichts bedeutet - der
	 *    Normalfall gibt hier null an und faellt auf Stufe 2.
	 * 2. Das Icon der INSTALLIERTEN Mod - liegt ohnehin in deren Jar und
	 *    wird auch von Mod Menu und Modrinth angezeigt. Es ist damit
	 *    immer das AKTUELLE, auch nach einem Update der Mod.
	 * 3. Das mitgelieferte Icon aus CatalogIcons - fuer Mods, die fehlen
	 *    und deshalb kein Jar haben, aus dem sich etwas lesen liesse.
	 * 4. Das Standard-Icon: Kaestchen mit Wuerfel. Greift nur noch bei
	 *    einer fremden Mod ohne lesbares Icon.
	 *
	 * KEIN ANFANGSBUCHSTABE MEHR:
	 * Der stand frueher an letzter Stelle. Bei fuenf Eintraegen sah die
	 * Liste damit aus wie eine Tabelle aus Buchstaben, und bei zwei Mods
	 * mit gleichem Anfangsbuchstaben war er ohnehin nichtssagend.
	 *
	 * Gezeichnet wird mit runden Ecken. Mod-Icons sind fuer Modrinth
	 * gemacht und haben meist einen deckenden Hintergrund - roh gezeichnet
	 * waere das ein aufgeklebtes Quadrat zwischen lauter runden Flaechen.
	 */
	private void drawModIcon(DrawContext ctx, HubEntry mod, int x, int y, int size) {
		// Radius wie bei den Zeilen: ein Viertel der Kante, aber hoechstens 6.
		int radius = Math.min(6, Math.max(2, size / 4));

		// Ausdruecklich angegebenes Sprite zuerst: Wer bei der Anmeldung
		// eines mitgibt, will bewusst ein anderes Bild als im Mod-Ordner.
		// Stuende das Jar-Icon davor, liesse sich das nie uebersteuern.
		Identifier own = mod.mod() == null ? null : mod.mod().icon();
		if (own != null) {
			// OHNE RUNDUNG, und das ist kein Versehen: Ein angemeldetes
			// Sprite liegt im GUI-Atlas. Aus dem Atlas kann der eigene
			// Shader nicht lesen - er bekaeme Minecrafts Ersatztextur und
			// zeichnete das schwarz-magenta Karo. Genau das ist passiert,
			// als diese Stufe nach vorn rutschte. Wer hier etwas anmeldet,
			// bekommt also die Ecken, die er selbst mitliefert.
			ctx.drawGuiTexture(RenderPipelines.GUI_TEXTURED, own, x, y, size, size);
			return;
		}
		// Fehlende Mods haben kein Jar und damit kein Icon - der Versuch
		// waere in jedem Bild derselbe Fehlschlag.
		Identifier installed = mod.state() == HubEntry.State.MISSING
			? null : ModIcons.get(mod.id());
		if (installed != null) {
			if (Sdf.roundedTexture(ctx, installed, x, y, size, size, radius, -1)) {
				return;
			}
			ctx.drawTexture(RenderPipelines.GUI_TEXTURED, installed,
				x, y, 0.0F, 0.0F, size, size, size, size);
			return;
		}
		// Mitgeliefertes Icon - greift genau dann, wenn die Mod fehlt.
		// Leicht durchscheinend, damit "nicht installiert" auch am Bild
		// zu sehen ist und nicht nur an der blassen Schrift.
		Identifier bundled = CatalogIcons.get(mod.id());
		if (bundled != null) {
			// 0xD9 statt voll deckend: gerade genug, um sich von einer
			// installierten Mod zu unterscheiden, und nicht so blass,
			// dass das Icon ausgewaschen wirkt.
			int tint = mod.state() == HubEntry.State.MISSING ? 0xD9FFFFFF : -1;
			if (Sdf.roundedTexture(ctx, bundled, x, y, size, size, radius, tint)) {
				return;
			}
			ctx.drawTexture(RenderPipelines.GUI_TEXTURED, bundled,
				x, y, 0.0F, 0.0F, size, size, size, size);
			return;
		}
		drawDefaultIcon(ctx, x, y, size, mod.state() == HubEntry.State.MISSING);
	}

	/**
	 * Standard-Icon: Kaestchen mit Wuerfel.
	 *
	 * ZWEI TEILE statt einem Bild, und zwar mit Absicht: Das Kaestchen ist
	 * dasselbe Sprite wie bei den Zeilen und hat damit automatisch denselben
	 * Eckradius. Haette ich Kaestchen und Wuerfel in eine Textur gebacken,
	 * muesste ich den Radius an zwei Stellen gleich halten.
	 *
	 * WARUM EIN WUERFEL und kein Umriss: In der Sidebar sind es 13 logische
	 * Pixel, der Wuerfel darin etwa 8. Strichzeichnungen werden dort zu
	 * Grau. Tiefe steckt deshalb in drei Deckkraftstufen innerhalb der
	 * Textur, nicht in Linien.
	 */
	private void drawDefaultIcon(DrawContext ctx, int x, int y, int size, boolean faint) {
		Surface.row(ctx, x, y, size, size, Theme.ICON_BG);
		// 58 % der Kante, auf gerade Pixel gerundet - sonst sitzt der
		// Wuerfel bei ungerader Differenz einen halben Pixel schief.
		int inner = Math.max(6, (int) (size * 0.58F) & ~1);
		int off = (size - inner) / 2;
		Surface.icon(ctx, ICON_MOD_DEFAULT, x + off, y + off, inner,
			faint ? Theme.TEXT_FAINT : Theme.TEXT_MUTED);
	}

	// ------------------------------------------------------------------
	// Eingabe
	// ------------------------------------------------------------------

	/**
	 * Escape geht ERST eine Ebene zurueck.
	 *
	 * Auf einer Mod-Seite schliesst Escape nicht den ganzen Hub, sondern
	 * fuehrt zur Uebersicht - so wie man es von jedem Menue kennt. Erst
	 * von der Uebersicht aus schliesst es wirklich.
	 */
	@Override
	public boolean charTyped(net.minecraft.client.input.CharInput input) {
		if (this.search.charTyped(input)) {
			this.scroll = 0;
			return true;
		}
		if (this.pageSearch.charTyped(input)) {
			onPageSearchChanged();
			return true;
		}
		return super.charTyped(input);
	}

	@Override
	public boolean keyPressed(net.minecraft.client.input.KeyInput input) {
		// Strg+K springt in die Suche - wie das Kuerzel in der Seitenleiste sagt.
		if (input.getKeycode() == org.lwjgl.glfw.GLFW.GLFW_KEY_K && ctrlDown()) {
			selectedId = null;
			showUpdates = false;
			this.search.setFocused(true);
			return true;
		}
		// Offener Farbwaehler schluckt Escape - sonst schliesst sich
		// gleich die ganze Mod-Seite mit.
		if (ColourPopup.isOpen()
			&& input.getKeycode() == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
			ColourPopup.close();
			return true;
		}
		// Dasselbe fuer eine aufgeschlagene Unterseite: Escape klappt sie
		// zu, statt die ganze Mod-Seite zu verlassen. Erst beim zweiten
		// Druck geht es eine Ebene hoeher - so wie man es von jedem
		// Menue erwartet.
		if (input.getKeycode() == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE
			&& SettingsList.inSubPage()) {
			SettingsList.back();
			this.scroll = 0;
			return true;
		}
		if (this.search.keyPressed(input)) {
			this.scroll = 0;
			return true;
		}
		if (this.pageSearch.keyPressed(input)) {
			onPageSearchChanged();
			return true;
		}
		if (input.getKeycode() == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE
			&& (selectedId != null || showUpdates) && this.closingAt < 0L) {
			selectedId = null;
			showUpdates = false;
			scroll = 0;
			return true;
		}
		return super.keyPressed(input);
	}

	@Override
	protected boolean scaledMouseReleased(Click click) {
		if (this.pressId != null) {
			releaseRow((int) click.y());
			return true;
		}
		return super.scaledMouseReleased(click);
	}

	@Override
	protected boolean scaledMouseClicked(Click click, boolean doubled) {
		double mx = click.x();
		double my = click.y();

		// Waehrend der Hub zugeht, nimmt er nichts mehr an. Sonst koennte
		// ein schneller Klick noch eine Mod oeffnen, die man gar nicht mehr
		// sieht.
		if (this.closingAt >= 0L) {
			return true;
		}

		// Der Farbwaehler liegt oben auf und bekommt den Klick ZUERST,
		// noch vor super: Sonst greift ein Widget darunter. Ein Klick
		// daneben schliesst ihn und wird geschluckt - wer zumacht, will
		// nicht gleichzeitig den Schalter darunter umlegen.
		if (ColourPopup.isOpen()) {
			if (ColourPopup.click(mx, my)) {
				return true;
			}
			ColourPopup.close();
			return true;
		}
		if (super.scaledMouseClicked(click, doubled)) {
			return true;
		}

		// Suchfeld zuerst - es liegt rechts und ueberschneidet nichts.
		if (!(selectedId == null && !showUpdates && Draw.inside(mx, my, filterX, filterY, filterW, filterH))) {
			this.search.setFocused(false);
		}

		// Kopfzeile der Mod-Seite: Zuruecksetzen und Suchfeld.
		if (selectedId != null) {
			if (this.pageResetShown && Draw.inside(mx, my,
					this.pageResetX - 5, this.pageResetY - 5,
					Metrics.RESET_ALL + 10, Metrics.RESET_ALL + 10)) {
				HubEntry open = selected();
				SettingsPage page = open == null ? null : settingsPage(open);
				if (page != null) {
					page.resetAll();
				}
				return true;
			}
			if (this.pageSearchShown && this.pageSearch.mouseClicked(mx, my)) {
				this.scroll = 0;
				return true;
			}
			this.pageSearch.setFocused(false);
		}

		if (clickNav(mx, my) || clickHeaderNav(mx, my)) {
			return true;
		}

		// Knoepfe der Update-Seite.
		if (this.showUpdates) {
			if (this.updMenuShown && Draw.inside(mx, my, this.updMenuX, this.updMenuY,
					this.updMenuW, 22)) {
				try {
					if (this.client != null) {
						this.client.setScreen(ModMenuUpdates.screen(this));
					}
				} catch (Throwable t) {
					LumiLib.LOGGER.warn("[LumiLib] Could not open Mod Menu.", t);
				}
				return true;
			}
			if (my >= listTop && my < listBottom) {
				for (int i = 0; i < this.updBtnCount && i < this.updateItems.size(); i++) {
					if (Draw.inside(mx, my, this.updBtnX[i], this.updBtnY[i], this.updBtnW[i], 18)) {
						openLink(this.updateItems.get(i).link());
						return true;
					}
				}
			}
		}

		// Vorschau: Knoepfe; Ziehen dreht und neigt die Figur, Doppelklick stellt sie zurueck.
		if (selectedId != null && previewShown
				&& Draw.inside(mx, my, previewX, previewY, previewW, previewH)) {
			Preview.click((int) mx, (int) my, doubled);
			return true;
		}

		// Einstellungen auf der Mod-Seite.
		//
		// Nur innerhalb des Rollfensters: Was darueber oder darunter liegt,
		// ist weggeschnitten und darf auch nicht anklickbar sein - sonst
		// trifft man einen Schalter, den man gar nicht sieht.
		if (pageListShown && my >= listTop && my < listBottom) {
			HubEntry open = selected();
			SettingsPage page = open == null ? null : settingsPage(open);
			SettingsList.Hit h = page == null ? null
				: SettingsList.hit(page, pageListX, pageListY, pageListW, mx, my,
					pageQuery());
			// !h.reset(): Der Zuruecksetzen-Knopf liegt in derselben Zeile.
			// Ohne die Abfrage wuerde ein Klick darauf den Farbwaehler
			// aufmachen, statt die Farbe zurueckzusetzen.
			//
			// h.right(): Der Waehler haengt an der rechten Kante des
			// Farbfelds, und die ist um den Knopf nach links gerueckt.
			if (h != null && !h.reset() && h.row() instanceof SettingsPage.Colour c) {
				ColourPopup.openAt(c, h.right(),
					h.y() + h.h(), h.y(), this.width, this.height);
				return true;
			}
			if (SettingsList.activate(page, h, mx)) {
				// Regler merken, damit das Ziehen weiterlaeuft.
				this.dragging = SettingsList.draggable(h) ? h : null;
				// Kein Neuaufbau noetig: render() holt die Liste ohnehin in
				// jedem Bild neu. Ein Schalter wie show_missing wirkt damit
				// sofort im naechsten Bild.
				return true;
			}
		}

		// Knopf auf der Mod-Seite.
		if (settingsBtnShown
			&& Draw.inside(mx, my, settingsBtnX, settingsBtnY, settingsBtnW, settingsBtnH)) {
			HubEntry open = selected();
			if (open != null) {
				if (buttonAction == ButtonAction.MODRINTH) {
					openLink(open.modrinth());
				} else {
					open(open);
				}
			}
			return true;
		}

		// Karte in der Uebersicht: oeffnet die Seite der Mod, nicht mehr
		// direkt deren eigenen Bildschirm. Der Weg dorthin fuehrt jetzt
		// ueber LumiLib.
		if (selectedId == null && !showUpdates && clickTabs(mx, my)) {
			return true;
		}
		if (selectedId == null && !showUpdates && clickTiles(mx, my)) {
			return true;
		}
		return false;
	}

	@Override
	protected boolean scaledMouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
		if (mouseX >= cx) {
			int viewTop = (selectedId == null && !showUpdates) ? gridTop() : listTop;
			int maxScroll = Math.max(0, contentHeight - (listBottom - viewTop));
			scroll = Math.max(0, Math.min(maxScroll, scroll - (int) (vertical * 18)));
			return true;
		}
		return super.scaledMouseScrolled(mouseX, mouseY, horizontal, vertical);
	}

	/**
	 * Oeffnet eine Adresse - ueber Minecrafts Rueckfrage.
	 *
	 * ConfirmLinkScreen fragt erst, bevor ein Browser aufgeht, und zeigt
	 * dabei die Adresse an. Einen Browser ungefragt aufzumachen waere
	 * uebergriffig, egal wie harmlos der Link ist.
	 */
	private void openLink(String url) {
		if (this.client == null || url == null || url.isEmpty()) {
			return;
		}
		ConfirmLinkScreen.open(this, url, false);
	}

	/**
	 * Oeffnet den EIGENEN Screen einer Mod.
	 *
	 * Geprueft wird screenFactory, nicht hasSettings: Letzteres ist auch
	 * dann wahr, wenn die Mod nur eine Inline-Seite mitbringt - und dann
	 * waere der Aufruf unten eine NullPointerException.
	 *
	 * try/catch darum, weil so ein Screen fast immer ein YACL-Screen ist.
	 * YACL ist seit dieser Fassung keine harte Abhaengigkeit mehr; fehlt
	 * es, fliegt hier ein NoClassDefFoundError. Der darf den Hub nicht
	 * mitreissen - dann bleibt man eben auf der Uebersicht stehen.
	 */
	private void open(HubEntry entry) {
		LumiMod mod = entry.mod();
		if (this.client == null || mod == null || mod.screenFactory() == null) {
			return;
		}
		try {
			Screen next = mod.screenFactory().apply(this);
			if (next != null) {
				this.client.setScreen(next);
			}
		} catch (Throwable t) {
			LumiLib.LOGGER.warn("[LumiLib] Could not open the settings screen of "
				+ mod.id() + ".", t);
		}
	}

	/**
	 * Der Skin des angemeldeten Spielers.
	 *
	 * Angefordert wird er genau einmal, nicht bei jedem Bild - das Ergebnis
	 * steht in diesem Feld.
	 */
	@Nullable
	private Supplier<SkinTextures> skinSupplier;

	/**
	 * Der Kopf oben links.
	 *
	 * IM SPIEL steht der Skin am Spieler selbst und ist sofort da.
	 *
	 * IM HAUPTMENUE gibt es keinen Spieler. Frueher stand hier
	 * DefaultSkinHelper.getSkinTextures(uuid) - das liefert aber NIE den
	 * echten Skin, sondern den aus der UUID errechneten Standard, also
	 * Steve oder Alex. Es sah nach einem Fehler aus und war keiner: Es
	 * wurde genau das gezeichnet, was angefordert wurde.
	 *
	 * Richtig ist der PlayerSkinProvider. supplySkinTextures stoesst den
	 * Download an und gibt SOFORT einen Supplier zurueck, der bis zum
	 * Eintreffen den Standard liefert und danach den echten - ohne zu
	 * blockieren. Genau deshalb darf er in einer Zeichenschleife stehen.
	 *
	 * requireSecure bleibt false: true verwirft unsignierte Skins, und die
	 * Signatur interessiert hier niemanden - es ist ein Bild in einem
	 * Menue, keine Identitaetspruefung.
	 */
	private SkinTextures sessionSkin() {
		if (this.client == null) {
			return DefaultSkinHelper.getSteve();
		}
		if (this.client.player != null) {
			return this.client.player.getSkin();
		}
		if (this.skinSupplier == null) {
			this.skinSupplier = this.client.getSkinProvider()
				.supplySkinTextures(this.client.getGameProfile(), false);
		}
		return this.skinSupplier.get();
	}
}
