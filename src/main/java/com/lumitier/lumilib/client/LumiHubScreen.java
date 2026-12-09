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
			SiteFeed.refresh();
			checkWhatsNew();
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

		stepSidebar();
		layoutLauncher();
		this.visible = filtered();
		this.cards = tabbed(this.visible);
		// Seiten (Mod, Einstellungen, Updates) zeichnen im eigenen Massstab -
		// Ziehen rechnet deshalb in deren Koordinaten.
		boolean paged = !onOverview();
		this.lastMouseY = paged ? (int) toPY(mouseY) : mouseY;
		updateDrag(paged ? (int) toPX(mouseX) : mouseX);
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
				showHistory = false;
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
		String key = this.showHistory ? "#history" : this.showUpdates ? "#updates"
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
			// Im selben Zeichenzug wie der Inhalt - so liegen die Hinweise
			// zuverlaessig darueber (wie der Farbwaehler auf einer Seite).
			pose.pushMatrix();
			pose.translate(-(1.0F - pg) * 10.0F, 0.0F);
			drawTips(ctx);
			pose.popMatrix();
		} finally {
			pose.popMatrix();
		}
	}

	// ------------------------------------------------------------------
	// MASSSTAB DER SEITEN
	//
	// Die Einstellungslisten rechnen in logischen Pixeln mit festen
	// Schriftgroessen, die Uebersicht dagegen mit k (Fensterbreite). Damit
	// beide gleich gross wirken, wird eine Seite um pageS vergroessert
	// gezeichnet - Linien und Schrift bleiben scharf, weil Schrift und
	// Flaechen in hoher Aufloesung vorliegen.
	// ------------------------------------------------------------------

	private float pageS = 1.0F;
	private boolean inPage;
	/** Rollfenster der Seite in ihren eigenen Koordinaten. */
	private int pTop, pBottom;

	private double toPX(double x) {
		return cx + (x - cx) / pageS;
	}

	private double toPY(double y) {
		return cy + (y - cy) / pageS;
	}

	private void inPage(DrawContext ctx, int mouseX, int mouseY, java.util.function.BiConsumer<Integer, Integer> body) {
		int sCw = cw;
		int sTop = listTop;
		int sBot = listBottom;
		int sColW = colW;
		cw = Math.round(cw / pageS);
		listTop = cy + Math.round((listTop - cy) / pageS);
		listBottom = cy + Math.round((listBottom - cy) / pageS);
		colW = (cw - Metrics.CARD_GAP * 2) / 3;
		pTop = listTop;
		pBottom = listBottom;
		inPage = true;
		var pose = ctx.getMatrices();
		pose.pushMatrix();
		pose.translate(cx, cy);
		pose.scale(pageS, pageS);
		pose.translate(-cx, -cy);
		try {
			body.accept((int) Math.floor(toPX(mouseX)), (int) Math.floor(toPY(mouseY)));
		} finally {
			pose.popMatrix();
			inPage = false;
			cw = sCw;
			listTop = sTop;
			listBottom = sBot;
			colW = sColW;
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
			inPage(ctx, mouseX, mouseY, (mx, my) -> renderUpdates(ctx, mx, my));
			return;
		}
		if (this.showHistory) {
			this.search.setFocused(false);
			this.pageSearch.setFocused(false);
			inPage(ctx, mouseX, mouseY, (mx, my) -> renderHistory(ctx, mx, my));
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
			inPage(ctx, mouseX, mouseY, (mx, my) -> renderModPage(ctx, open, mx, my));
			return;
		}
		renderOverview(ctx, mouseX, mouseY);
	}


	/** Die ausgewaehlte Mod, oder null fuer die Uebersicht. */
	// ==================================================================
	// NEUE SEITEN UND HELFER: Suche in Einstellungen, Verlauf, Updates mit
	// lumitier.dev, "Was ist neu", Tastatur.
	// ==================================================================

	/** Klickflaeche auf einer Seite (Updates, Verlauf) - Seitenkoordinaten. */
	private record PageHit(int x, int y, int w, int h, Runnable action) {}
	private final List<PageHit> pageHits = new ArrayList<>();

	/** Verlauf statt Uebersicht oder Mod-Seite. */
	private boolean showHistory;

	/** Suchbegriff fuer die naechste Mod-Seite (Sprung aus der globalen Suche). */
	@Nullable
	private String pendingQuery;

	/** Hub direkt auf einer Mod-Seite oeffnen (Taste je Mod). */
	public static LumiHubScreen openAt(@Nullable Screen parent, String modId) {
		LumiHubScreen s = new LumiHubScreen(parent);
		s.selectedId = modId;
		return s;
	}

	/** Flaeche in Seitenkoordinaten (Abstandsfeld, sonst Minecraft). */
	private void prect(DrawContext ctx, int x, int y, int w, int h, int r, int argb) {
		if (!Sdf.roundedRect(ctx, Sdf.Style.FLAT, x, y, w, h, r, argb)) {
			Draw.roundedRect(ctx, x, y, w, h, r, argb);
		}
	}

	/** Knopf rechtsbuendig an right; gibt die Breite zurueck. */
	private int pageButton(DrawContext ctx, String label, int right, int y, int h, boolean primary,
	                       int mouseX, int mouseY, Runnable action) {
		Text t = Ui.bold(label);
		int w = this.textRenderer.getWidth(t) + 22;
		int x = right - w;
		// Knoepfe im Kopf liegen ueber dem Rollfenster und zaehlen immer.
		boolean inView = y < pTop || (mouseY >= pTop && mouseY < pBottom);
		boolean over = Draw.inside(mouseX, mouseY, x, y, w, h) && inView;
		int fill = primary ? (over ? Anim.mix(Theme.TOGGLE_ON, 0xFFFFFFFF, 0.12F) : Theme.TOGGLE_ON)
			: (over ? Theme.FIELD_HOVER : Theme.FIELD);
		prect(ctx, x, y, w, h, 6, fill);
		Ui.drawCenteredLine(ctx, this.textRenderer, t, x + 11, y + h / 2, Ui.BODY_H, Ui.BODY_D,
			Ui.TOP_BODY, primary ? 0xFFFFFFFF : Theme.TEXT);
		this.pageHits.add(new PageHit(x, y, w, h, action));
		return w;
	}

	private void pageTitle(DrawContext ctx, String key) {
		Ui.drawTop(ctx, this.textRenderer, Ui.titleOf(Text.translatable(key)), titleX(), cy + 6,
			Ui.TOP_TITLE, Theme.TEXT);
	}

	private int sectionHead(DrawContext ctx, String key, int x, int y) {
		Ui.drawTop(ctx, this.textRenderer, Ui.headOf(Text.translatable(key)), x, y, Ui.TOP_HEAD, Theme.TEXT);
		return y + Ui.HEAD_H + Metrics.SET_HEAD_GAP + 2;
	}

	private String installedVersion(String id) {
		return FabricLoader.getInstance().getModContainer(id)
			.map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("");
	}

	/** Zahl der Updates laut lumitier.dev (installierte Lumitier-Mods). */
	private int feedUpdateCount() {
		int n = 0;
		for (SiteFeed.Mod m : SiteFeed.mods()) {
			if (FabricLoader.getInstance().isModLoaded(m.id())
				&& SiteFeed.newer(m, installedVersion(m.id())) != null) {
				n++;
			}
		}
		return n;
	}

	// ------------------------------------------------------------------
	// Globale Suche: Einstellungen aller Mods
	// ------------------------------------------------------------------

	private record SettingHit(HubEntry mod, Text section, SettingsPage.Row row, String hay) {}

	@Nullable
	private List<SettingHit> settingIndex;
	private final List<TileHit> settingHits = new ArrayList<>();
	private final List<SettingHit> settingHitRows = new ArrayList<>();

	private List<SettingHit> settingIndex() {
		if (this.settingIndex == null) {
			List<SettingHit> out = new ArrayList<>();
			for (HubEntry e : HubEntry.all()) {
				SettingsPage page = e.mod() == null ? null : SettingsSnapshot.pageOf(e.mod());
				if (page == null) {
					continue;
				}
				for (SettingsPage.Section s : page.sections()) {
					for (SettingsPage.Row r : s.rows()) {
						if (r instanceof SettingsPage.Note) {
							continue;
						}
						String hay = (r.label().getString() + " "
							+ (r.description() == null ? "" : r.description().getString()) + " "
							+ s.title().getString() + " " + e.name().getString()).toLowerCase(Locale.ROOT);
						out.add(new SettingHit(e, s.title(), r, hay));
					}
				}
			}
			this.settingIndex = out;
		}
		return this.settingIndex;
	}

	private List<SettingHit> settingMatches(String q) {
		List<SettingHit> out = new ArrayList<>();
		String[] words = q.toLowerCase(Locale.ROOT).trim().split("\\s+");
		for (SettingHit h : settingIndex()) {
			boolean all = true;
			for (String w : words) {
				if (!h.hay().contains(w)) {
					all = false;
					break;
				}
			}
			if (all) {
				out.add(h);
				if (out.size() >= 8) {
					break;
				}
			}
		}
		return out;
	}

	private void openSetting(SettingHit h) {
		selectedId = h.mod().id();
		showUpdates = false;
		showHistory = false;
		scroll = 0;
		this.search.setFocused(false);
		this.pendingQuery = h.row().label().getString();
		SettingsList.flash(h.row().label().getString());
	}

	/** Ergebniszeilen unter den Karten; gibt die Unterkante zurueck. */
	private int renderSettingHits(DrawContext ctx, List<SettingHit> hits, int y, int mouseX, int mouseY) {
		this.settingHits.clear();
		this.settingHitRows.clear();
		if (hits.isEmpty()) {
			return y;
		}
		txt(ctx, Text.translatable("lumilib.search.settings").getString(), cx, y, 13 * k, P(C_MUTED), true);
		y += s(28);
		int rh = s(56);
		for (SettingHit h : hits) {
			boolean over = Draw.inside(mouseX, mouseY, cx, y, cw, rh) && mouseY >= gridTop() && mouseY < listBottom;
			outline(ctx, cx, y, cw, rh, s(10), over ? P(C_CARD_LINE_HOVER) : P(C_CARD_LINE),
				over ? P(C_CARD_HOVER) : P(C_CARD), 1);
			int is = s(32);
			drawModIcon(ctx, h.mod(), cx + s(14), y + (rh - is) / 2, is);
			float tx = cx + 60 * k;
			String path = h.mod().name().getString() + "  ·  " + h.section().getString();
			txt(ctx, fit(path, 11.5F * k, false, cw - 260 * k), tx, y + 12 * k, 11.5F * k, P(C_MUTED), false);
			txt(ctx, fit(h.row().label().getString(), 14.5F * k, true, cw - 260 * k), tx, y + 30 * k, 14.5F * k,
				P(C_TEXT), true);
			String val = SettingsSnapshot.display(h.row(), SettingsSnapshot.value(h.row()));
			if (!val.isEmpty()) {
				float vw = txtW(val, 13 * k, false);
				txtMid(ctx, val, cx + cw - 40 * k - vw, y + rh / 2.0F, 13 * k, P(C_BODY), false);
			}
			icon(ctx, "expand", cx + cw - 30 * k, y + rh / 2.0F - 8 * k, 16 * k, over ? P(C_TEXT) : P(C_FAINT));
			this.settingHits.add(new TileHit(cx, y, cw, rh, h.mod().id()));
			this.settingHitRows.add(h);
			y += rh + s(10);
		}
		return y;
	}

	// ------------------------------------------------------------------
	// Verlauf beobachten (auf jeder Mod-Seite)
	// ------------------------------------------------------------------

	@Nullable
	private java.util.Map<String, Object> trackSnap;
	@Nullable
	private String trackOwner;

	private void trackChanges(HubEntry mod, @Nullable SettingsPage page) {
		if (page == null) {
			this.trackSnap = null;
			return;
		}
		if (!mod.id().equals(this.trackOwner) || this.trackSnap == null) {
			this.trackOwner = mod.id();
			this.trackSnap = SettingsSnapshot.of(page);
			return;
		}
		// Erst eintragen, wenn der Wert steht: nicht waehrend des Ziehens
		// und nicht, solange der Farbwaehler offen ist.
		if (mouseDown() || ColourPopup.isOpen()) {
			return;
		}
		java.util.Map<String, Object> now = SettingsSnapshot.of(page);
		if (!now.equals(this.trackSnap)) {
			History.diff(mod.id(), mod.name(), page, this.trackSnap, now);
			this.settingIndex = null;
		}
		this.trackSnap = now;
	}

	// ------------------------------------------------------------------
	// Seite "Verlauf"
	// ------------------------------------------------------------------

	private void renderHistory(DrawContext ctx, int mouseX, int mouseY) {
		this.pageHits.clear();
		pageTitle(ctx, "lumilib.history.title");
		List<History.Change> list = History.list();
		if (list.isEmpty()) {
			Ui.drawTop(ctx, this.textRenderer, Ui.text(Text.translatable("lumilib.history.empty").getString()),
				cx, listTop + 4, Ui.TOP_BODY, Theme.TEXT_MUTED);
			Ui.drawTop(ctx, this.textRenderer, Ui.small(Text.translatable("lumilib.history.hint").getString()),
				cx, listTop + 4 + Ui.advance(Ui.BODY_H, Ui.BODY_D, 3), Ui.TOP_SMALL, Theme.TEXT_FAINT);
			this.contentHeight = 0;
			return;
		}
		int rowH = 42;
		int gap = 6;
		this.contentHeight = list.size() * (rowH + gap);
		int maxScroll = Math.max(0, contentHeight - (listBottom - listTop));
		scroll = Math.min(scroll, maxScroll);
		ctx.enableScissor(cx, listTop, cx + cw, listBottom);
		Sdf.clip(new ScreenRect(cx, listTop, cw, listBottom - listTop));
		long now = System.currentTimeMillis();
		String undo = Text.translatable("lumilib.history.undo").getString();
		for (int i = 0; i < list.size(); i++) {
			History.Change c = list.get(i);
			int y = listTop + i * (rowH + gap) - scroll;
			if (y + rowH < listTop || y > listBottom) {
				continue;
			}
			Surface.glassCard(ctx, cx, y, cw, rowH, Theme.CARD);
			int right = cx + cw - Metrics.SET_INSET;
			int bw = pageButton(ctx, undo, right, y + (rowH - 20) / 2, 20, false, mouseX, mouseY, () -> {
				History.undo(c);
				this.trackSnap = null;
				this.settingIndex = null;
			});
			right -= bw + 14;
			// Alt -> neu, der Pfeil als Icon (die Schrift hat kein Pfeilzeichen).
			Text bt = Ui.text(SettingsSnapshot.display(c.row(), c.before()));
			Text at = Ui.bold(SettingsSnapshot.display(c.row(), c.after()));
			int aw = this.textRenderer.getWidth(at);
			int bwid = this.textRenderer.getWidth(bt);
			int cwid = bwid + 22 + aw;
			Ui.drawCenteredLine(ctx, this.textRenderer, at, right - aw, y + rowH / 2, Ui.BODY_H, Ui.BODY_D,
				Ui.TOP_BODY, Theme.TEXT);
			icon(ctx, "forward", right - aw - 17, y + rowH / 2.0F - 6, 12, Theme.TEXT_FAINT);
			Ui.drawCenteredLine(ctx, this.textRenderer, bt, right - cwid, y + rowH / 2, Ui.BODY_H, Ui.BODY_D,
				Ui.TOP_BODY, Theme.TEXT_MUTED);
			int tx = cx + Metrics.SET_INSET;
			int top = y + (rowH - (Ui.advance(Ui.BODY_H, Ui.BODY_D, 2) + Ui.SMALL_H)) / 2;
			int room = right - cwid - 20 - tx;
			Ui.drawTop(ctx, this.textRenderer, Ui.bold(Ui.fitBold(this.textRenderer, c.label().getString(), room)),
				tx, top, Ui.TOP_BODY, Theme.TEXT);
			String meta = c.modName().getString() + "  ·  " + ago(now - c.at());
			Ui.drawTop(ctx, this.textRenderer, Ui.small(Ui.fitSmall(this.textRenderer, meta, room)),
				tx, top + Ui.advance(Ui.BODY_H, Ui.BODY_D, 2), Ui.TOP_SMALL, Theme.TEXT_FAINT);
		}
		Sdf.clip(null);
		ctx.disableScissor();
	}

	private static String ago(long ms) {
		long s0 = ms / 1000L;
		if (s0 < 60) {
			return Text.translatable("lumilib.history.now").getString();
		}
		long m = s0 / 60;
		if (m < 60) {
			return Text.translatable("lumilib.history.minutes", m).getString();
		}
		return Text.translatable("lumilib.history.hours", m / 60).getString();
	}

	// ------------------------------------------------------------------
	// Seite "Updates": Mod Menu + lumitier.dev
	// ------------------------------------------------------------------

	/** Aufgeklappte Changelogs, fuer die Spielsitzung. */
	private static final java.util.Set<String> OPEN_LOGS = new java.util.HashSet<>();

	private record MdLine(String text, int kind) {}

	/** Markdown grob in Zeilen: 1 Ueberschrift, 2 Aufzaehlung, 0 Text, 3 Leerzeile. */
	private static List<MdLine> markdown(String md) {
		List<MdLine> out = new ArrayList<>();
		if (md == null) {
			return out;
		}
		for (String raw : md.replace("\r", "").split("\n")) {
			String l = raw.strip();
			if (l.startsWith("<!--")) {
				continue;
			}
			int kind = 0;
			if (l.isEmpty()) {
				kind = 3;
			} else if (l.startsWith("#")) {
				kind = 1;
				l = l.replaceFirst("^#+\\s*", "");
			} else if (l.startsWith("- ") || l.startsWith("* ")) {
				kind = 2;
				l = l.substring(2);
			}
			l = l.replaceAll("\\*\\*([^*]+)\\*\\*", "$1").replaceAll("`([^`]+)`", "$1")
				.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1").replace("*", "");
			if (kind == 3) {
				if (!out.isEmpty() && out.get(out.size() - 1).kind() != 3) {
					out.add(new MdLine("", 3));
				}
			} else {
				out.add(new MdLine(l, kind));
			}
		}
		return out;
	}

	/** Zeichnet Markdown umbrochen ab y; draw=false misst nur. Gibt die Unterkante zurueck. */
	/** Sichtbarer Bereich fuer drawMarkdown (Zeilen ausserhalb werden nicht gezeichnet). */
	private int mdMin = Integer.MIN_VALUE, mdMax = Integer.MAX_VALUE;

	private int drawMarkdown(DrawContext ctx, List<MdLine> lines, int x, int y, int w, boolean drawAll, int maxLines) {
		int lh = Ui.advance(Ui.BODY_H, Ui.BODY_D, 4);
		int count = 0;
		for (MdLine l : lines) {
			if (count >= maxLines) {
				break;
			}
			if (l.kind() == 3) {
				y += lh / 2;
				continue;
			}
			if (l.kind() == 1) {
				y += 2;
				if (drawAll && y >= mdMin && y + lh <= mdMax) {
					Ui.drawTop(ctx, this.textRenderer, Ui.bold(Ui.fitBold(this.textRenderer, l.text(), w)), x, y,
						Ui.TOP_BODY, Theme.TEXT);
				}
				y += lh + 2;
				count++;
				continue;
			}
			int indent = l.kind() == 2 ? 12 : 0;
			List<String> wrapped = Ui.wrap(this.textRenderer, l.text(), w - indent);
			for (int i = 0; i < wrapped.size() && count < maxLines; i++) {
				if (drawAll && y >= mdMin && y + lh <= mdMax) {
					if (i == 0 && l.kind() == 2) {
						icon(ctx, "dot", x - 1, y - 1, 11, Theme.TEXT_FAINT);
					}
					Ui.drawTop(ctx, this.textRenderer, Ui.text(wrapped.get(i)), x + indent, y, Ui.TOP_BODY,
						Theme.TEXT_MUTED);
				}
				y += lh;
				count++;
			}
		}
		return y;
	}

	private static String day(String iso) {
		return iso == null || iso.length() < 10 ? "" : iso.substring(0, 10);
	}

	private void renderUpdates(DrawContext ctx, int mouseX, int mouseY) {
		this.pageHits.clear();
		long nowMs = Anim.now();
		if (nowMs - this.updatesFetchedAt > 2000L) {
			this.updatesFetchedAt = nowMs;
			SiteFeed.refresh();
			try {
				this.updateItems = FabricLoader.getInstance().isModLoaded("modmenu")
					? ModMenuUpdates.list() : List.of();
			} catch (Throwable t) {
				this.updateItems = List.of();
			}
		}
		pageTitle(ctx, "lumilib.updates.title");
		if (FabricLoader.getInstance().isModLoaded("modmenu")) {
			int by = cy + (Metrics.TITLE_H - 22) / 2;
			pageButton(ctx, Text.translatable("lumilib.updates.open_mod_menu").getString(), headerRight(), by, 22,
				false, mouseX, mouseY, () -> {
					try {
						if (this.client != null) {
							this.client.setScreen(ModMenuUpdates.screen(this));
						}
					} catch (Throwable t) {
						LumiLib.LOGGER.warn("[LumiLib] Could not open Mod Menu.", t);
					}
				});
		}
		ctx.enableScissor(cx, listTop, cx + cw, listBottom);
		Sdf.clip(new ScreenRect(cx, listTop, cw, listBottom - listTop));
		int y = listTop - scroll;
		int pad = Metrics.SET_INSET;
		String lang = net.minecraft.client.MinecraftClient.getInstance().getLanguageManager().getLanguage();

		// --- Verfuegbare Updates ---
		y = sectionHead(ctx, "lumilib.updates.section.available", cx, y);
		java.util.Set<String> covered = new java.util.HashSet<>();
		List<Object[]> ups = new ArrayList<>();
		for (SiteFeed.Mod m : SiteFeed.mods()) {
			if (!FabricLoader.getInstance().isModLoaded(m.id())) {
				continue;
			}
			String inst = installedVersion(m.id());
			SiteFeed.Rel r = SiteFeed.newer(m, inst);
			if (r != null) {
				ups.add(new Object[] { m.id(), m.name(), SiteFeed.core(inst), r.version(), r.prerelease(), m.page() });
				covered.add(m.id());
			}
		}
		for (ModMenuUpdates.Item it : this.updateItems) {
			if (covered.contains(it.id())) {
				continue;
			}
			ups.add(new Object[] { it.id(), it.name(), it.installed(), it.latest(), !"RELEASE".equals(it.channel()), it.link() });
		}
		if (ups.isEmpty()) {
			Ui.drawTop(ctx, this.textRenderer, Ui.text(Text.translatable("lumilib.updates.all_current").getString()),
				cx, y, Ui.TOP_BODY, Theme.TEXT_MUTED);
			y += Ui.advance(Ui.BODY_H, Ui.BODY_D, 3) + 10;
		}
		int rowH = 42;
		for (Object[] u : ups) {
			Surface.glassCard(ctx, cx, y, cw, rowH, Theme.CARD);
			HubEntry he = new HubEntry((String) u[0], Text.literal((String) u[1]), (String) u[2], Text.empty(),
				HubEntry.State.PRESENT, null, null);
			drawModIcon(ctx, he, cx + pad, y + (rowH - 22) / 2, 22);
			String link = (String) u[5];
			int right = cx + cw - pad;
			if (link != null && !link.isEmpty()) {
				int bw = pageButton(ctx, Text.translatable("lumilib.updates.download").getString(), right,
					y + (rowH - 20) / 2, 20, true, mouseX, mouseY, () -> openLink(link));
				right -= bw + 12;
			}
			int tx = cx + pad + 32;
			int top = y + (rowH - (Ui.advance(Ui.BODY_H, Ui.BODY_D, 2) + Ui.SMALL_H)) / 2;
			Ui.drawTop(ctx, this.textRenderer, Ui.bold(Ui.fitBold(this.textRenderer, (String) u[1], right - tx)),
				tx, top, Ui.TOP_BODY, Theme.TEXT);
			String latest = (String) u[3];
			String v = latest.isEmpty()
				? Text.translatable("lumilib.updates.installed_only", u[2]).getString()
				: Text.translatable("lumilib.updates.from_to", u[2], latest).getString();
			if (Boolean.TRUE.equals(u[4])) {
				v += "  ·  " + Text.translatable("lumilib.updates.channel.beta").getString();
			}
			Ui.drawTop(ctx, this.textRenderer, Ui.small(Ui.fitSmall(this.textRenderer, v, right - tx)), tx,
				top + Ui.advance(Ui.BODY_H, Ui.BODY_D, 2), Ui.TOP_SMALL, Theme.TEXT_FAINT);
			y += rowH + 6;
		}
		y += 14;

		// --- Neu von Lumitier ---
		y = sectionHead(ctx, "lumilib.updates.section.new", cx, y);
		List<SiteFeed.Mod> fresh = new ArrayList<>();
		for (SiteFeed.Mod m : SiteFeed.mods()) {
			if (!FabricLoader.getInstance().isModLoaded(m.id())) {
				fresh.add(m);
			}
		}
		String status = !LumiLib.cfg.siteFeed ? "lumilib.updates.feed_off"
			: SiteFeed.mods().isEmpty() ? (SiteFeed.failed() ? "lumilib.updates.feed_offline" : "lumilib.updates.feed_loading")
			: fresh.isEmpty() ? "lumilib.updates.all_installed" : null;
		if (status != null) {
			Ui.drawTop(ctx, this.textRenderer, Ui.text(Text.translatable(status).getString()), cx, y, Ui.TOP_BODY,
				Theme.TEXT_MUTED);
			y += Ui.advance(Ui.BODY_H, Ui.BODY_D, 3) + 10;
		}
		int newH = 48;
		for (SiteFeed.Mod m : fresh) {
			Surface.glassCard(ctx, cx, y, cw, newH, Theme.CARD);
			HubEntry he = new HubEntry(m.id(), Text.literal(m.name()), "", Text.empty(), HubEntry.State.MISSING,
				m.page(), null);
			drawModIcon(ctx, he, cx + pad, y + (newH - 28) / 2, 28);
			int right = cx + cw - pad;
			int bw = pageButton(ctx, Text.translatable("lumilib.updates.view").getString(), right,
				y + (newH - 20) / 2, 20, false, mouseX, mouseY, () -> openLink(m.page()));
			right -= bw + 12;
			int tx = cx + pad + 38;
			int top = y + (newH - (Ui.advance(Ui.BODY_H, Ui.BODY_D, 2) + Ui.SMALL_H)) / 2;
			String name = m.name() + ("plugin".equals(m.kind())
				? "  ·  " + Text.translatable("lumilib.updates.plugin").getString() : "");
			Ui.drawTop(ctx, this.textRenderer, Ui.bold(Ui.fitBold(this.textRenderer, name, right - tx)), tx, top,
				Ui.TOP_BODY, Theme.TEXT);
			Ui.drawTop(ctx, this.textRenderer, Ui.small(Ui.fitSmall(this.textRenderer, m.summaryFor(lang), right - tx)),
				tx, top + Ui.advance(Ui.BODY_H, Ui.BODY_D, 2), Ui.TOP_SMALL, Theme.TEXT_FAINT);
			y += newH + 6;
		}
		y += 14;

		// --- Changelogs ---
		if (!SiteFeed.mods().isEmpty()) {
			y = sectionHead(ctx, "lumilib.updates.section.changelogs", cx, y);
			List<SiteFeed.Mod> logs = new ArrayList<>(SiteFeed.mods());
			logs.sort((a, b) -> Boolean.compare(!FabricLoader.getInstance().isModLoaded(a.id()),
				!FabricLoader.getInstance().isModLoaded(b.id())));
			for (SiteFeed.Mod m : logs) {
				if (m.releases() == null || m.releases().isEmpty()) {
					continue;
				}
				boolean open = OPEN_LOGS.contains(m.id());
				int headH = 40;
				int bodyW = cw - pad * 2;
				int bodyH = 0;
				if (open) {
					int yy = 0;
					for (int i = 0; i < Math.min(3, m.releases().size()); i++) {
						SiteFeed.Release r = m.releases().get(i);
						yy += 8 + Ui.advance(Ui.BODY_H, Ui.BODY_D, 6);
						yy = drawMarkdown(ctx, markdown(r.notes()), 0, yy, bodyW, false, 40) + 10;
					}
					bodyH = yy + 4;
				}
				int h = headH + bodyH;
				Surface.glassCard(ctx, cx, y, cw, h, Theme.CARD);
				boolean overHead = Draw.inside(mouseX, mouseY, cx, y, cw, headH) && mouseY >= pTop && mouseY < pBottom;
				HubEntry he = new HubEntry(m.id(), Text.literal(m.name()), "", Text.empty(),
					FabricLoader.getInstance().isModLoaded(m.id()) ? HubEntry.State.PRESENT : HubEntry.State.MISSING,
					m.page(), null);
				drawModIcon(ctx, he, cx + pad, y + (headH - 22) / 2, 22);
				SiteFeed.Release last = m.releases().get(0);
				Ui.drawCenteredLine(ctx, this.textRenderer, Ui.bold(m.name()), cx + pad + 32, y + headH / 2,
					Ui.BODY_H, Ui.BODY_D, Ui.TOP_BODY, Theme.TEXT);
				String meta = "v" + last.version() + "  ·  " + day(last.date());
				Text mt = Ui.small(meta);
				int mw = this.textRenderer.getWidth(mt);
				Ui.drawCenteredLine(ctx, this.textRenderer, mt, cx + cw - pad - 22 - mw, y + headH / 2, Ui.SMALL_H,
					Ui.SMALL_D, Ui.TOP_SMALL, Theme.TEXT_FAINT);
				icon(ctx, open ? "collapse" : "open", cx + cw - pad - 12, y + (headH - 12) / 2.0F, 12,
					overHead ? Theme.TEXT : Theme.TEXT_MUTED);
				this.pageHits.add(new PageHit(cx, y, cw, headH, () -> {
					if (!OPEN_LOGS.remove(m.id())) {
						OPEN_LOGS.add(m.id());
					}
				}));
				if (open) {
					int yy = y + headH;
					Draw.hLine(ctx, cx + pad, yy, cw - pad * 2, Theme.DIVIDER);
					for (int i = 0; i < Math.min(3, m.releases().size()); i++) {
						SiteFeed.Release r = m.releases().get(i);
						yy += 8;
						String head = "v" + r.version() + (r.prerelease()
							? "  ·  " + Text.translatable("lumilib.updates.channel.beta").getString() : "")
							+ "  ·  " + day(r.date());
						Ui.drawTop(ctx, this.textRenderer, Ui.bold(head), cx + pad, yy, Ui.TOP_BODY, Theme.TEXT);
						yy += Ui.advance(Ui.BODY_H, Ui.BODY_D, 6);
						yy = drawMarkdown(ctx, markdown(r.notes()), cx + pad, yy, bodyW, true, 40) + 10;
					}
				}
				y += h + 6;
			}
		}
		Sdf.clip(null);
		ctx.disableScissor();
		this.contentHeight = y + scroll - listTop;
		int maxScroll = Math.max(0, contentHeight - (listBottom - listTop));
		if (scroll > maxScroll) {
			scroll = maxScroll;
		}
	}

	// ------------------------------------------------------------------
	// "Was ist neu" - nach einem Update einmal, sonst ueber die Leiste
	// ------------------------------------------------------------------

	@Nullable
	private List<MdLine> whatsNew;
	private int wnScroll;
	private int wnContentH;
	private int wnBtnX, wnBtnY, wnBtnW, wnBtnH;
	private int wnX, wnY, wnW, wnH;

	private void checkWhatsNew() {
		String v = LumiLib.version();
		String seen = LumiLib.cfg.lastSeenVersion == null ? "" : LumiLib.cfg.lastSeenVersion;
		if (!v.equals(seen)) {
			LumiLib.cfg.lastSeenVersion = v;
			LumiLib.save();
			// Erste Installation: kein "neu", alles ist neu.
			if (!seen.isEmpty()) {
				openWhatsNew();
			}
		}
	}

	private void openWhatsNew() {
		String md = "";
		try (var in = net.minecraft.client.MinecraftClient.getInstance().getResourceManager()
				.open(Identifier.of(LumiLib.MOD_ID, "whats_new.md"))) {
			md = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
		} catch (Exception e) {
			md = Text.translatable("lumilib.whatsnew.missing").getString();
		}
		this.whatsNew = markdown(md);
		this.wnScroll = 0;
	}

	private float wnCx() {
		return px + pw / 2.0F;
	}

	private float wnCy() {
		return py + ph / 2.0F;
	}

	private double wnMx(double mx) {
		return (mx - wnCx()) / pageS;
	}

	private double wnMy(double my) {
		return (my - wnCy()) / pageS;
	}

	private void renderWhatsNew(DrawContext ctx, int mouseX, int mouseY) {
		List<MdLine> lines = this.whatsNew;
		if (lines == null) {
			return;
		}
		int w = 460;
		int h = Math.min(400, Math.round(ph / pageS) - 50);
		this.wnX = -w / 2;
		this.wnY = -h / 2;
		this.wnW = w;
		this.wnH = h;
		int lmx = (int) Math.floor(wnMx(mouseX));
		int lmy = (int) Math.floor(wnMy(mouseY));
		var pose = ctx.getMatrices();
		pose.pushMatrix();
		pose.translate(wnCx(), wnCy());
		pose.scale(pageS, pageS);
		try {
			Surface.shadowPanel(ctx, wnX, wnY, w, h, Theme.SHADOW_SPREAD, Theme.SHADOW_OFFSET, Theme.SHADOW);
			// Deckend: Das Fenster liegt ueber den Karten, die sollen nicht durchscheinen.
			int solid = 0xFF000000 | (Theme.PANEL & 0xFFFFFF);
			if (!Surface.glassPanel(ctx, wnX, wnY, w, h, solid)) {
				Surface.panel(ctx, wnX, wnY, w, h, solid);
			}
			Surface.rimPanel(ctx, wnX, wnY, w, h, Theme.RIM);
			int x = wnX + 20;
			Ui.drawTop(ctx, this.textRenderer,
				Ui.title(Text.translatable("lumilib.whatsnew.title", LumiLib.version()).getString()),
				x, wnY + 18, Ui.TOP_TITLE, Theme.TEXT);
			int top = wnY + 18 + Ui.TITLE_H + 14;
			int bottom = wnY + h - 48;
			this.wnContentH = drawMarkdown(ctx, lines, 0, 0, w - 40, false, 400);
			int maxS = Math.max(0, wnContentH - (bottom - top));
			this.wnScroll = Math.max(0, Math.min(maxS, this.wnScroll));
			this.mdMin = top;
			this.mdMax = bottom;
			drawMarkdown(ctx, lines, x, top - wnScroll, w - 40, true, 400);
			this.mdMin = Integer.MIN_VALUE;
			this.mdMax = Integer.MAX_VALUE;

			String ok = Text.translatable("lumilib.whatsnew.ok").getString();
			Text ot = Ui.bold(ok);
			this.wnBtnW = this.textRenderer.getWidth(ot) + 28;
			this.wnBtnH = 24;
			this.wnBtnX = wnX + w - 20 - wnBtnW;
			this.wnBtnY = wnY + h - 16 - wnBtnH;
			boolean over = Draw.inside(lmx, lmy, wnBtnX, wnBtnY, wnBtnW, wnBtnH);
			Draw.roundedRect(ctx, wnBtnX, wnBtnY, wnBtnW, wnBtnH, 6,
				over ? Anim.mix(Theme.TOGGLE_ON, 0xFFFFFFFF, 0.12F) : Theme.TOGGLE_ON);
			Ui.drawCenteredLine(ctx, this.textRenderer, ot, wnBtnX + 14, wnBtnY + wnBtnH / 2, Ui.BODY_H, Ui.BODY_D,
				Ui.TOP_BODY, 0xFFFFFFFF);
			Text more = Ui.small(Text.translatable("lumilib.whatsnew.more").getString());
			Ui.drawCenteredLine(ctx, this.textRenderer, more, x, wnBtnY + wnBtnH / 2, Ui.SMALL_H, Ui.SMALL_D,
				Ui.TOP_SMALL, Theme.TEXT_FAINT);
		} finally {
			pose.popMatrix();
		}
	}

	/** Klick bei offenem "Was ist neu": Knopf oder daneben schliesst. */
	private boolean clickWhatsNew(double mx, double my) {
		if (this.whatsNew == null) {
			return false;
		}
		double lx = wnMx(mx);
		double ly = wnMy(my);
		if (Draw.inside(lx, ly, wnBtnX, wnBtnY, wnBtnW, wnBtnH) || !Draw.inside(lx, ly, wnX, wnY, wnW, wnH)) {
			this.whatsNew = null;
		}
		return true;
	}

	// ------------------------------------------------------------------
	// Tastatur in der Uebersicht
	// ------------------------------------------------------------------

	/** Gewaehlte Karte per Pfeiltasten, -1 = keine. */
	private int kbFocus = -1;

	private boolean overviewKey(int key) {
		if (!onOverview() || this.cards.isEmpty()) {
			return false;
		}
		int n = this.cards.size();
		int cols = Math.max(1, this.tileCols);
		int f = this.kbFocus;
		switch (key) {
			case org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT -> f = f < 0 ? 0 : Math.min(n - 1, f + 1);
			case org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT -> f = f < 0 ? 0 : Math.max(0, f - 1);
			case org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN -> f = f < 0 ? 0 : Math.min(n - 1, f + cols);
			case org.lwjgl.glfw.GLFW.GLFW_KEY_UP -> f = f < 0 ? 0 : Math.max(0, f - cols);
			case org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER -> {
				if (f >= 0 && f < n) {
					selectedId = this.cards.get(f).id();
					scroll = 0;
					this.kbFocus = -1;
					return true;
				}
				return false;
			}
			default -> {
				return false;
			}
		}
		this.kbFocus = f;
		// Sichtbar halten
		int gap = s(12);
		int rowTop = (f / cols) * (tileH + gap);
		int view = listBottom - gridTop();
		if (rowTop < scroll) {
			scroll = rowTop;
		} else if (rowTop + tileH > scroll + view) {
			scroll = rowTop + tileH - view;
		}
		return true;
	}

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
	// AUFBAU "EIGENE LINIE"
	//
	// Kopfleiste oben (Marke, Seiten, Suche, Konto, Schliessen), links
	// eine ausklappbare Leiste mit allen Mods, rechts der Inhalt und
	// darunter eine Statuszeile. Karten statt Kacheln: Icon links, daneben
	// Name, ein Satz Beschreibung und die Eckdaten.
	//
	// Alle Masse stammen aus einem Entwurf mit 1560 x 800 Pixeln und
	// werden mit k = Fensterbreite / 1560 umgerechnet. So stimmen die
	// Verhaeltnisse bei jeder Aufloesung und GUI-Groesse.
	// ==================================================================

	/**
	 * Feiner zeichnen als die anderen LumiLib-Fenster: Bei 1080p kommt ein
	 * Bildschirmpixel auf einen eigenen (ScaledScreen rundet auf ganze
	 * Zahlen, damit nichts weich wird). Die Masse rechnen mit k ohnehin von
	 * der Fensterbreite aus.
	 */
	@Override
	protected float densityFactor() {
		return 0.6F;
	}

	private static final float REF_W = 1560.0F;
	private static final float REF_H = 800.0F;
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

	// Palette: Graphit mit einem Hauch Blau. Drei Flaechenstufen
	// (Leisten < Fenster < Karten), Linien eine Stufe heller als die
	// Flaeche, auf der sie liegen.
	private static final int C_WIN = 0xFF14171C;
	private static final int C_BAR = 0xFF101317;
	private static final int C_LINE = 0xFF22262D;
	private static final int C_BORDER = 0xFF262A32;
	private static final int C_FIELD = 0xFF1C2027;
	private static final int C_FIELD_LINE = 0xFF2A2F38;
	private static final int C_CARD = 0xFF1A1E24;
	private static final int C_CARD_HOVER = 0xFF1E232B;
	private static final int C_CARD_LINE = 0xFF242931;
	private static final int C_CARD_LINE_HOVER = 0xFF323844;
	private static final int C_TEXT = 0xFFF1F3F7;
	private static final int C_BODY = 0xFFC9CED8;
	private static final int C_MUTED = 0xFF8C94A1;
	private static final int C_FAINT = 0xFF5F6673;
	private static final int C_OK = 0xFF5FD08A;
	private static final int C_HEART = 0xFFFF5A7A;

	/**
	 * Heller Modus: jede dunkle Farbe oben hat ein helles Gegenstueck.
	 * Gezeichnet wird immer mit P(dunkle Farbe) - so bleibt der Code
	 * lesbar und beide Modi koennen nicht auseinanderlaufen.
	 */
	private static final java.util.Map<Integer, Integer> LIGHT = new java.util.HashMap<>();
	static {
		LIGHT.put(0xFF14171C, 0xFFF5F6F8);
		LIGHT.put(0xFF101317, 0xFFFFFFFF);
		LIGHT.put(0xFF22262D, 0xFFE5E8EC);
		LIGHT.put(0xFF262A32, 0xFFD8DCE2);
		LIGHT.put(0xFF1C2027, 0xFFF0F2F5);
		LIGHT.put(0xFF2A2F38, 0xFFDCE0E6);
		LIGHT.put(0xFF1A1E24, 0xFFFFFFFF);
		LIGHT.put(0xFF1E232B, 0xFFFAFBFC);
		LIGHT.put(0xFF242931, 0xFFE3E6EB);
		LIGHT.put(0xFF323844, 0xFFC8CDD5);
		LIGHT.put(0xFFF1F3F7, 0xFF14171C);
		LIGHT.put(0xFFC9CED8, 0xFF3A404A);
		LIGHT.put(0xFF8C94A1, 0xFF6A7280);
		LIGHT.put(0xFF5F6673, 0xFFA3AAB5);
		LIGHT.put(0xFF5FD08A, 0xFF1A9A55);
		LIGHT.put(0xFFFF5A7A, 0xFFE5405E);
		LIGHT.put(0xFF7B8390, 0xFF6E7684);
		LIGHT.put(0xFF353B46, 0xFFC3C9D1);
		LIGHT.put(0xFF262B34, 0xFFE6E9EE);
		LIGHT.put(0xFF232832, 0xFFEEF0F4);
		LIGHT.put(0xFF181C22, 0xFFF1F3F6);
		LIGHT.put(0xFFE9ECF3, 0xFF15181D);
		LIGHT.put(0xFF111318, 0xFFFFFFFF);
		LIGHT.put(0xFF5A5F68, 0xFFB9BFC8);
		LIGHT.put(0xFFB7BDC8, 0xFF4A515C);
		LIGHT.put(0xFFB3B9C4, 0xFF3E444E);
		LIGHT.put(0xFFAAB1BD, 0xFF5A616C);
		LIGHT.put(0xFF9BA2AE, 0xFF5F6673);
		LIGHT.put(0xFF9AA1AD, 0xFF5F6673);
		LIGHT.put(0xFF8D95A2, 0xFF6E7684);
		LIGHT.put(0xFF8A919D, 0xFF7A818D);
		LIGHT.put(0xFF7F8794, 0xFF8A919D);
		LIGHT.put(0xFF7A818D, 0xFF9AA1AD);
		LIGHT.put(0xFF737B88, 0xFF8A919D);
		LIGHT.put(0xFF262B33, 0xFFDDE1E7);
		LIGHT.put(0xFF242932, 0xFFEEF0F4);
		LIGHT.put(0xFF222730, 0xFFF4F5F8);
		LIGHT.put(0xFF22272F, 0xFFE9ECF0);
		LIGHT.put(0xFF1F2430, 0xFFE8ECFB);
	}

	private static int P(int dark) {
		if (Theme.isDark()) {
			return dark;
		}
		Integer l = LIGHT.get(dark);
		return l == null ? dark : l;
	}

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

	/** Kuerzt mit "…", bis der Text in maxW passt. */
	private String fit(String str, float px, boolean bold, float maxW) {
		if (txtW(str, px, bold) <= maxW) {
			return str;
		}
		String s0 = str;
		while (s0.length() > 1 && txtW(s0 + "…", px, bold) > maxW) {
			s0 = s0.substring(0, s0.length() - 1);
		}
		return s0.stripTrailing() + "…";
	}

	private void icon(DrawContext ctx, String name, float x, float y, float size, int argb) {
		com.lumitier.lumilib.client.gpu.SdfIcons.draw(ctx, name, x, y, size, argb);
	}

	private boolean rrect(DrawContext ctx, int x, int y, int w, int h, int r, int argb) {
		if (w <= 0 || h <= 0) {
			return false;
		}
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

	// ------------------------------------------------------------------
	// Masse
	// ------------------------------------------------------------------

	/** Kopfleiste, Statuszeile. */
	private int topH, statusY, statusH;
	/** Seitenleiste: 0 = eingeklappt (nur Icons), 1 = offen. */
	private float sideAnim = -1.0F;
	private int sideScroll;
	private int sideListTop, sideListBottom, sideListHeight;

	private static final float SIDE_OPEN = 232.0F;
	private static final float SIDE_SHUT = 64.0F;

	/** Fenster, Seitenleiste und Inhaltsbereich - laeuft jedes Bild, weil die Leiste animiert. */
	private void layoutLauncher() {
		float pwF = this.width * 0.81F;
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

		float target = LumiLib.cfg.sidebarOpen ? 1.0F : 0.0F;
		if (this.sideAnim < 0.0F) {
			this.sideAnim = target;
		}
		this.topH = s(64);
		this.statusH = s(34);
		int sideW = Math.round((SIDE_SHUT + (SIDE_OPEN - SIDE_SHUT) * Anim.easeOut(this.sideAnim)) * k);

		this.sx = this.px;
		this.sy = this.py + this.topH;
		this.sw = sideW;
		this.sh = this.ph - this.topH;

		this.cx = this.px + sideW + s(26);
		this.cy = this.py + this.topH + s(22);
		this.cw = this.px + this.pw - s(26) - this.cx;
		this.statusY = this.py + this.ph - this.statusH;
		this.ch = this.statusY - this.cy;

		int gap = s(12);
		this.tileCols = this.cw >= s(900) ? 3 : 2;
		this.tileW = (this.cw - gap * (this.tileCols - 1)) / this.tileCols;
		this.tileH = s(112);

		this.listTop = cy + s(48) + s(14);
		this.listBottom = this.statusY - s(8);

		// Einstellungsseiten etwa ein Drittel groesser als ihre Grundmasse,
		// im Verhaeltnis zur Fensterbreite (siehe inPage).
		this.pageS = Math.max(0.75F, 1.35F * k);
		if (Math.abs(this.pageS - 1.0F) < 0.04F) {
			this.pageS = 1.0F;
		}

		// Fuer die Update-Seite (alte Karten).
		this.cols = 3;
		this.colW = (cw - Metrics.CARD_GAP * 2) / 3;
	}

	/** Die Seitenleiste laeuft in rund 160 ms auf ihr Ziel zu. */
	private void stepSidebar() {
		float target = LumiLib.cfg.sidebarOpen ? 1.0F : 0.0F;
		if (this.sideAnim < 0.0F || !Anim.enabled()) {
			this.sideAnim = target;
			return;
		}
		float step = this.frameDt / 160.0F;
		if (this.sideAnim < target) {
			this.sideAnim = Math.min(target, this.sideAnim + step);
		} else if (this.sideAnim > target) {
			this.sideAnim = Math.max(target, this.sideAnim - step);
		}
	}

	private void renderPanel(DrawContext ctx, int mouseX, int mouseY) {
		int r = s(12);
		Surface.shadowPanel(ctx, px, py, pw, ph, Theme.SHADOW_SPREAD, Theme.SHADOW_OFFSET, Theme.SHADOW);
		outline(ctx, px, py, pw, ph, r, P(C_BORDER), P(C_WIN), 1);

		// Kopfleiste: oben rund wie das Fenster, unten gerade.
		rrect(ctx, px + 1, py + 1, pw - 2, topH, r - 1, P(C_BAR));
		ctx.fill(px + 1, py + topH - r, px + pw - 1, py + topH, P(C_BAR));
		ctx.fill(px + 1, py + topH, px + pw - 1, py + topH + 1, P(C_LINE));

		// Seitenleiste: unten links rund, rechts eine Linie.
		int sTop = py + topH + 1;
		int sBot = py + ph - 1;
		ctx.fill(px + 1, sTop, px + sw, sBot - r, P(C_BAR));
		rrect(ctx, px + 1, sBot - 2 * r, sw - 1, 2 * r, r - 1, P(C_BAR));
		ctx.fill(px + sw - r, sBot - 2 * r, px + sw, sBot, P(C_BAR));
		ctx.fill(px + sw, sTop, px + sw + 1, sBot, P(C_LINE));

		this.navHits.clear();
		this.sideTip = null;
		this.pendingTip = null;
		renderTopbar(ctx, mouseX, mouseY);
		renderSide(ctx, mouseX, mouseY);
		renderStatus(ctx, mouseX, mouseY);
		renderContent(ctx, mouseX, mouseY);
		if (this.whatsNew != null) {
			renderWhatsNew(ctx, mouseX, mouseY);
		}

		// HINWEISE UEBER ALLEM. Flaechen gleicher Art zeichnet Minecraft
		// gesammelt; ein flacher Kasten landete deshalb unter der Schrift
		// der Karten. Der Kasten nimmt darum die Fensterart (wie der
		// Farbwaehler) und die Schrift Minecrafts eigenen Textweg - beide
		// kommen nach den Karten an die Reihe.
		// (gezeichnet am Ende von renderContent, siehe drawTips)
	}

	private void drawTips(DrawContext ctx) {
		if (this.pendingTip != null) {
			drawTip(ctx, this.pendingTip, this.pendingTipX, this.pendingTipY, true);
		}
		if (this.sideTip != null) {
			drawTip(ctx, this.sideTip, px + sw + s(8), this.sideTipY, false);
		}
	}

	/** Kleiner Hinweiskasten; rightAligned = x ist die rechte Kante, y die Oberkante, sonst y die Mitte. */
	private void drawTip(DrawContext ctx, String label, int x, int y, boolean rightAligned) {
		Text t = Ui.text(label);
		int tw = this.textRenderer.getWidth(t) + 20;
		int th = 24;
		int bx = rightAligned ? x - tw : x;
		int by = rightAligned ? y : y - th / 2;
		// Glasflaeche wie beim Farbwaehler: Die kommt beim Zeichnen nach
		// Schrift und Icons der Karten an die Reihe und deckt sie damit ab.
		if (!Surface.glassPanel(ctx, bx, by, tw, th, Theme.PANEL)) {
			Surface.panel(ctx, bx, by, tw, th, Theme.PANEL);
		}
		Surface.rimPanel(ctx, bx, by, tw, th, Theme.RIM);
		Ui.drawTop(ctx, this.textRenderer, t, bx + 10, by + (th - Ui.BODY_H) / 2, Ui.TOP_BODY, P(C_TEXT));
	}

	// ------------------------------------------------------------------
	// Kopfleiste
	// ------------------------------------------------------------------

	private record NavHit(int x, int y, int w, int h, String action) {}
	private final List<NavHit> navHits = new ArrayList<>();

	/** Lage des Suchfelds - Zeichnen und Klicken aus einer Quelle. */
	private int filterX, filterY, filterW, filterH;

	/** Favoriten-Ansicht der Uebersicht (Kopfleiste "Favoriten"). */
	private static boolean favView;

	private boolean onOverview() {
		return selectedId == null && !showUpdates && !showHistory;
	}

	@Nullable
	private HubEntry entry(String id) {
		for (HubEntry e : HubEntry.all()) {
			if (e.id().equals(id)) {
				return e;
			}
		}
		return null;
	}

	private void renderTopbar(DrawContext ctx, int mouseX, int mouseY) {
		float mid = py + topH / 2.0F;

		// Leiste ein-/ausklappen
		int tb = s(34);
		int tbx = px + s(14);
		int tby = Math.round(mid - tb / 2.0F);
		boolean overT = Draw.inside(mouseX, mouseY, tbx, tby, tb, tb);
		if (overT) {
			rrect(ctx, tbx, tby, tb, tb, s(8), P(C_FIELD));
		}
		icon(ctx, LumiLib.cfg.sidebarOpen ? "side_close" : "side_open",
			tbx + (tb - 18 * k) / 2.0F, mid - 9 * k, 18 * k, overT ? P(C_TEXT) : P(C_MUTED));
		this.navHits.add(new NavHit(tbx, tby, tb, tb, "toggle"));

		// Marke: Icon und Name, ohne Grossbuchstaben und ohne Schein.
		int lx = tbx + tb + s(12);
		int ls = s(30);
		HubEntry self = entry("lumilib");
		if (self != null) {
			drawModIcon(ctx, self, lx, Math.round(mid - ls / 2.0F), ls);
		}
		float bpx = 19 * k;
		txtMid(ctx, "LumiLib", lx + ls + 11 * k, mid, bpx, P(C_TEXT), true);
		float x = lx + ls + 11 * k + txtW("LumiLib", bpx, true) + 30 * k;

		// Seiten
		boolean ov = onOverview();
		x = navTab(ctx, x, "grid", "lumilib.nav.mods", HubEntry.all().size(), ov && !favView, "mods", mouseX, mouseY);
		x = navTab(ctx, x, "heart", "lumilib.nav.favorites", pinnedCount(), ov && favView, "favorites", mouseX, mouseY);
		x = navTab(ctx, x, "download", "lumilib.nav.updates", updateCount() + feedUpdateCount(), showUpdates,
			"updates", mouseX, mouseY);
		x = navTab(ctx, x, "settings", "lumilib.nav.settings", 0, "lumilib".equals(selectedId), "settings", mouseX, mouseY);
		navTab(ctx, x, "history", "lumilib.nav.history", 0, showHistory, "history", mouseX, mouseY);

		// Rechts: Schliessen, Konto, Suche
		int cb = s(34);
		int cbx = px + pw - s(20) - cb;
		int cby = Math.round(mid - cb / 2.0F);
		boolean overC = Draw.inside(mouseX, mouseY, cbx, cby, cb, cb);
		rrect(ctx, cbx, cby, cb, cb, s(8), overC ? P(0xFF262B34) : P(C_FIELD));
		icon(ctx, "close", cbx + (cb - 18 * k) / 2.0F, mid - 9 * k, 18 * k, overC ? P(C_TEXT) : P(C_MUTED));
		this.navHits.add(new NavHit(cbx, cby, cb, cb, "close"));

		int av = s(34);
		int avx = cbx - s(12) - av;
		int avy = Math.round(mid - av / 2.0F);
		rrect(ctx, avx, avy, av, av, s(9), P(C_FIELD_LINE));
		int in = s(3);
		if (LumiLib.cfg.showSession) {
			PlayerSkinDrawer.draw(ctx, sessionSkin(), avx + in, avy + in, av - 2 * in);
		} else {
			Identifier loaderTex = LoaderIcon.get();
			if (loaderTex != null) {
				ctx.drawTexture(RenderPipelines.GUI_TEXTURED, loaderTex, avx + in, avy + in, 0.0F, 0.0F,
					av - 2 * in, av - 2 * in, av - 2 * in, av - 2 * in);
			}
		}
		if (Draw.inside(mouseX, mouseY, avx, avy, av, av)) {
			String who = LumiLib.cfg.showSession ? LumiLib.sessionName() : "LumiLib " + LumiLib.version();
			this.pendingTip = who;
			this.pendingTipX = avx + av;
			this.pendingTipY = avy + av + s(8);
		}

		// Zahnrad: direkt zu den LumiLib-Einstellungen. Zusaetzlich zum
		// Reiter, weil man es an dieser Stelle sucht.
		int gb = s(34);
		int gx = avx - s(10) - gb;
		boolean overG = Draw.inside(mouseX, mouseY, gx, cby, gb, gb);
		boolean onSettings = "lumilib".equals(selectedId);
		rrect(ctx, gx, cby, gb, gb, s(8), onSettings ? withAlpha(ocAccent(), 0x30)
			: (overG ? P(0xFF262B34) : P(C_FIELD)));
		icon(ctx, "settings", gx + (gb - 18 * k) / 2.0F, mid - 9 * k, 18 * k,
			onSettings ? ocAccent() : (overG ? P(C_TEXT) : P(C_MUTED)));
		this.navHits.add(new NavHit(gx, cby, gb, gb, "settings"));
		if (overG) {
			this.pendingTip = Text.translatable("lumilib.nav.lumilib_settings").getString();
			this.pendingTipX = gx + gb;
			this.pendingTipY = cby + gb + s(8);
		}

		int sh0 = s(38);
		int sw0 = Math.min(s(330), Math.max(s(160), gx - s(14) - Math.round(x) - s(20)));
		this.filterW = sw0;
		this.filterH = sh0;
		this.filterX = gx - s(14) - sw0;
		this.filterY = Math.round(mid - sh0 / 2.0F);
		boolean focused = this.search.focused();
		boolean overS = Draw.inside(mouseX, mouseY, filterX, filterY, filterW, filterH);
		outline(ctx, filterX, filterY, filterW, filterH, sh0 / 2,
			focused ? ocAccent() : (overS ? P(0xFF353B46) : P(C_FIELD_LINE)), P(C_FIELD), focused ? 1.5F * k : 1);
		icon(ctx, "search", filterX + 15 * k, mid - 8 * k, 16 * k, P(C_MUTED));
		String q = this.search.text();
		float fpx = 14 * k;
		float qx = filterX + 41 * k;
		String kbd = "Ctrl K";
		float kpx = 11 * k;
		int kw = Math.round(txtW(kbd, kpx, false) + 14 * k);
		int kh = s(20);
		int kx = filterX + filterW - s(9) - kw;
		if (q.isEmpty() && !focused) {
			txtMid(ctx, fit(Text.translatable("lumilib.nav.search").getString(), fpx, false, kx - qx - 8 * k),
				qx, mid, fpx, P(0xFF7F8794), false);
		} else {
			String shown = q;
			while (shown.length() > 0 && txtW(shown, fpx, false) > kx - qx - 10 * k) {
				shown = shown.substring(1);
			}
			txtMid(ctx, shown, qx, mid, fpx, P(C_TEXT), false);
			if (focused && (System.currentTimeMillis() / 530L) % 2L == 0L) {
				float cxp = qx + txtW(shown, fpx, false) + 1;
				ctx.fill(Math.round(cxp), Math.round(mid - 8 * k), Math.round(cxp) + 1, Math.round(mid + 8 * k), P(C_TEXT));
			}
		}
		rrect(ctx, kx, Math.round(mid - kh / 2.0F), kw, kh, s(6), P(0xFF262B34));
		txtMid(ctx, kbd, kx + 7 * k, mid, kpx, P(0xFF8A919D), false);
		this.navHits.add(new NavHit(filterX, filterY, filterW, filterH, "search"));
	}

	/** Ein Seitenreiter in der Kopfleiste; gibt das naechste x zurueck. */
	private float navTab(DrawContext ctx, float x, String iconName, String key, int count, boolean on,
	                     String action, int mouseX, int mouseY) {
		String label = Text.translatable(key).getString();
		float lpx = 14.5F * k;
		float cpx = 11.5F * k;
		String c = count > 0 ? Integer.toString(count) : null;
		float cw0 = c == null ? 0 : txtW(c, cpx, false) + 14 * k;
		float w = 14 * k + 17 * k + 9 * k + txtW(label, lpx, false) + (c == null ? 0 : 9 * k + cw0) + 14 * k;
		int ix = Math.round(x);
		int iw = Math.round(w);
		boolean over = Draw.inside(mouseX, mouseY, ix, py, iw, topH);
		int fg = on ? P(C_TEXT) : over ? P(C_BODY) : P(0xFF9AA1AD);
		float mid = py + topH / 2.0F;
		icon(ctx, iconName, x + 14 * k, mid - 8.5F * k, 17 * k, fg);
		txtMid(ctx, label, x + 40 * k, mid, lpx, fg, false);
		if (c != null) {
			float bx = x + 40 * k + txtW(label, lpx, false) + 9 * k;
			int bh = s(18);
			rrect(ctx, Math.round(bx), Math.round(mid - bh / 2.0F), Math.round(cw0), bh, bh / 2,
				on ? withAlpha(ocAccent(), 0x55) : P(0xFF232832));
			txtMid(ctx, c, bx + 7 * k, mid, cpx, on ? (Theme.isDark() ? 0xFFFFFFFF : ocAccent()) : P(0xFFAAB1BD), false);
		}
		if (on) {
			ctx.fill(ix + s(12), py + topH - s(3), ix + iw - s(12), py + topH, ocAccent());
		}
		this.navHits.add(new NavHit(ix, py, iw, topH, action));
		return x + w + 4 * k;
	}

	// ------------------------------------------------------------------
	// Seitenleiste: alle Mods, ausklappbar
	// ------------------------------------------------------------------

	@Nullable
	private String sideTip;
	private int sideTipY;
	@Nullable
	private String pendingTip;
	private int pendingTipX, pendingTipY;

	private void renderSide(DrawContext ctx, int mouseX, int mouseY) {
		boolean wide = this.sideAnim > 0.55F;
		float labelAlpha = Math.max(0.0F, Math.min(1.0F, (this.sideAnim - 0.55F) / 0.45F));
		int x = px + s(10);
		int w = sw - s(20);
		int y = py + topH + s(16);

		if (wide) {
			txt(ctx, Text.translatable("lumilib.side.title").getString(), x + 8 * k, y, 12 * k,
				Anim.alpha(P(C_MUTED), labelAlpha), false);
		}
		y += s(26);

		// Unten fest: Website, Anleitung
		int rowH = s(38);
		int linksTop = py + ph - s(14) - rowH * 3;
		ctx.fill(x + s(6), linksTop - s(10), x + w - s(6), linksTop - s(9), P(C_LINE));

		this.sideListTop = y;
		this.sideListBottom = linksTop - s(18);
		List<HubEntry> mods = HubEntry.all();
		this.sideListHeight = mods.size() * (rowH + s(2));
		int maxScroll = Math.max(0, sideListHeight - (sideListBottom - sideListTop));
		this.sideScroll = Math.max(0, Math.min(maxScroll, this.sideScroll));

		ctx.enableScissor(px, sideListTop, px + sw, sideListBottom);
		Sdf.clip(new ScreenRect(px, sideListTop, sw, sideListBottom - sideListTop));
		int ry = sideListTop - this.sideScroll;
		for (HubEntry e : mods) {
			if (ry + rowH >= sideListTop && ry <= sideListBottom) {
				boolean sel = e.id().equals(selectedId);
				boolean over = Draw.inside(mouseX, mouseY, x, ry, w, rowH)
					&& mouseY >= sideListTop && mouseY < sideListBottom;
				if (sel) {
					rrect(ctx, x, ry, w, rowH, s(8), P(0xFF1F2430));
					rrect(ctx, x, ry + s(9), s(3), rowH - s(18), s(2), ocAccent());
				} else if (over) {
					rrect(ctx, x, ry, w, rowH, s(8), P(0xFF181C22));
				}
				int is = s(22);
				int ix = wide ? x + s(10) : x + (w - is) / 2;
				drawModIcon(ctx, e, ix, ry + (rowH - is) / 2, is);
				if (wide) {
					float npx = 13.5F * k;
					String n = fit(e.name().getString(), npx, false, w - s(46) - s(8));
					int col = e.state() == HubEntry.State.MISSING ? P(C_FAINT) : (sel ? P(C_TEXT) : P(C_BODY));
					txtMid(ctx, n, x + s(42), ry + rowH / 2.0F, npx, Anim.alpha(col, labelAlpha), false);
				} else if (over) {
					this.sideTip = e.name().getString();
					this.sideTipY = ry + rowH / 2;
				}
				this.navHits.add(new NavHit(x, Math.max(ry, sideListTop), w,
					Math.min(ry + rowH, sideListBottom) - Math.max(ry, sideListTop), "mod:" + e.id()));
			}
			ry += rowH + s(2);
		}
		Sdf.clip(null);
		ctx.disableScissor();

		sideLink(ctx, x, linksTop, w, rowH, wide, labelAlpha, "bell", "lumilib.nav.whats_new", "whatsnew", mouseX, mouseY);
		sideLink(ctx, x, linksTop + rowH, w, rowH, wide, labelAlpha, "globe", "lumilib.nav.website", "website", mouseX, mouseY);
		sideLink(ctx, x, linksTop + rowH * 2, w, rowH, wide, labelAlpha, "book", "lumilib.nav.docs", "info", mouseX, mouseY);
	}

	private void sideLink(DrawContext ctx, int x, int y, int w, int h, boolean wide, float alpha,
	                      String iconName, String key, String action, int mouseX, int mouseY) {
		boolean over = Draw.inside(mouseX, mouseY, x, y, w, h);
		if (over) {
			rrect(ctx, x, y, w, h, s(8), P(0xFF181C22));
		}
		float is = 18 * k;
		float ix = wide ? x + 12 * k : x + (w - is) / 2.0F;
		icon(ctx, iconName, ix, y + (h - is) / 2.0F, is, over ? P(C_TEXT) : P(C_MUTED));
		String label = Text.translatable(key).getString();
		if (wide) {
			txtMid(ctx, label, x + s(42), y + h / 2.0F, 13.5F * k, Anim.alpha(over ? P(C_TEXT) : P(C_BODY), alpha), false);
		} else if (over) {
			this.sideTip = label;
			this.sideTipY = y + h / 2;
		}
		this.navHits.add(new NavHit(x, y, w, h, action));
	}

	// ------------------------------------------------------------------
	// Statuszeile
	// ------------------------------------------------------------------

	private void renderStatus(DrawContext ctx, int mouseX, int mouseY) {
		int y = this.statusY;
		ctx.fill(cx, y, cx + cw, y + 1, P(C_LINE));
		float mid = y + statusH / 2.0F;
		float spx = 12 * k;
		float x = cx;
		if (LumiLib.cfg.showSession) {
			String n = LumiLib.sessionName();
			txtMid(ctx, n, x, mid, spx, P(C_BODY), true);
			x += txtW(n, spx, true);
		} else {
			String n = "LumiLib " + LumiLib.version();
			txtMid(ctx, n, x, mid, spx, P(C_BODY), true);
			x += txtW(n, spx, true);
		}
		String mc = "  ·  Fabric " + LumiLib.minecraftVersion();
		txtMid(ctx, mc, x, mid, spx, P(0xFF7B8390), false);
		x += txtW(mc, spx, false) + 18 * k;

		int linked = 0;
		int total = 0;
		for (HubEntry e : HubEntry.all()) {
			if (e.state() != HubEntry.State.MISSING) {
				total++;
				if (e.state() == HubEntry.State.REGISTERED) {
					linked++;
				}
			}
		}
		txtMid(ctx, Text.translatable("lumilib.status.linked", linked, total).getString(), x, mid, spx, P(0xFF7B8390), false);

		String site = "lumitier.dev";
		float sw0 = txtW(site, spx, false);
		int lx = Math.round(cx + cw - sw0);
		boolean over = Draw.inside(mouseX, mouseY, lx - 4, y + 2, Math.round(sw0) + 8, statusH - 4);
		txtMid(ctx, site, lx, mid, spx, over ? ocAccent() : P(0xFF7B8390), false);
		this.navHits.add(new NavHit(lx - 4, y + 2, Math.round(sw0) + 8, statusH - 4, "website"));
	}

	private boolean clickNav(double mx, double my) {
		for (NavHit h : this.navHits) {
			if (!Draw.inside(mx, my, h.x(), h.y(), h.w(), h.h())) {
				continue;
			}
			String a = h.action();
			if (a.startsWith("mod:")) {
				selectedId = a.substring(4);
				showUpdates = false;
				showHistory = false;
				scroll = 0;
				return true;
			}
			switch (a) {
				case "toggle" -> {
					LumiLib.cfg.sidebarOpen = !LumiLib.cfg.sidebarOpen;
					LumiLib.save();
					return true;
				}
				case "close" -> {
					close();
					return true;
				}
				case "search" -> {
					selectedId = null;
					showUpdates = false;
				showHistory = false;
					this.search.setFocused(true);
				}
				case "mods" -> {
					selectedId = null;
					showUpdates = false;
				showHistory = false;
					favView = false;
				}
				case "favorites" -> {
					selectedId = null;
					showUpdates = false;
				showHistory = false;
					favView = true;
				}
				case "updates" -> {
					showHistory = false;
					showUpdates = true;
					selectedId = null;
					updatesFetchedAt = 0L;
				}
				case "settings" -> {
					selectedId = "lumilib";
					showUpdates = false;
				showHistory = false;
				}
				case "history" -> {
					showHistory = true;
					showUpdates = false;
					selectedId = null;
				}
				case "whatsnew" -> openWhatsNew();
				case "website" -> openLink("https://lumitier.dev");
				case "info" -> openLink("https://lumitier.dev/docs/library");
				default -> {
					return false;
				}
			}
			this.cards = tabbed(this.visible);
			scroll = 0;
			return true;
		}
		return false;
	}

	// ------------------------------------------------------------------
	// Kopf der Inhaltsseiten: nur ein Zurueck-Pfeil (keine Vorwaerts-Pfeile)
	// ------------------------------------------------------------------

	private int titleX() {
		int off = canBack() ? s(36) : 0;
		return inPage ? cx + Math.round(off / pageS) : cx + off;
	}

	private int headerRight() {
		return cx + cw;
	}

	private boolean canBack() {
		return selectedId != null || showUpdates || showHistory;
	}

	/** Mitte der Titelzeile einer Mod- oder Update-Seite. */
	private float headMid() {
		return cy + (8 + Ui.TITLE_H / 2.0F) * pageS;
	}

	private void renderHeaderNav(DrawContext ctx, int mouseX, int mouseY) {
		if (!canBack()) {
			return;
		}
		int b = s(28);
		int bx = cx;
		int by = Math.round(headMid() - b / 2.0F);
		boolean over = Draw.inside(mouseX, mouseY, bx, by, b, b);
		outline(ctx, bx, by, b, b, s(7), over ? P(0xFF353B46) : P(C_FIELD_LINE), over ? P(0xFF22272F) : P(C_FIELD), 1);
		icon(ctx, "chev_left", bx + (b - 16 * k) / 2.0F, headMid() - 8 * k, 16 * k, over ? P(C_TEXT) : P(C_MUTED));
	}

	private boolean clickHeaderNav(double mx, double my) {
		if (!canBack()) {
			return false;
		}
		int b = s(28);
		int by = Math.round(headMid() - b / 2.0F);
		if (Draw.inside(mx, my, cx, by, b, b)) {
			if (SettingsList.inSubPage()) {
				SettingsList.back();
			} else {
				selectedId = null;
				showUpdates = false;
				showHistory = false;
			}
			scroll = 0;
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
	// Uebersicht: Kategorien, Sortierung, Karten
	// ------------------------------------------------------------------

	private record TileHit(int x, int y, int w, int h, String id) {}
	private final List<TileHit> tileHits = new ArrayList<>();

	private int gridTop() {
		return cy + s(32) + s(20);
	}

	/** Grundmenge der Uebersicht: alle Mods oder nur die Favoriten. */
	private List<HubEntry> base(List<HubEntry> in) {
		if (!favView) {
			return in;
		}
		List<HubEntry> out = new ArrayList<>();
		for (HubEntry e : in) {
			if (LumiLib.cfg.pinned.contains(e.id())) {
				out.add(e);
			}
		}
		return out;
	}

	private void renderOverview(DrawContext ctx, int mouseX, int mouseY) {
		renderChips(ctx, mouseX, mouseY);

		this.tileHits.clear();
		int top = gridTop();
		int gap = s(12);
		int rows = (cards.size() + tileCols - 1) / tileCols;
		// Globale Suche: passende Einstellungen unter den Karten.
		String q = this.search.text().trim();
		List<SettingHit> hits = q.length() >= 2 ? settingMatches(q) : List.of();
		this.settingHits.clear();
		this.settingHitRows.clear();
		this.contentHeight = rows * (tileH + gap)
			+ (hits.isEmpty() ? 0 : s(28) + hits.size() * (s(56) + s(10)) + s(10));
		int maxScroll = Math.max(0, contentHeight - (listBottom - top));
		if (scroll > maxScroll) {
			scroll = maxScroll;
		}
		if (cards.isEmpty() && !hits.isEmpty()) {
			ctx.enableScissor(cx - 8, top - 6, cx + cw + 8, listBottom);
			Sdf.clip(new ScreenRect(cx - 8, top - 6, cw + 16, listBottom - top + 6));
			renderSettingHits(ctx, hits, top - scroll, mouseX, mouseY);
			Sdf.clip(null);
			ctx.disableScissor();
			return;
		}
		if (cards.isEmpty()) {
			String key = favView && base(this.visible).isEmpty() && this.search.text().isBlank()
				? "lumilib.tabs.empty_favorites" : "lumilib.tabs.empty";
			int ew = Math.min(cw, s(520));
			int ex = cx + (cw - ew) / 2;
			int ey = top + s(40);
			icon(ctx, favView ? "heart" : "search", ex + (ew - 28 * k) / 2.0F, ey, 28 * k, P(C_FAINT));
			String msg = Text.translatable(key).getString();
			// Zweizeilig umbrechen, mittig.
			float mpx = 14 * k;
			List<String> lines = new ArrayList<>();
			StringBuilder line = new StringBuilder();
			for (String word : msg.split(" ")) {
				String tryLine = line.isEmpty() ? word : line + " " + word;
				if (txtW(tryLine, mpx, false) > ew && !line.isEmpty()) {
					lines.add(line.toString());
					line = new StringBuilder(word);
				} else {
					line = new StringBuilder(tryLine);
				}
			}
			lines.add(line.toString());
			float ly = ey + 44 * k;
			for (String l : lines) {
				txt(ctx, l, ex + (ew - txtW(l, mpx, false)) / 2.0F, ly, mpx, P(C_MUTED), false);
				ly += 22 * k;
			}
			return;
		}
		ctx.enableScissor(cx - 8, top - 6, cx + cw + 8, listBottom);
		Sdf.clip(new ScreenRect(cx - 8, top - 6, cw + 16, listBottom - top + 6));
		for (int i = 0; i < cards.size(); i++) {
			int bx = cx + (i % tileCols) * (tileW + gap);
			int by0 = top + (i / tileCols) * (tileH + gap) - scroll;
			if (by0 + tileH < top || by0 > listBottom) {
				continue;
			}
			boolean hover = Draw.inside(mouseX, mouseY, bx, by0, tileW, tileH) && mouseY >= top && mouseY < listBottom;
			float amt = hover ? 1.0F : 0.0F;
			if (i < this.cardHover.length) {
				this.cardHover[i] = Anim.approach(this.cardHover[i], amt, this.frameDt, Anim.HOVER_MS);
				amt = this.cardHover[i];
			}
			if (i == this.kbFocus) {
				// Tastaturauswahl: Ring in Akzentfarbe um die Karte.
				rrect(ctx, bx - s(3), by0 - s(3), tileW + s(6), tileH + s(6), s(13), ocAccent());
			}
			drawCard(ctx, cards.get(i), bx, by0, tileW, amt, mouseX, mouseY);
			this.tileHits.add(new TileHit(bx, by0, tileW, tileH, cards.get(i).id()));
		}
		if (!hits.isEmpty()) {
			renderSettingHits(ctx, hits, top + rows * (tileH + gap) + s(10) - scroll, mouseX, mouseY);
		}
		Sdf.clip(null);
		ctx.disableScissor();
	}


	/** Kategorien als Pillen, rechts die Sortierung. */
	private void renderChips(DrawContext ctx, int mouseX, int mouseY) {
		this.tabHits.clear();
		this.tabIds.clear();
		List<String> ids = new ArrayList<>();
		ids.add("all");
		ids.addAll(com.lumitier.lumilib.api.LumiCatalog.CATEGORIES);
		List<HubEntry> pool = base(this.visible);

		// Sortierung rechts
		String sortLabel = Text.translatable(SORT_KEYS[sortMode]).getString();
		float spx = 13.5F * k;
		int y = cy;
		int h = s(32);
		float mid = y + h / 2.0F;
		int sw0 = Math.round(10 * k + 15 * k + 8 * k + txtW(sortLabel, spx, false) + 8 * k + 14 * k + 10 * k);
		this.sortW = sw0;
		this.sortH = h;
		this.sortX = cx + cw - sw0;
		this.sortY = y;
		boolean overSort = Draw.inside(mouseX, mouseY, sortX, sortY, sortW, sortH);
		if (overSort) {
			rrect(ctx, sortX, sortY, sortW, sortH, s(8), P(C_FIELD));
		}
		int sc = overSort ? P(C_TEXT) : P(0xFF9BA2AE);
		icon(ctx, "sort", sortX + 10 * k, mid - 7.5F * k, 15 * k, sc);
		txtMid(ctx, sortLabel, sortX + 33 * k, mid, spx, sc, false);
		icon(ctx, "open", sortX + sortW - 10 * k - 14 * k, mid - 7 * k, 14 * k, sc);

		float x = cx;
		float lpx = 13.5F * k;
		float cpx = 12 * k;
		for (String id : ids) {
			int n = 0;
			for (HubEntry e : pool) {
				if (inTab(e, id)) {
					n++;
				}
			}
			if (n == 0 && !"all".equals(id)) {
				continue;
			}
			String label = Text.translatable("lumilib.tabs." + id).getString();
			String count = Integer.toString(n);
			boolean on = id.equals(tab);
			float w = 15 * k + txtW(label, lpx, false) + 8 * k + txtW(count, cpx, false) + 15 * k;
			if (x + w > sortX - s(12)) {
				break;
			}
			int ix = Math.round(x);
			int iw = Math.round(w);
			boolean over = Draw.inside(mouseX, mouseY, ix, y, iw, h);
			if (on) {
				rrect(ctx, ix, y, iw, h, h / 2, P(0xFFE9ECF3));
			} else {
				outline(ctx, ix, y, iw, h, h / 2, over ? P(0xFF323844) : P(0xFF262B33), over ? P(0xFF222730) : P(C_FIELD), 1);
			}
			txtMid(ctx, label, x + 15 * k, mid, lpx, on ? P(0xFF111318) : (over ? P(C_TEXT) : P(0xFFB3B9C4)), false);
			txtMid(ctx, count, x + 15 * k + txtW(label, lpx, false) + 8 * k, mid, cpx,
				on ? P(0xFF5A5F68) : P(0xFF737B88), false);
			this.tabHits.add(new int[] { ix, y, iw, h });
			this.tabIds.add(id);
			x += w + 8 * k;
		}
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
		return false;
	}

	/** Klickflaeche des Herzens oben rechts in einer Karte. */
	private boolean onHeart(double mx, double my, TileHit t) {
		int hs = s(36);
		return Draw.inside(mx, my, t.x() + t.w() - hs - s(2), t.y() + s(2), hs, hs);
	}

	/** Klick auf eine Karte: Herz merkt, sonst Seite der Mod oeffnen. */
	private boolean clickTiles(double mx, double my) {
		for (TileHit t : this.tileHits) {
			if (!Draw.inside(mx, my, t.x(), t.y(), t.w(), t.h()) || my < gridTop() || my >= listBottom) {
				continue;
			}
			if (onHeart(mx, my, t)) {
				togglePin(t.id());
				this.visible = filtered();
				this.cards = tabbed(this.visible);
				return true;
			}
			selectedId = t.id();
			showUpdates = false;
				showHistory = false;
			scroll = 0;
			return true;
		}
		return false;
	}

	/**
	 * Karte: Icon links, daneben Name, ein Satz Beschreibung und darunter
	 * Version, Kategorie und Zustand. Herz oben rechts fuer Favoriten.
	 */
	private void drawCard(DrawContext ctx, HubEntry mod, int x, int y, int w, float hover, int mouseX, int mouseY) {
		int h = this.tileH;
		int r = s(10);
		outline(ctx, x, y, w, h, r,
			Anim.mix(P(C_CARD_LINE), P(C_CARD_LINE_HOVER), hover), Anim.mix(P(C_CARD), P(C_CARD_HOVER), hover), 1);

		boolean missing = mod.state() == HubEntry.State.MISSING;
		int isz = s(54);
		int ix = x + s(16);
		int iy = y + s(16);
		rrect(ctx, ix, iy, isz, isz, s(10), P(0xFF232832));
		drawModIcon(ctx, mod, ix, iy, isz);

		float tx = x + 86 * k;
		float maxW = x + w - tx - 44 * k;
		float npx = 15.5F * k;
		txt(ctx, fit(mod.name().getString(), npx, true, maxW), tx, y + 21 * k, npx, missing ? P(C_MUTED) : P(C_TEXT), true);
		float dpx = 12.5F * k;
		String desc = mod.description() == null ? "" : mod.description().getString();
		txt(ctx, fit(desc, dpx, false, x + w - tx - 16 * k), tx, y + 46 * k, dpx, P(C_MUTED), false);

		// Eckdaten
		float my0 = y + 81 * k;
		float mpx = 11.5F * k;
		float mx0 = tx;
		if (!mod.version().isEmpty()) {
			String v = "v" + mod.version();
			int vw = Math.round(txtW(v, mpx, false) + 14 * k);
			int vh = s(19);
			rrect(ctx, Math.round(mx0), Math.round(my0 - vh / 2.0F), vw, vh, s(5), P(0xFF242932));
			txtMid(ctx, v, mx0 + 7 * k, my0, mpx, P(0xFFB7BDC8), false);
			mx0 += vw + 9 * k;
		}
		String cat = Text.translatable("lumilib.tabs." + com.lumitier.lumilib.api.LumiCatalog.category(mod.id())).getString();
		txtMid(ctx, cat, mx0, my0, mpx, P(0xFF8D95A2), false);
		mx0 += txtW(cat, mpx, false) + 10 * k;
		switch (mod.state()) {
			case REGISTERED -> {
				icon(ctx, "check_circle", mx0, my0 - 6 * k, 12 * k, P(C_OK));
				txtMid(ctx, Text.translatable("lumilib.card.linked").getString(), mx0 + 16 * k, my0, mpx, P(C_OK), false);
			}
			case PRESENT -> txtMid(ctx, Text.translatable("lumilib.card.installed").getString(), mx0, my0, mpx, P(C_MUTED), false);
			case MISSING -> txtMid(ctx, Text.translatable("lumilib.card.missing").getString(), mx0, my0, mpx, P(C_FAINT), false);
		}

		// Herz
		boolean pinned = LumiLib.cfg.pinned.contains(mod.id());
		float hsz = 17 * k;
		float hx = x + w - 14 * k - hsz;
		float hy = y + 14 * k;
		boolean overHeart = onHeart(mouseX, mouseY, new TileHit(x, y, w, h, mod.id()));
		if (pinned) {
			icon(ctx, "heart_fill", hx, hy, hsz, P(C_HEART));
			icon(ctx, "heart", hx, hy, hsz, P(C_HEART));
		} else {
			icon(ctx, "heart", hx, hy, hsz, overHeart ? P(C_HEART) : (hover > 0.5F ? P(0xFF7A818D) : P(C_FAINT)));
		}
	}

	/** Grundmenge, Kategorie, Sortierung - die Kartenliste der Uebersicht. */
	private List<HubEntry> tabbed(List<HubEntry> in) {
		List<HubEntry> out = new ArrayList<>();
		for (HubEntry e : base(in)) {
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
		trackChanges(mod, page);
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
			if (this.pendingQuery != null) {
				this.pageSearch.setText(this.pendingQuery);
				this.pendingQuery = null;
			}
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
		if (ColourPopup.isOpen() && ColourPopup.charTyped(input)) {
			return true;
		}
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
		int kc = input.getKeycode();
		if (this.whatsNew != null) {
			if (kc == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE || kc == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER
				|| kc == org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER) {
				this.whatsNew = null;
			} else if (kc == org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN) {
				this.wnScroll += 24;
			} else if (kc == org.lwjgl.glfw.GLFW.GLFW_KEY_UP) {
				this.wnScroll -= 24;
			}
			return true;
		}
		// Aus dem Suchfeld mit Pfeil runter in die Karten.
		if (this.search.focused() && kc == org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN && onOverview() && !this.cards.isEmpty()) {
			this.search.setFocused(false);
			this.kbFocus = 0;
			return true;
		}
		if (!this.search.focused() && !this.pageSearch.focused() && !ColourPopup.isOpen() && overviewKey(kc)) {
			return true;
		}
		// Offener Farbwaehler bekommt Tasten zuerst: Escape bricht ab,
		// Enter uebernimmt, in den Feldern wird getippt.
		if (ColourPopup.isOpen() && ColourPopup.keyPressed(input)) {
			return true;
		}
		// Strg+K springt in die Suche - wie das Kuerzel in der Seitenleiste sagt.
		if (input.getKeycode() == org.lwjgl.glfw.GLFW.GLFW_KEY_K && ctrlDown()) {
			selectedId = null;
			showUpdates = false;
				showHistory = false;
			this.search.setFocused(true);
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
			&& (selectedId != null || showUpdates || showHistory) && this.closingAt < 0L) {
			selectedId = null;
			showUpdates = false;
				showHistory = false;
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
		if (clickWhatsNew(mx, my)) {
			return true;
		}
		this.kbFocus = -1;

		// Der Farbwaehler liegt oben auf und bekommt den Klick ZUERST,
		// noch vor super: Sonst greift ein Widget darunter. Ein Klick
		// daneben schliesst ihn und wird geschluckt - wer zumacht, will
		// nicht gleichzeitig den Schalter darunter umlegen.
		// Alles auf einer Seite liegt in deren Massstab (siehe inPage).
		double pmx = onOverview() ? mx : toPX(mx);
		double pmy = onOverview() ? my : toPY(my);
		if (ColourPopup.isOpen()) {
			if (ColourPopup.click(pmx, pmy)) {
				return true;
			}
			ColourPopup.close();
			return true;
		}
		if (super.scaledMouseClicked(click, doubled)) {
			return true;
		}

		// Suchfeld in der Kopfleiste: Klick daneben nimmt ihm den Fokus.
		if (!Draw.inside(mx, my, filterX, filterY, filterW, filterH)) {
			this.search.setFocused(false);
		}

		// Kopfzeile der Mod-Seite: Zuruecksetzen und Suchfeld.
		if (selectedId != null) {
			if (this.pageResetShown && Draw.inside(pmx, pmy,
					this.pageResetX - 5, this.pageResetY - 5,
					Metrics.RESET_ALL + 10, Metrics.RESET_ALL + 10)) {
				HubEntry open = selected();
				SettingsPage page = open == null ? null : settingsPage(open);
				if (page != null) {
					page.resetAll();
				}
				return true;
			}
			if (this.pageSearchShown && this.pageSearch.mouseClicked(pmx, pmy)) {
				this.scroll = 0;
				return true;
			}
			this.pageSearch.setFocused(false);
		}

		if (clickNav(mx, my) || clickHeaderNav(mx, my)) {
			return true;
		}

		// Knoepfe der Seiten Updates und Verlauf.
		if (this.showUpdates || this.showHistory) {
			for (PageHit h : new ArrayList<>(this.pageHits)) {
				boolean inView = h.y() < pTop || (pmy >= pTop && pmy < pBottom);
				if (inView && Draw.inside(pmx, pmy, h.x(), h.y(), h.w(), h.h())) {
					h.action().run();
					return true;
				}
			}
		}

		// Vorschau: Knoepfe; Ziehen dreht und neigt die Figur, Doppelklick stellt sie zurueck.
		if (selectedId != null && previewShown
				&& Draw.inside(pmx, pmy, previewX, previewY, previewW, previewH)) {
			Preview.click((int) pmx, (int) pmy, doubled);
			return true;
		}

		// Einstellungen auf der Mod-Seite.
		//
		// Nur innerhalb des Rollfensters: Was darueber oder darunter liegt,
		// ist weggeschnitten und darf auch nicht anklickbar sein - sonst
		// trifft man einen Schalter, den man gar nicht sieht.
		if (pageListShown && pmy >= pTop && pmy < pBottom) {
			HubEntry open = selected();
			SettingsPage page = open == null ? null : settingsPage(open);
			SettingsList.Hit h = page == null ? null
				: SettingsList.hit(page, pageListX, pageListY, pageListW, pmx, pmy,
					pageQuery());
			// !h.reset(): Der Zuruecksetzen-Knopf liegt in derselben Zeile.
			// Ohne die Abfrage wuerde ein Klick darauf den Farbwaehler
			// aufmachen, statt die Farbe zurueckzusetzen.
			//
			// h.right(): Der Waehler haengt an der rechten Kante des
			// Farbfelds, und die ist um den Knopf nach links gerueckt.
			if (h != null && !h.reset() && h.row() instanceof SettingsPage.Colour c) {
				ColourPopup.openAt(c, h.right(),
					h.y() + h.h(), h.y(), (int) toPX(this.width), (int) toPY(this.height));
				return true;
			}
			if (SettingsList.activate(page, h, pmx)) {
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
			&& Draw.inside(pmx, pmy, settingsBtnX, settingsBtnY, settingsBtnW, settingsBtnH)) {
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
		if (onOverview() && my >= gridTop() && my < listBottom) {
			for (int i = 0; i < this.settingHits.size(); i++) {
				TileHit t = this.settingHits.get(i);
				if (Draw.inside(mx, my, t.x(), t.y(), t.w(), t.h())) {
					openSetting(this.settingHitRows.get(i));
					return true;
				}
			}
		}
		if (onOverview() && clickTabs(mx, my)) {
			return true;
		}
		if (selectedId == null && !showUpdates && clickTiles(mx, my)) {
			return true;
		}
		return false;
	}

	@Override
	protected boolean scaledMouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
		if (this.whatsNew != null) {
			this.wnScroll -= (int) (vertical * 24);
			return true;
		}
		if (mouseX >= px && mouseX < px + sw && mouseY >= sideListTop && mouseY < sideListBottom) {
			int max = Math.max(0, sideListHeight - (sideListBottom - sideListTop));
			sideScroll = Math.max(0, Math.min(max, sideScroll - (int) (vertical * 18)));
			return true;
		}
		if (mouseX >= cx) {
			boolean ov = onOverview();
			int viewTop = ov ? gridTop() : pTop;
			int viewBottom = ov ? listBottom : pBottom;
			int maxScroll = Math.max(0, contentHeight - (viewBottom - viewTop));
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
