package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;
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
	private int sy, sw, sh;
	/** Inhaltsbereich. */
	private int cx, cy, cw;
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
	private final float[] rowShift = new float[256];
	private final float[] cardHover = new float[256];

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
		// Neue Fenstergroesse: Der Farbwaehler stuende sonst an der alten Stelle.
		ColourPopup.close();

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
		// Pipette: kein Menue, nur das Spiel (siehe ColourPopup).
		if (ColourPopup.pipette()) {
			ColourPopup.renderPipette(this, ctx, this.textRenderer, this.width, this.height, mouseX, mouseY, k);
			return;
		}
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

	/** Label fuer den Farbwaehler: Schrift in krummer Groesse, senkrecht auf die Mitte gesetzt. */
	void label(DrawContext ctx, String s, float x, float mid, float px, int argb) {
		txtMid(ctx, s, x, mid, px, argb, false);
	}

	/** Waehrend der Pipette ohne Unschaerfe und Abdunkeln - sonst stimmten die Farben nicht. */
	@Override
	public void renderBackground(DrawContext ctx, int mouseX, int mouseY, float delta) {
		if (!ColourPopup.pipette()) {
			super.renderBackground(ctx, mouseX, mouseY, delta);
		} else if (this.client != null && this.client.world == null) {
			renderPanoramaBackground(ctx, delta);
		}
	}

	/** Geht der Hub anders zu als ueber Escape (Tod, Rauswurf), nichts offen lassen. */
	@Override
	public void removed() {
		SettingsList.INPUT.commit();
		ColourPopup.close();
		super.removed();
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

	// ------------------------------------------------------------------
	// Ziehen in der Seitenleiste
	// ------------------------------------------------------------------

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
			renderScrollbar(ctx, mouseX, mouseY);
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

	// ------------------------------------------------------------------
	// ROLLBALKEN
	//
	// Bis hierher gab es keinen: Dass eine Seite weitergeht, sah man nur an
	// der angeschnittenen Zeile unten. Er steht im Rand rechts neben dem
	// Inhalt, nimmt also nichts weg, und laesst sich ziehen.
	// ------------------------------------------------------------------

	private boolean barDrag;
	private float barGrab;
	private int barX, barTop, barH, barThumbY, barThumbH;

	private int maxScroll() {
		boolean ov = onOverview();
		return Math.max(0, contentHeight - (ov ? listBottom - gridTop() : pBottom - pTop));
	}

	private void renderScrollbar(DrawContext ctx, int mouseX, int mouseY) {
		int max = maxScroll();
		this.barH = 0;
		if (max <= 0) {
			this.barDrag = false;
			return;
		}
		boolean ov = onOverview();
		int top = ov ? gridTop() : listTop;
		int h = listBottom - top;
		int view = ov ? h : pBottom - pTop;
		int w = Math.max(2, s(4));
		this.barX = px + pw - s(13) - w / 2;
		this.barTop = top;
		this.barH = h;
		this.barThumbH = Math.max(s(30), Math.round(h * (view / (float) (view + max))));
		if (this.barDrag && this.mouseDown) {
			float t = (mouseY - this.barGrab - top) / (float) Math.max(1, h - this.barThumbH);
			this.scroll = Math.round(Math.max(0.0F, Math.min(1.0F, t)) * max);
		} else {
			this.barDrag = false;
		}
		this.barThumbY = top + Math.round((h - this.barThumbH) * (Math.min(scroll, max) / (float) max));
		float hv = hov("page.bar", this.barDrag || onBar(mouseX, mouseY));
		rrect(ctx, barX, barThumbY, w, barThumbH, w / 2, Anim.mix(P(0xFF3A414D), P(0xFF7A818D), hv));
	}

	private boolean onBar(double mx, double my) {
		return this.barH > 0 && Draw.inside(mx, my, this.barX - s(6), this.barTop, s(16), this.barH);
	}

	/** Klick auf den Balken: fassen, oder daneben dorthin springen. */
	private boolean clickBar(double mx, double my) {
		if (!onBar(mx, my)) {
			return false;
		}
		boolean onThumb = my >= this.barThumbY && my < this.barThumbY + this.barThumbH;
		this.barGrab = onThumb ? (float) (my - this.barThumbY) : this.barThumbH / 2.0F;
		this.barDrag = true;
		return true;
	}

	private void renderContentInner(DrawContext ctx, int mouseX, int mouseY) {
		renderHeaderNav(ctx, mouseX, mouseY);
		this.settingsBtnShown = false;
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
		int w = Ui.widthBold(this.textRenderer, label) + 22;
		int x = right - w;
		// Knoepfe im Kopf liegen ueber dem Rollfenster und zaehlen immer.
		boolean inView = y < pTop || (mouseY >= pTop && mouseY < pBottom);
		boolean over = Draw.inside(mouseX, mouseY, x, y, w, h) && inView;
		int fill = over ? Anim.mix(Theme.TOGGLE_ON, 0xFFFFFFFF, 0.12F) : Theme.TOGGLE_ON;
		if (primary) {
			prect(ctx, x, y, w, h, 6, fill);
		} else {
			// Mit Linie: Im hellen Modus lag die Flaeche sonst unsichtbar
			// auf dem fast gleich hellen Hintergrund.
			prect(ctx, x, y, w, h, 6, P(over ? 0xFF353B46 : 0xFF2A2F38));
			prect(ctx, x + 1, y + 1, w - 2, h - 2, 5, P(over ? 0xFF22272F : 0xFF1C2027));
		}
		Ui.drawTop(ctx, this.textRenderer, t, x + 11, Ui.capTopIn(y, h, Ui.TOP_BODY, true), Ui.TOP_BODY,
			primary ? Theme.onAccent() : Theme.TEXT);
		this.pageHits.add(new PageHit(x, y, w, h, action));
		return w;
	}

	/**
	 * Rollfenster einer Seite, ringsum einen Pixel weiter als der Inhalt:
	 * Die Randlinie der Karten liegt genau auf dieser Kante und wurde rechts
	 * und links abgeschnitten.
	 */
	private void clipPage(DrawContext ctx, int w) {
		ctx.enableScissor(cx - 2, listTop - 1, cx + w + 2, listBottom);
		Sdf.clip(new ScreenRect(cx - 2, listTop - 1, w + 4, listBottom - listTop + 1));
	}

	/**
	 * Weiche Kante oben und unten, solange dort noch etwas kommt.
	 *
	 * Ohne sie war die angeschnittene Zeile mitten im Buchstaben zu Ende -
	 * das las sich wie ein Zeichenfehler und nicht wie "hier geht es weiter".
	 */
	private void fadeEdges(DrawContext ctx, int x, int w, int top, int bottom, int max) {
		int n = inPage ? 12 : s(16);
		int solid = P(C_WIN);
		int clear = solid & 0x00FFFFFF;
		if (scroll > 0) {
			ctx.fillGradient(x, top, x + w, top + n, solid, clear);
		}
		if (scroll < max) {
			ctx.fillGradient(x, bottom - n, x + w, bottom, clear, solid);
		}
	}

	/** Eine Zeile Zustand in einer Karte ("Alles aktuell"); gibt die Unterkante zurueck. */
	/** Karte unter dem Kopf: Der Server hat diese Mod abgeschaltet, und warum. */
	private int serverOffCard(DrawContext ctx, HubEntry mod, int x, int y, int w) {
		String why = ServerRules.reason(mod.id());
		int tx = x + Metrics.SET_INSET + 24;
		int tw = w - Metrics.SET_INSET * 2 - 24;
		List<String> lines = new ArrayList<>();
		lines.add(Text.translatable("lumilib.server.notice.off").getString());
		if (!why.isEmpty()) {
			lines.addAll(Ui.wrap(this.textRenderer, Text.translatable("lumilib.server.reason", why).getString(), tw));
		}
		lines.addAll(Ui.wrap(this.textRenderer, Text.translatable("lumilib.server.disabled").getString(), tw));
		int lead = Ui.advance(Ui.BODY_H, Ui.BODY_D, 3);
		int h = lines.size() * lead + 20;
		Surface.glassCard(ctx, x, y, w, h, Theme.CARD);
		float first = y + 10 + lead / 2.0F;
		icon(ctx, "lock", x + Metrics.SET_INSET, first - 7, 14, Theme.WARN);
		for (int i = 0; i < lines.size(); i++) {
			txtMid(ctx, lines.get(i), tx, first + i * lead, 12.5F, i == 0 ? Theme.WARN : P(C_MUTED), false);
		}
		return y + h + Metrics.CARD_GAP;
	}

	private int statusRow(DrawContext ctx, String iconName, int iconColour, String key, int y) {
		int h = 38;
		Surface.glassCard(ctx, cx, y, cw, h, Theme.CARD);
		icon(ctx, iconName, cx + Metrics.SET_INSET, y + (h - 14) / 2.0F, 14, iconColour);
		txtMid(ctx, Text.translatable(key).getString(), cx + Metrics.SET_INSET + 24, y + h / 2.0F, 12.5F,
			P(C_BODY), false);
		return y + h + 6;
	}

	private void pageTitle(DrawContext ctx, String key) {
		Ui.drawTopF(ctx, this.textRenderer, Ui.titleOf(Text.translatable(key)), titleX(), titleTop(),
			Ui.TOP_TITLE, Theme.TEXT);
	}

	private int sectionHead(DrawContext ctx, String key, int x, int y) {
		// Wie die Ueberschriften der Einstellungen: leise und klein.
		Ui.drawTop(ctx, this.textRenderer, Ui.text(Text.translatable(key).getString()), x + 2, y + 3, Ui.TOP_BODY,
			P(C_MUTED));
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
			// Mittig mit Zeichen, wie die leere Favoritenseite.
			float mid = cx + cw / 2.0F;
			int ey = listTop + 30;
			icon(ctx, "history", mid - 11, ey, 22, P(C_FAINT));
			String title = Text.translatable("lumilib.history.empty").getString();
			String hint = Text.translatable("lumilib.history.hint").getString();
			txt(ctx, title, mid - txtW(title, 12.5F, false) / 2.0F, ey + 34, 12.5F, P(C_BODY), false);
			txt(ctx, hint, mid - txtW(hint, 10.5F, false) / 2.0F, ey + 52, 10.5F, P(C_MUTED), false);
			this.contentHeight = 0;
			return;
		}
		int rowH = 42;
		int gap = 6;
		this.contentHeight = list.size() * (rowH + gap);
		int maxScroll = Math.max(0, contentHeight - (listBottom - listTop));
		scroll = Math.min(scroll, maxScroll);
		clipPage(ctx, cw);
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
			int aw = Ui.widthBold(this.textRenderer, at.getString());
			int bwid = Ui.width(this.textRenderer, bt.getString());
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
		fadeEdges(ctx, cx - 2, cw + 4, listTop - 1, listBottom, maxScroll);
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
		// Etwas mehr Zeilenabstand als im Fliesstext: Aufzaehlungen lesen
		// sich so ruhiger, besonders bei umgebrochenen Punkten.
		int lh = Ui.advance(Ui.BODY_H, Ui.BODY_D, 6);
		int count = 0;
		boolean first = true;
		for (MdLine l : lines) {
			if (count >= maxLines) {
				break;
			}
			if (l.kind() == 3) {
				y += lh / 2;
				continue;
			}
			if (l.kind() == 1) {
				// Abschnitt: leise Ueberschrift mit Luft davor.
				y += first ? 0 : 8;
				if (drawAll && y >= mdMin && y + lh <= mdMax) {
					Ui.drawTop(ctx, this.textRenderer, Ui.text(Ui.fit(this.textRenderer, l.text(), w)), x, y,
						Ui.TOP_BODY, P(C_MUTED));
				}
				y += lh + 2;
				count++;
				first = false;
				continue;
			}
			first = false;
			int indent = l.kind() == 2 ? 16 : 0;
			List<String> wrapped = Ui.wrap(this.textRenderer, l.text(), w - indent);
			for (int i = 0; i < wrapped.size() && count < maxLines; i++) {
				if (drawAll && y >= mdMin && y + lh <= mdMax) {
					if (i == 0 && l.kind() == 2) {
						// Gefuellter Punkt in Akzentfarbe, auf Hoehe der Schriftmitte.
						rrect(ctx, x + 2, y + 4, 6, 6, 3, ocAccent());
					}
					Ui.drawTop(ctx, this.textRenderer, Ui.text(wrapped.get(i)), x + indent, y, Ui.TOP_BODY,
						l.kind() == 2 ? P(C_BODY) : P(C_MUTED));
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
		clipPage(ctx, cw);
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
			y = statusRow(ctx, "check_circle", P(C_OK), "lumilib.updates.all_current", y);
		}
		int rowH = 42;
		for (Object[] u : ups) {
			Surface.glassCard(ctx, cx, y, cw, rowH, Theme.CARD);
			HubEntry he = new HubEntry((String) u[0], Text.literal((String) u[1]), (String) u[2], Text.empty(),
				HubEntry.State.PRESENT, null, null);
			drawModIcon(ctx, he, cx + pad, y + (rowH - 22) / 2, 22);
			String link = (String) u[5];
			int right = cx + cw - pad;
			if (SiteFeed.usable(link) != null && !link.isEmpty()) {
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
			boolean done = "lumilib.updates.all_installed".equals(status);
			y = statusRow(ctx, done ? "check_circle" : "cloud", done ? P(C_OK) : P(C_MUTED), status, y);
		}
		int newH = 48;
		for (SiteFeed.Mod m : fresh) {
			Surface.glassCard(ctx, cx, y, cw, newH, Theme.CARD);
			HubEntry he = new HubEntry(m.id(), Text.literal(m.name()), "", Text.empty(), HubEntry.State.MISSING,
				m.page(), null);
			drawModIcon(ctx, he, cx + pad, y + (newH - 28) / 2, 28);
			int right = cx + cw - pad;
			if (SiteFeed.usable(m.page()) != null) {
				right -= pageButton(ctx, Text.translatable("lumilib.updates.view").getString(), right,
					y + (newH - 20) / 2, 20, false, mouseX, mouseY, () -> openLink(m.page())) + 12;
			}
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
				int mw = Ui.widthSmall(this.textRenderer, meta);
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
		fadeEdges(ctx, cx - 2, cw + 4, listTop - 1, listBottom, maxScroll);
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
				.open(Identifier.of(LumiLib.MOD_ID,
					LangOverride.german() ? "whats_new_de.md" : "whats_new.md"))) {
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

	/**
	 * "Was ist neu" - im Stil des Menues (2.4).
	 *
	 * Vorher: Glas mit Saum, Titel in Minecrafts grosser Schrift, hohle
	 * Kreise als Aufzaehlung - das sah aus wie das alte Menue. Jetzt: ruhige
	 * Flaeche mit feiner Linie ueber abgedunkeltem Menue, Version als Pille,
	 * Abschnitte als leise Ueberschriften, Punkte in Akzentfarbe, Fuss mit
	 * Trennlinie und Knopf. Ein Rollbalken zeigt, dass es weitergeht.
	 */
	private void renderWhatsNew(DrawContext ctx, int mouseX, int mouseY) {
		List<MdLine> lines = this.whatsNew;
		if (lines == null) {
			return;
		}
		// Ueber allem, was das Menue schon gezeichnet hat.
		ctx.createNewRootLayer();
		rrect(ctx, px, py, pw, ph, s(12), 0x99000000);

		int w = 500;
		int h = Math.min(460, Math.round(ph / pageS) - 50);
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
			rrect(ctx, wnX - 1, wnY - 1, w + 2, h + 2, 13, P(C_BORDER));
			rrect(ctx, wnX, wnY, w, h, 12, P(C_WIN));

			int x = wnX + 24;
			int y = wnY + 22;
			// Version als Pille, darunter die Ueberschrift
			String ver = LumiLib.version();
			float vpx = 11.0F;
			int vh = 20;
			int vw = Math.round(txtW(ver, vpx, false)) + 18;
			rrect(ctx, x, y, vw, vh, vh / 2, withAlpha(ocAccent(), 0x2E));
			txtMid(ctx, ver, x + 9, y + vh / 2.0F, vpx,
				Theme.isDark() ? Anim.mix(ocAccent(), 0xFFFFFFFF, 0.45F) : ocAccent(), false);
			y += vh + 10;
			txt(ctx, Text.translatable("lumilib.whatsnew.heading").getString(), x, y, 20.0F, P(C_TEXT), true);
			y += Math.round(capH(20.0F, true)) + 18;

			int top = y;
			int footH = 58;
			int bottom = wnY + h - footH - 8;
			int bodyW = w - 48 - 10;
			this.wnContentH = drawMarkdown(ctx, lines, 0, 0, bodyW, false, 400);
			int maxS = Math.max(0, wnContentH - (bottom - top));
			this.wnScroll = Math.max(0, Math.min(maxS, this.wnScroll));
			this.mdMin = top;
			this.mdMax = bottom;
			drawMarkdown(ctx, lines, x, top - wnScroll, bodyW, true, 400);
			this.mdMin = Integer.MIN_VALUE;
			this.mdMax = Integer.MAX_VALUE;

			// Rollbalken, nur wenn es etwas zu rollen gibt
			if (maxS > 0) {
				int trackX = wnX + w - 14;
				int trackH = bottom - top;
				int thumbH = Math.max(28, Math.round(trackH * (trackH / (float) (trackH + maxS))));
				int thumbY = top + Math.round((trackH - thumbH) * (wnScroll / (float) maxS));
				rrect(ctx, trackX, top, 4, trackH, 2, P(C_LINE));
				rrect(ctx, trackX, thumbY, 4, thumbH, 2, P(0xFF3A414D));
			}

			// Fuss
			int fy = wnY + h - footH;
			ctx.fill(wnX + 1, fy, wnX + w - 1, fy + 1, P(C_LINE));
			String ok = Text.translatable("lumilib.whatsnew.ok").getString();
			float bpx = 13.0F;
			this.wnBtnW = Math.round(txtW(ok, bpx, true)) + 32;
			this.wnBtnH = 32;
			this.wnBtnX = wnX + w - 24 - wnBtnW;
			this.wnBtnY = fy + (footH - wnBtnH) / 2;
			boolean over = Draw.inside(lmx, lmy, wnBtnX, wnBtnY, wnBtnW, wnBtnH);
			float hb = hov("wn.ok", over);
			rrect(ctx, wnBtnX, wnBtnY, wnBtnW, wnBtnH, 8, Anim.mix(ocAccent(), Anim.mix(ocAccent(), 0xFFFFFFFF, 0.14F), hb));
			txtMid(ctx, ok, wnBtnX + 16, wnBtnY + wnBtnH / 2.0F, bpx, Theme.onAccent(), true);
			txtMid(ctx, Text.translatable("lumilib.whatsnew.more").getString(), x, wnBtnY + wnBtnH / 2.0F,
				12.0F, P(C_MUTED), false);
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

	@Override
	protected boolean followsGuiScale() {
		return false;
	}

	/**
	 * Anteil des Bildschirms, den das Fenster je GUI-Stufe einnimmt.
	 *
	 * DAS GANZE MENUE WAECHST MIT DER STUFE. Vorher fuellte das Fenster
	 * immer 81 % der Breite, und alles darin rechnete mit k von dieser
	 * Breite aus - die Stufe aenderte also fast nichts. Jetzt ist die Stufe
	 * die Groesse des Fensters, und mit ihr wachsen Schrift, Icons und
	 * Abstaende im selben Verhaeltnis. Auto bleibt bei 81 %.
	 */
	private static float panelShare() {
		return switch (LumiLib.cfg.guiScale) {
			case 1 -> 0.62F;
			case 2 -> 0.78F;
			case 3 -> 0.88F;
			case 4 -> 0.96F;
			default -> 0.81F;
		};
	}

	/** Kleiner wird es nicht - darunter waere die Schrift nicht mehr lesbar. */
	private static final float MIN_K = 0.6F;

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
		// Hover, gedrueckte Knoepfe und Hinweis (2.4)
		LIGHT.put(0xFF1A1E25, 0xFFEEF0F3);
		LIGHT.put(0xFF2A303A, 0xFFE1E5EA);
		LIGHT.put(0xFF3A414D, 0xFFB9BFC9);
		LIGHT.put(0xFF1F242C, 0xFFFFFFFF);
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
		// Farbwaehler und Hinweise: fehlten hier und blieben im hellen Modus
		// dunkel - mit dunkler Schrift darauf, also unlesbar.
		LIGHT.put(0xFF181B21, 0xFFFFFFFF);
		LIGHT.put(0xFF22262E, 0xFFEEF0F4);
		LIGHT.put(0xFF2F353F, 0xFFC8CDD5);
		LIGHT.put(0xFFE6E9EF, 0xFF23272F);
	}

	/** Farbe der Menue-Palette, im hellen Thema umgesetzt - auch fuer SettingsList. */
	static int pal(int dark) {
		return P(dark);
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

	/** Leerraum hinter dem letzten Zeichen (Vorschub minus sichtbare Breite). */
	private float inkTrail(String str, float px) {
		com.lumitier.lumilib.client.gpu.SdfFont f = com.lumitier.lumilib.client.gpu.SdfText.font(false);
		if (f == null || str.isEmpty()) {
			return 0.0F;
		}
		com.lumitier.lumilib.client.gpu.SdfFont.Glyph g = f.glyph(str.charAt(str.length() - 1));
		if (g == null) {
			return 0.0F;
		}
		float sc = f.scale(px);
		// Der Kasten im Atlas traegt rechts den Rand des Abstandsfeldes mit.
		return Math.max(0.0F, (g.adv - g.bx - g.w) * sc + f.inkTopOffset(px));
	}

	private float capH(float px, boolean bold) {
		com.lumitier.lumilib.client.gpu.SdfFont f = com.lumitier.lumilib.client.gpu.SdfText.font(bold);
		return f == null ? 7.0F : f.capHeight(px);
	}

	/** Abstand von der Stelle, die txt bekommt, zur Mitte der sichtbaren Grossbuchstaben. */
	private float capMid(float px, boolean bold) {
		com.lumitier.lumilib.client.gpu.SdfFont f = com.lumitier.lumilib.client.gpu.SdfText.font(bold);
		return f == null ? 3.5F : f.inkTopOffset(px) + f.capInk(px) / 2.0F;
	}

	/** Text senkrecht mittig auf centerY. */
	private void txtMid(DrawContext ctx, String str, float x, float centerY, float px, int argb, boolean bold) {
		txt(ctx, str, x, centerY - capMid(px, bold), px, argb, bold);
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
		return Ui.trimEnd(s0) + "…";
	}

	// ------------------------------------------------------------------
	// GEFUEHL DER KNOEPFE
	//
	// Hover blendet in gut 100 ms ein und aus statt hart umzuspringen, und
	// ein Klick drueckt den Knopf sichtbar ein (auf 94 %, dann zurueck).
	// Beides zusammen macht den Unterschied zwischen "Rechteck, das die
	// Farbe wechselt" und "Knopf".
	// ------------------------------------------------------------------

	private final java.util.Map<String, Float> hoverT = new java.util.HashMap<>();
	private boolean mouseDown;
	private double downX, downY;
	private long pulseAt;

	/** Weicher Hover-Anteil 0..1 fuer das Element {@code id}. */
	private float hov(String id, boolean over) {
		float t = this.hoverT.getOrDefault(id, 0.0F);
		float n = Anim.approach(t, over ? 1.0F : 0.0F, this.frameDt, 45.0F);
		this.hoverT.put(id, n);
		return n;
	}

	/** Knopf beginnen: eingedrueckt, solange er gehalten wird, und kurz nach dem Klick. */
	private void pressIn(DrawContext ctx, int x, int y, int w, int h) {
		var pose = ctx.getMatrices();
		pose.pushMatrix();
		if (!Draw.inside(this.downX, this.downY, x, y, w, h)) {
			return;
		}
		float k0;
		if (this.mouseDown) {
			k0 = 0.94F;
		} else {
			float t = Anim.enabled() ? Anim.progress(this.pulseAt, 160) : 1.0F;
			if (t >= 1.0F) {
				return;
			}
			k0 = 0.94F + 0.06F * Anim.easeOut(t);
		}
		float cx = x + w / 2.0F;
		float cy = y + h / 2.0F;
		pose.translate(cx, cy);
		pose.scale(k0, k0);
		pose.translate(-cx, -cy);
	}

	private void pressOut(DrawContext ctx) {
		ctx.getMatrices().popMatrix();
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

	private static final float SIDE_OPEN = 224.0F;
	private static final float SIDE_SHUT = 64.0F;

	/** Fenster, Seitenleiste und Inhaltsbereich - laeuft jedes Bild, weil die Leiste animiert. */
	private void layoutLauncher() {
		float share = panelShare();
		float pwF = this.width * share;
		float phF = pwF * (REF_H / REF_W);
		// Hoehe begrenzt genauso: auf flachen Fenstern zaehlt sie zuerst.
		float maxH = this.height * Math.min(0.94F, share + 0.11F);
		if (phF > maxH) {
			phF = maxH;
			pwF = phF * (REF_W / REF_H);
		}
		// Mindestgroesse, aber nie groesser als der Bildschirm.
		float minW = Math.min(REF_W * MIN_K, Math.min(this.width * 0.96F, this.height * 0.94F * (REF_W / REF_H)));
		if (pwF < minW) {
			pwF = minW;
			phF = pwF * (REF_H / REF_W);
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

		this.sy = this.py + this.topH;
		this.sw = sideW;
		this.sh = this.ph - this.topH;

		this.cx = this.px + sideW + s(20);
		this.cy = this.py + this.topH + s(22);
		this.cw = this.px + this.pw - s(26) - this.cx;
		this.statusY = this.py + this.ph - this.statusH;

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

	/**
	 * Kleiner Hinweiskasten.
	 *
	 * below = true: x ist die Mitte des Elements, y die Oberkante des
	 * Kastens (er haengt darunter). Sonst: x ist die linke Kante, y die
	 * Mitte (rechts neben der Seitenleiste).
	 *
	 * IM STIL DER KOPFLEISTE: Schrift in UI-Groesse (12 Entwurfspixel wie
	 * die Kopfleiste), knapper Rand, eine Linie statt Glas mit dickem Saum.
	 * Vorher war es Glas mit Rand und Minecrafts Koerperschrift - die Blase
	 * war doppelt so gross wie alles daneben und deckte die Zeile darunter ab.
	 *
	 * EIGENE EBENE: Flaechen gleicher Art zeichnet Minecraft gesammelt, ein
	 * flacher Kasten laege sonst unter der Schrift der Karten. Eine neue
	 * Ebene kommt nach allem, was vorher gezeichnet wurde.
	 */
	private void drawTip(DrawContext ctx, String label, int x, int y, boolean below) {
		ctx.createNewRootLayer();
		float fpx = 12 * k;
		int padX = s(9);
		int th = s(26);
		int tw = Math.round(txtW(label, fpx, false)) + 2 * padX;
		int bx = below ? x - tw / 2 : x;
		int by = below ? y : y - th / 2;
		// Nie aus dem Fenster laufen.
		bx = Math.max(px + s(6), Math.min(bx, px + pw - s(6) - tw));
		int r = s(6);
		rrect(ctx, bx, by + s(3), tw, th, r, 0x38000000);
		rrect(ctx, bx - 1, by - 1, tw + 2, th + 2, r + 1, P(C_CARD_LINE_HOVER));
		rrect(ctx, bx, by, tw, th, r, P(0xFF1F242C));
		txtMid(ctx, label, bx + padX, by + th / 2.0F, fpx, P(C_TEXT), false);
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
		float hT = hov("top.toggle", overT);
		pressIn(ctx, tbx, tby, tb, tb);
		if (hT > 0.0F) {
			rrect(ctx, tbx, tby, tb, tb, s(8), Anim.alpha(P(C_FIELD), hT));
		}
		icon(ctx, LumiLib.cfg.sidebarOpen ? "side_close" : "side_open",
			tbx + (tb - 18 * k) / 2.0F, mid - 9 * k, 18 * k, Anim.mix(P(C_MUTED), P(C_TEXT), hT));
		pressOut(ctx);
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

		// Seiten: links nach der Marke, aber nie weiter links als der Inhalt.
		// Mit offener Seitenleiste beginnen so der Strich unter "Mods", die
		// Kategorien und die Karten auf derselben senkrechten Linie.
		x = Math.max(x, cx - 9 * k);
		int favCount = pinnedCount();
		int updCount = updateCount() + feedUpdateCount();

		boolean ov = onOverview();
		x = navTab(ctx, x, "grid", "lumilib.nav.mods", HubEntry.all().size(), ov && !favView, "mods", mouseX, mouseY);
		x = navTab(ctx, x, "heart", "lumilib.nav.favorites", favCount, ov && favView, "favorites", mouseX, mouseY);
		x = navTab(ctx, x, "download", "lumilib.nav.updates", updCount, showUpdates,
			"updates", mouseX, mouseY);
		x = navTab(ctx, x, "settings", "lumilib.nav.settings", 0, "lumilib".equals(selectedId), "settings", mouseX, mouseY);
		x = navTab(ctx, x, "history", "lumilib.nav.history", 0, showHistory, "history", mouseX, mouseY);

		// Rechts: Schliessen, Konto, Suche
		int cb = s(34);
		int cbx = px + pw - s(20) - cb;
		int cby = Math.round(mid - cb / 2.0F);
		boolean overC = Draw.inside(mouseX, mouseY, cbx, cby, cb, cb);
		float hC = hov("top.close", overC);
		pressIn(ctx, cbx, cby, cb, cb);
		rrect(ctx, cbx, cby, cb, cb, s(8), Anim.mix(P(C_FIELD), P(0xFF2A303A), hC));
		icon(ctx, "close", cbx + (cb - 18 * k) / 2.0F, mid - 9 * k, 18 * k, Anim.mix(P(C_MUTED), P(C_TEXT), hC));
		pressOut(ctx);
		this.navHits.add(new NavHit(cbx, cby, cb, cb, "close"));

		int av = s(34);
		int avx = cbx - s(12) - av;
		int avy = Math.round(mid - av / 2.0F);
		boolean overA = Draw.inside(mouseX, mouseY, avx, avy, av, av);
		rrect(ctx, avx, avy, av, av, s(9), Anim.mix(P(C_FIELD_LINE), P(0xFF3A414D), hov("top.avatar", overA)));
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
			this.pendingTipX = avx + av / 2;
			this.pendingTipY = avy + av + s(6);
		}

		// Zahnrad: direkt zu den LumiLib-Einstellungen. Zusaetzlich zum
		// Reiter, weil man es an dieser Stelle sucht.
		int gb = s(34);
		int gx = avx - s(10) - gb;
		boolean overG = Draw.inside(mouseX, mouseY, gx, cby, gb, gb);
		boolean onSettings = "lumilib".equals(selectedId);
		float hG = hov("top.gear", overG);
		pressIn(ctx, gx, cby, gb, gb);
		rrect(ctx, gx, cby, gb, gb, s(8), onSettings ? withAlpha(ocAccent(), 0x30)
			: Anim.mix(P(C_FIELD), P(0xFF2A303A), hG));
		icon(ctx, "settings", gx + (gb - 18 * k) / 2.0F, mid - 9 * k, 18 * k,
			onSettings ? ocAccent() : Anim.mix(P(C_MUTED), P(C_TEXT), hG));
		pressOut(ctx);
		this.navHits.add(new NavHit(gx, cby, gb, gb, "settings"));
		if (overG) {
			this.pendingTip = Text.translatable("lumilib.nav.lumilib_settings").getString();
			this.pendingTipX = gx + gb / 2;
			this.pendingTipY = cby + gb + s(6);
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
		String kbd = Text.translatable("lumilib.nav.search_key").getString();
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
		float h = hov("tab." + action, over);
		int fg = on ? P(C_TEXT) : Anim.mix(P(0xFF9AA1AD), P(C_TEXT), h);
		float mid = py + topH / 2.0F;
		// Hover als leise Flaeche hinter dem Reiter, nicht nur als hellere Schrift.
		if (!on && h > 0.0F) {
			int bh = s(34);
			rrect(ctx, ix + s(4), Math.round(mid - bh / 2.0F), iw - s(8), bh, s(8), Anim.alpha(P(C_FIELD), h));
		}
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
			// Links und rechts gleich weit ueber den Inhalt (Symbol bis
			// letzter Buchstabe bzw. Zahl), gemessen an der sichtbaren Schrift.
			float left = x + 14 * k;
			float right = x + w - 14 * k - (c != null ? 0.0F : inkTrail(label, lpx));
			float over0 = 5 * k;
			rrect(ctx, Math.round(left - over0), py + topH - s(3), Math.round(right - left + 2 * over0), s(3), s(1),
				ocAccent());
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
		// Website und Anleitung nur, wenn lumitier.dev antwortet.
		boolean site = SiteFeed.online();
		int linksTop = py + ph - s(14) - rowH * (site ? 3 : 1);
		Draw.hLine(ctx, x + s(6), linksTop - s(10), w - s(12), P(C_LINE));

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
				float h = hov("side." + e.id(), over);
				pressIn(ctx, x, ry, w, rowH);
				if (sel) {
					rrect(ctx, x, ry, w, rowH, s(8), P(0xFF1F2430));
					rrect(ctx, x, ry + s(9), s(3), rowH - s(18), s(2), ocAccent());
				} else if (h > 0.0F) {
					rrect(ctx, x, ry, w, rowH, s(8), Anim.alpha(P(0xFF1A1E25), h));
				}
				int is = s(22);
				int ix = wide ? x + s(10) : x + (w - is) / 2;
				drawModIcon(ctx, e, ix, ry + (rowH - is) / 2, is);
				if (wide) {
					float npx = 13.5F * k;
					String n = fit(e.name().getString(), npx, false, w - s(46) - s(2));
					int col = e.state() == HubEntry.State.MISSING ? P(C_FAINT) : (sel ? P(C_TEXT) : P(C_BODY));
					if (!sel && e.state() != HubEntry.State.MISSING) {
						col = Anim.mix(col, P(C_TEXT), h);
					}
					txtMid(ctx, n, x + s(42), ry + rowH / 2.0F, npx, Anim.alpha(col, labelAlpha), false);
				} else if (over) {
					this.sideTip = e.name().getString();
					this.sideTipY = ry + rowH / 2;
				}
				pressOut(ctx);
				this.navHits.add(new NavHit(x, Math.max(ry, sideListTop), w,
					Math.min(ry + rowH, sideListBottom) - Math.max(ry, sideListTop), "mod:" + e.id()));
			}
			ry += rowH + s(2);
		}
		Sdf.clip(null);
		ctx.disableScissor();
		if (maxScroll > 0) {
			// Schmaler Strich am Rand, wenn nicht alle Mods hineinpassen.
			int vh = sideListBottom - sideListTop;
			int th = Math.max(s(24), Math.round(vh * (vh / (float) sideListHeight)));
			int tw = Math.max(2, s(3));
			rrect(ctx, px + sw - s(5), sideListTop + Math.round((vh - th) * (sideScroll / (float) maxScroll)),
				tw, th, tw / 2, P(0xFF3A414D));
		}

		sideLink(ctx, x, linksTop, w, rowH, wide, labelAlpha, "bell", "lumilib.nav.whats_new", "whatsnew", mouseX, mouseY);
		if (site) {
			sideLink(ctx, x, linksTop + rowH, w, rowH, wide, labelAlpha, "globe", "lumilib.nav.website", "website", mouseX, mouseY);
			sideLink(ctx, x, linksTop + rowH * 2, w, rowH, wide, labelAlpha, "book", "lumilib.nav.docs", "info", mouseX, mouseY);
		}
	}

	private void sideLink(DrawContext ctx, int x, int y, int w, int h, boolean wide, float alpha,
	                      String iconName, String key, String action, int mouseX, int mouseY) {
		boolean over = Draw.inside(mouseX, mouseY, x, y, w, h);
		float hv = hov("link." + action, over);
		pressIn(ctx, x, y, w, h);
		if (hv > 0.0F) {
			rrect(ctx, x, y, w, h, s(8), Anim.alpha(P(0xFF1A1E25), hv));
		}
		float is = 18 * k;
		float ix = wide ? x + 12 * k : x + (w - is) / 2.0F;
		icon(ctx, iconName, ix, y + (h - is) / 2.0F, is, Anim.mix(P(C_MUTED), P(C_TEXT), hv));
		String label = Text.translatable(key).getString();
		if (wide) {
			txtMid(ctx, label, x + s(42), y + h / 2.0F, 13.5F * k, Anim.alpha(Anim.mix(P(C_BODY), P(C_TEXT), hv), alpha), false);
		} else if (over) {
			this.sideTip = label;
			this.sideTipY = y + h / 2;
		}
		pressOut(ctx);
		this.navHits.add(new NavHit(x, y, w, h, action));
	}

	// ------------------------------------------------------------------
	// Statuszeile
	// ------------------------------------------------------------------

	private void renderStatus(DrawContext ctx, int mouseX, int mouseY) {
		int y = this.statusY;
		Draw.hLine(ctx, cx, y, cw, P(C_LINE));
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

		if (!SiteFeed.online()) {
			return;
		}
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

	/** Mitte der Titelzeile einer Mod- oder Update-Seite: Zurueck, Titel, Suche, Knoepfe. */
	private float headMid() {
		return cy + Metrics.TITLE_H / 2.0F * pageS;
	}

	/** Oberkante fuer den Titel, damit seine Grossbuchstaben auf dieser Mitte sitzen. */
	private float titleTop() {
		return cy + (Metrics.TITLE_H - Ui.capHeightOf(Ui.TOP_TITLE, true)) / 2.0F - Ui.inkTopOffsetOf(Ui.TOP_TITLE, true);
	}

	private void renderHeaderNav(DrawContext ctx, int mouseX, int mouseY) {
		if (!canBack()) {
			return;
		}
		int b = s(28);
		int bx = cx;
		int by = Math.round(headMid() - b / 2.0F);
		boolean over = Draw.inside(mouseX, mouseY, bx, by, b, b);
		float h = hov("page.back", over);
		pressIn(ctx, bx, by, b, b);
		outline(ctx, bx, by, b, b, s(7), Anim.mix(P(C_FIELD_LINE), P(0xFF353B46), h),
			Anim.mix(P(C_FIELD), P(0xFF22272F), h), 1);
		icon(ctx, "chev_left", bx + (b - 16 * k) / 2.0F, headMid() - 8 * k, 16 * k, Anim.mix(P(C_MUTED), P(C_TEXT), h));
		pressOut(ctx);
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
			// Erster Satz als Aussage, der Rest darunter als Hinweis - wie auf
			// der leeren Verlaufsseite. Vorher blieb ein Wort allein in Zeile zwei.
			int cut = msg.indexOf(". ");
			String head = cut < 0 ? msg : msg.substring(0, cut + 1);
			String hint = cut < 0 ? "" : msg.substring(cut + 2);
			float hpx = 16 * k;
			float mpx = 14 * k;
			float ly = ey + 44 * k;
			txt(ctx, fit(head, hpx, false, ew), ex + (ew - txtW(head, hpx, false)) / 2.0F, ly, hpx, P(C_BODY), false);
			ly += 26 * k;
			StringBuilder line = new StringBuilder();
			List<String> lines = new ArrayList<>();
			for (String word : hint.split(" ")) {
				String tryLine = line.isEmpty() ? word : line + " " + word;
				if (txtW(tryLine, mpx, false) > ew && !line.isEmpty()) {
					lines.add(line.toString());
					line = new StringBuilder(word);
				} else {
					line = new StringBuilder(tryLine);
				}
			}
			lines.add(line.toString());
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
		fadeEdges(ctx, cx - 8, cw + 16, top - 6, listBottom, maxScroll);
	}

	/** Kategorien als Pillen, rechts die Sortierung. */
	private void renderChips(DrawContext ctx, int mouseX, int mouseY) {
		this.tabHits.clear();
		this.tabIds.clear();
		List<String> ids = new ArrayList<>();
		ids.add("all");
		ids.addAll(com.lumitier.lumilib.api.LumiCatalog.CATEGORIES);
		List<HubEntry> pool = base(this.visible);
		boolean searching = !this.search.text().trim().isEmpty();
		// Die Favoriten haben vielleicht nichts in der gewaehlten Kategorie. Dann
		// zurueck auf "Alle", statt eine leere Seite ohne Auswahl zu zeigen.
		if (!searching && !"all".equals(tab) && pool.stream().noneMatch(e -> inTab(e, tab))) {
			tab = "all";
			this.cards = tabbed(this.visible);
		}
		// Nichts da, nichts zu filtern oder zu sortieren.
		if (pool.isEmpty()) {
			this.sortW = 0;
			this.segW = 0.0F;
			return;
		}

		// Sortierung rechts
		String sortLabel = Text.translatable(SORT_KEYS[sortMode]).getString();
		float spx = 13.5F * k;
		int y = cy;
		int h = s(32);
		float mid = y + h / 2.0F;
		int sw0 = Math.round(10 * k + 15 * k + 8 * k + txtW(sortLabel, spx, false) + 12 * k);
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

		// EINE LEISTE statt einzelner Pillen: Fuenf Umrisse nebeneinander
		// waren unruhig. Umrandet ist jetzt nur das Ganze, die Auswahl ist
		// eine Flaeche darin und gleitet beim Wechsel hinueber.
		float lpx = 13.5F * k;
		float cpx = 12 * k;
		int in = Math.max(1, s(3));
		List<String> labels = new ArrayList<>();
		List<String> counts = new ArrayList<>();
		List<int[]> segs = new ArrayList<>();
		float x = cx + in;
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
			float w = 14 * k + txtW(label, lpx, false) + 7 * k + txtW(count, cpx, false) + 14 * k;
			if (x + w + in > sortX - s(12)) {
				break;
			}
			int ix = Math.round(x);
			segs.add(new int[] { ix, Math.round(x + w) - ix });
			labels.add(label);
			counts.add(count);
			this.tabHits.add(new int[] { ix, y, Math.round(x + w) - ix, h });
			this.tabIds.add(id);
			x += w;
		}
		// Eine einzige Kategorie ist keine Auswahl.
		if (segs.size() < 2) {
			this.tabHits.clear();
			this.tabIds.clear();
			this.segW = 0.0F;
			return;
		}
		outline(ctx, cx, y, Math.round(x) + in - cx, h, s(9), P(C_CARD_LINE), P(C_CARD), 1);

		int sel = this.tabIds.indexOf(tab);
		if (sel >= 0) {
			float tx = segs.get(sel)[0] - cx;
			float tw = segs.get(sel)[1];
			if (this.segW <= 0.0F || !Anim.enabled()) {
				this.segX = tx;
				this.segW = tw;
			} else {
				this.segX = Anim.approach(this.segX, tx, this.frameDt, Anim.SLIDE_MS);
				this.segW = Anim.approach(this.segW, tw, this.frameDt, Anim.SLIDE_MS);
			}
			int gx = cx + Math.round(this.segX);
			rrect(ctx, gx, y + in, cx + Math.round(this.segX + this.segW) - gx, h - 2 * in, s(7), P(0xFF2A303A));
		} else {
			this.segW = 0.0F;
		}
		for (int i = 0; i < segs.size(); i++) {
			String id = this.tabIds.get(i);
			int ix = segs.get(i)[0];
			boolean on = i == sel;
			float hp = hov("pill." + id, Draw.inside(mouseX, mouseY, ix, y, segs.get(i)[1], h));
			txtMid(ctx, labels.get(i), ix + 14 * k, mid, lpx,
				on ? P(C_TEXT) : Anim.mix(P(0xFFB3B9C4), P(C_TEXT), hp), false);
			txtMid(ctx, counts.get(i), ix + 21 * k + txtW(labels.get(i), lpx, false), mid, cpx,
				on ? P(C_MUTED) : P(0xFF737B88), false);
		}
	}

	/** Lage der Auswahl in der Kategorien-Leiste, relativ zu cx; laeuft ihrem Ziel nach. */
	private float segX, segW;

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
		if (mod.state() == HubEntry.State.REGISTERED && ServerRules.disabled(mod.id())) {
			icon(ctx, "lock", mx0, my0 - 6 * k, 12 * k, Theme.WARN);
			txtMid(ctx, Text.translatable("lumilib.card.server_off").getString(), mx0 + 16 * k, my0, mpx, Theme.WARN, false);
		} else switch (mod.state()) {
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
		float headY = titleTop();
		Ui.drawTopF(ctx, this.textRenderer, Ui.titleOf(mod.name()), titleX(), headY,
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
			// Auf derselben Schreiblinie wie der Titel.
			Ui.drawTopF(ctx, this.textRenderer, Ui.small("v" + mod.version()),
				titleX() + Ui.widthTitle(this.textRenderer, mod.name().getString()) + 8,
				headY + Ui.inkTopOffsetOf(Ui.TOP_TITLE, true) + Ui.capHeightOf(Ui.TOP_TITLE, true)
					- Ui.capHeightOf(Ui.TOP_SMALL, false) - Ui.inkTopOffsetOf(Ui.TOP_SMALL, false),
				Ui.TOP_SMALL, Theme.TEXT_FAINT);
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

		clipPage(ctx, bodyW);
		// Liegt der Farbwaehler darueber, reagiert die Seite nicht auf die Maus -
		// sonst leuchten unter ihm Zeilen auf und ihre Erklaerungen klappen aus.
		boolean covered = ColourPopup.isOpen();
		int bottom = renderModBody(ctx, mod, cx, listTop - scroll, bodyW,
			covered ? -10000 : mouseX, covered ? -10000 : mouseY);
		Sdf.clip(null);
		ctx.disableScissor();
		// Etwas Luft unten, sonst schneidet das Fenster die Randlinie der letzten Gruppe ab.
		contentHeight = bottom - (listTop - scroll) + 6;
		fadeEdges(ctx, cx - 2, bodyW + 4, listTop - 1, listBottom, contentHeight - (listBottom - listTop));

		if (this.previewShown) {
			Preview.render(ctx, this.textRenderer, previewX, previewY, previewW, previewH,
				previewPage.previewEntity(), previewPage.previewsPlayer(),
				previewPage.previewPlayerName(), mouseX, mouseY);
		}

		// AUSSERHALB des Schnittfensters: Der Farbwaehler liegt ueber der
		// Seite und soll ueber deren Rand hinausragen duerfen. Innerhalb
		// waere er an derselben Kante abgeschnitten wie die Liste.
		SettingsList.renderTip(ctx, this.textRenderer, cx + bodyW, listBottom + 12);
		ColourPopup.watch(this.pageListY);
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
		// Gemittet nach den Grossbuchstaben, sonst sitzt der Text zu hoch.
		int lead = Ui.advance(Ui.BODY_H, Ui.BODY_D, 3);
		float ty = y + (boxH - (lines.size() - 1) * lead - Ui.capHeightOf(Ui.TOP_BODY, false)) / 2.0F
			- Ui.inkTopOffsetOf(Ui.TOP_BODY, false);
		for (String line : lines) {
			Ui.drawTopF(ctx, this.textRenderer, Ui.text(line),
				tx, ty, Ui.TOP_BODY, Theme.TEXT_MUTED);
			ty += lead;
		}

		y += boxH + Metrics.CARD_GAP;

		// Je nach Zustand ein anderer Knopf - oder keiner.
		if (mod.state() == HubEntry.State.MISSING) {
			if (SiteFeed.usable(mod.modrinth()) != null) {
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
			y = serverOffCard(ctx, mod, x, y, w);
		}

		SettingsPage page = settingsPage(mod);
		if (page != null) {
			// Lage MERKEN statt beim Klick neu ausrechnen. Genau diese
			// zweite Rechnung hat im Hub schon einmal Klickflaechen um acht
			// Pixel verschoben.
			//
			// Erster Abschnitt so weit von der Kopfkarte weg wie die
			// Abschnitte untereinander.
			y += Metrics.SET_SECTION_GAP - Metrics.CARD_GAP - 4;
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

		// ZUERST DAS ABSTANDSFELD: Fuer die bekannten Mods liegt die Zeichnung
		// des Logos im Icon-Atlas (tools/sdf_icons.py, aus den 512er-Logos).
		// Kachel als runde Flaeche, Zeichnung als Feld - beides wird in der
		// Zielgroesse neu gerechnet und ist damit in jeder Groesse und jeder
		// GUI-Stufe scharf. Vorher kam hier ein 64er-Sprite aus Minecrafts
		// GUI-Atlas, ohne Glaettung verkleinert: Treppen an den Ecken und
		// eine verwaschene Zeichnung.
		String glyph = "mod_" + mod.id();
		if (com.lumitier.lumilib.client.gpu.SdfIcons.has(glyph)) {
			boolean faint = mod.state() == HubEntry.State.MISSING;
			int tile = faint ? 0xD9F3EEEB : 0xFFF3EEEB;
			int ink = faint ? 0xD9E8A33D : 0xFFE8A33D;
			// Eckradius wie im Logo: knapp ein Viertel der Kante.
			int r = Math.max(2, Math.round(size * 0.23F));
			rrect(ctx, x, y, size, size, r, tile);
			if (com.lumitier.lumilib.client.gpu.SdfIcons.draw(ctx, glyph, x, y, size, ink)) {
				return;
			}
		}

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
		if (SettingsList.INPUT.charTyped(input)) {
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
		if (SettingsList.INPUT.keyPressed(input)) {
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
		this.mouseDown = false;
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
		this.mouseDown = true;
		this.downX = mx;
		this.downY = my;
		this.pulseAt = Anim.now();

		// Waehrend der Hub zugeht, nimmt er nichts mehr an. Sonst koennte
		// ein schneller Klick noch eine Mod oeffnen, die man gar nicht mehr
		// sieht.
		if (this.closingAt >= 0L) {
			return true;
		}
		if (ColourPopup.pipette()) {
			ColourPopup.pipetteClick(mx, my, this.width, this.height, click.button());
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
		SettingsList.INPUT.clickAt(pmx, pmy);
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
		if (clickBar(mx, my)) {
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
				// Grenzen: das LumiLib-Fenster, umgerechnet in die Koordinaten der Seite.
				ColourPopup.anchor(this.pageListY);
				ColourPopup.openAt(c, h.right(), h.y() + h.h(), h.y(),
					(int) Math.ceil(toPX(this.px)), (int) Math.ceil(toPY(this.py)),
					(int) Math.floor(toPX(this.px + this.pw)), (int) Math.floor(toPY(this.py + this.ph)));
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
		if (ColourPopup.pipette() || ColourPopup.dragging()) {
			return true;
		}
		// Rollen macht den Farbwaehler zu, auch wenn die Seite schon am Ende ist.
		ColourPopup.close();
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
