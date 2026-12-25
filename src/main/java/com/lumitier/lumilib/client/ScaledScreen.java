package com.lumitier.lumilib.client;

import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.util.Window;
import net.minecraft.text.Text;

/**
 * Ein Bildschirm, der auf jeder GUI-Stufe gleich gross aussieht.
 *
 * WARUM: Die Oberflaeche ist fuer GUI 2 auf 1920x1080 entworfen - 960x540
 * logische Pixel. Auf GUI 3 bleiben nur 640x360, die Sidebar laeuft ueber
 * und Namen werden abgeschnitten. Auf GUI 1 sind es 1920x1080 und alles
 * ist winzig.
 *
 * WIE: Der Bildschirm rechnet sich eine eigene Groesse aus, so dass er im
 * Verhaeltnis zum Fenster immer so gross ist wie GUI 2 auf 1080p. Gezeichnet
 * wird mit einer Skalierung um alles herum, die Mauskoordinaten werden
 * umgerechnet. Unterklassen merken davon nichts: width, height und alle
 * Mauswerte sind bereits in der eigenen Groesse.
 *
 * AUF GUI 2 MIT 1080p IST DIE SKALIERUNG GENAU 1 - dort aendert sich nichts.
 *
 * FUER UNTERKLASSEN:
 *  - init() mit super.init() beginnen.
 *  - renderScaled() statt render(), KEIN super.render() darin.
 *  - scaledMouseClicked/-Released/-Dragged/-Scrolled statt der normalen
 *    Methoden. Die normalen sind final, damit niemand versehentlich mit
 *    unumgerechneten Koordinaten arbeitet.
 */
public abstract class ScaledScreen extends Screen {

	/** Entwurfsgroesse: GUI 2 auf 1920x1080. */
	public static final int DESIGN_W = 960;
	public static final int DESIGN_H = 540;

	/** Kleinste Flaeche in eigenen Pixeln, auf der der Hub noch Platz hat. */
	private static final int MIN_W = 640;
	private static final int MIN_H = 360;

	/** Neu ausmessen - nach einer Aenderung der GUI-Groesse. */
	public void rescale() {
		clearAndInit();
	}

	private float scale = 1.0F;
	private int realWidth;
	private int realHeight;

	/**
	 * OEFFNEN UND SCHLIESSEN, fuer jeden Bildschirm, der hiervon erbt.
	 *
	 * Steht hier und nicht in jedem Bildschirm einzeln, damit sich alle
	 * Menues von LumiLib und den Mods gleich bewegen - auch solche, die es
	 * noch nicht gibt. Wer sich selbst bewegt (der Hub), meldet das ueber
	 * animatesItself() ab.
	 */
	private long openedAt;
	private long closingAt = -1L;
	private Runnable afterClose;

	protected ScaledScreen(Text title) {
		super(title);
	}

	/** Faktor von eigenen auf Minecrafts GUI-Pixel. 1 heisst: wie GUI 2 auf 1080p. */
	/** Faktor auf die Pixeldichte; kleiner = mehr eigene Pixel, feinere Oberflaeche. */
	/**
	 * Feinere Dichte auf ganze Pixel runden (Standard). Fenster, die nur
	 * Abstandsfeld-Schrift und hochaufgeloeste Schriftbilder zeichnen, duerfen
	 * auch krumme Faktoren nehmen - etwa 1,35 wie die Seiten im LumiLib-Menue.
	 */
	protected boolean integerScale() {
		return true;
	}

	protected float densityFactor() {
		return 1.0F;
	}

	/**
	 * Kleinste Breite und Hoehe in eigenen Pixeln, mit der dieser Bildschirm
	 * noch zurechtkommt. Ist das Fenster kleiner, wird er im Ganzen kleiner
	 * gezeichnet, statt dass sich Knoepfe ueberlappen. 0 heisst: egal.
	 */
	protected int minLogicalWidth() {
		return 0;
	}

	protected int minLogicalHeight() {
		return 0;
	}

	/**
	 * Richtet sich die Pixeldichte nach der GUI-Stufe aus LumiLibs
	 * Einstellungen? Das LumiLib-Menue sagt nein: Es zeichnet immer in
	 * bester Dichte und setzt die Stufe als Fenstergroesse um (siehe
	 * LumiHubScreen.layoutLauncher). Sonst fielen Stufen durch das Runden
	 * auf ganze Pixel zusammen - 1 und 2 sahen gleich aus, 3 und 4 auch.
	 */
	protected boolean followsGuiScale() {
		return true;
	}

	public float uiScale() {
		return scale;
	}

	// ------------------------------------------------------------------
	// Groesse
	// ------------------------------------------------------------------

	/**
	 * Rechnet die eigene Groesse aus. Liest das FENSTER, nicht this.width:
	 * clearAndInit() ruft init() ohne width neu zu setzen - mit this.width
	 * wuerde zweimal skaliert.
	 */
	@Override
	protected void init() {
		if (this.client == null) {
			return;
		}
		Window win = this.client.getWindow();
		this.realWidth = win.getScaledWidth();
		this.realHeight = win.getScaledHeight();

		// Wie viele Bildschirmpixel ein eigener Pixel bekommt. 1080p -> 2,
		// 1440p -> 2,67, 4K -> 4. Nie unter 1, sonst wird es unscharf
		// kleiner als Minecraft selbst zeichnen kann.
		int fbW = win.getFramebufferWidth();
		int fbH = win.getFramebufferHeight();
		float target;
		int fixed = followsGuiScale() ? com.lumitier.lumilib.LumiLib.cfg.guiScale : 0;
		if (fixed > 0) {
			// FESTE STUFE, wie GUI 1 bis 4 in Minecraft - aber nur fuer
			// LumiLib, egal was in Minecrafts Optionen steht. Nie groesser,
			// als das Fenster hergibt: Unter 640x360 eigenen Pixeln passt
			// der Hub nicht mehr hinein, dann gilt die naechstkleinere Stufe.
			int fits = (int) Math.floor(Math.min(fbW / (float) MIN_W, fbH / (float) MIN_H));
			target = Math.max(1, Math.min(fixed, fits));
		} else {
			// AUTOMATISCH: so gross, dass die Entwurfsflaeche das Fenster
			// fuellt - das Verhalten bis 2.2.
			target = Math.min(fbW / (float) DESIGN_W, fbH / (float) DESIGN_H);
			// Knapp daneben zaehlt als ganze Zahl: Ein Fenster mit Titelleiste
			// hat 1017 statt 1080 Pixel Hoehe - dafuer soll nicht alles um 6 %
			// schrumpfen und unscharf werden.
			float rounded = Math.round(target);
			if (rounded >= 1.0F && Math.abs(target - rounded) < 0.15F) {
				target = rounded;
			}
			target = Math.max(1.0F, target);
		}

		// Dichte je Bildschirm: Das LumiLib-Menue zeichnet feiner (mehr
		// eigene Pixel), damit Einstellungsseiten zur Launcher-Ansicht passen.
		// GANZZAHLIG: Bei 1,2 Bildschirmpixeln je eigenem Pixel liegen Linien
		// und Kanten zwischen zwei Pixeln und werden weich. Auf die naechste
		// ganze Zahl gerundet bleibt alles scharf.
		if (densityFactor() != 1.0F) {
			target = integerScale()
				? Math.max(1.0F, Math.round(target * densityFactor()))
				: Math.max(1.0F, target * densityFactor());
		}

		if (minLogicalWidth() > 0) {
			target = Math.min(target, fbW / (float) minLogicalWidth());
		}
		if (minLogicalHeight() > 0) {
			target = Math.min(target, fbH / (float) minLogicalHeight());
		}

		int gui = Math.max(1, win.getScaleFactor());
		this.scale = target / gui;
		this.width = (int) Math.ceil(realWidth / scale);
		this.height = (int) Math.ceil(realHeight / scale);
	}

	// ------------------------------------------------------------------
	// Zeichnen
	// ------------------------------------------------------------------

	@Override
	public final void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
		if (this.openedAt == 0L) {
			this.openedAt = Anim.now();
		}
		// Schliessen durch? Dann jetzt wirklich weg, ohne noch ein Bild.
		if (this.closingAt >= 0L && Anim.progress(this.closingAt, Anim.CLOSE_MS) >= 1.0F) {
			finishClose();
			return;
		}
		int mx = (int) (mouseX / scale);
		int my = (int) (mouseY / scale);
		ctx.getMatrices().pushMatrix();
		ctx.getMatrices().scale(scale, scale);
		try {
			if (!animatesItself()) {
				// Dieselbe Bewegung wie beim Hub: aus 96 % wachsen und 8
				// Pixel von unten kommen, um die Mitte des Bildschirms.
				float in = Anim.easeOut(Anim.progress(this.openedAt, Anim.OPEN_MS));
				float out = this.closingAt >= 0L
					? Anim.easeIn(Anim.progress(this.closingAt, Anim.CLOSE_MS)) : 0.0F;
				float shown = in * (1.0F - out);
				if (shown < 1.0F) {
					float k = 0.96F + 0.04F * shown;
					float cx = this.width / 2.0F;
					float cy = this.height / 2.0F;
					ctx.getMatrices().translate(cx, cy + (1.0F - shown) * 8.0F);
					ctx.getMatrices().scale(k, k);
					ctx.getMatrices().translate(-cx, -cy);
				}
			}
			renderScaled(ctx, mx, my, delta);
			super.render(ctx, mx, my, delta);
		} finally {
			ctx.getMatrices().popMatrix();
		}
	}

	/** true, wenn der Bildschirm seine Bewegung selbst zeichnet. */
	protected boolean animatesItself() {
		return false;
	}

	/**
	 * Schliesst mit Bewegung und fuehrt danach {@code done} aus - meist
	 * {@code client.setScreen(parent)}. Ohne Animationen sofort.
	 *
	 * Ein zweiter Aufruf waehrend des Schliessens beendet sofort: Wer
	 * zweimal Escape drueckt, will nicht warten.
	 */
	protected final void closeAnimated(Runnable done) {
		if (this.closingAt >= 0L || !Anim.enabled()) {
			this.afterClose = done;
			finishClose();
			return;
		}
		this.afterClose = done;
		this.closingAt = Anim.now();
	}

	/** Gerade dabei zu schliessen? Dann nimmt der Bildschirm nichts mehr an. */
	protected final boolean closing() {
		return this.closingAt >= 0L;
	}

	private void finishClose() {
		this.closingAt = -1L;
		Runnable r = this.afterClose;
		this.afterClose = null;
		if (r != null) {
			r.run();
		}
	}

	/** Wie render(), aber in der eigenen Groesse. Kein super.render() aufrufen. */
	protected abstract void renderScaled(DrawContext ctx, int mouseX, int mouseY, float delta);

	/**
	 * Minecrafts Hintergrund laeuft AUSSERHALB der Skalierung (renderWithTooltip
	 * ruft ihn vor render auf). Er braucht also die echte Groesse - sonst
	 * deckt er auf GUI 1 nur ein Viertel des Fensters ab.
	 */
	@Override
	public void renderBackground(DrawContext ctx, int mouseX, int mouseY, float delta) {
		int w = this.width;
		int h = this.height;
		this.width = realWidth > 0 ? realWidth : w;
		this.height = realHeight > 0 ? realHeight : h;
		try {
			super.renderBackground(ctx, mouseX, mouseY, delta);
		} finally {
			this.width = w;
			this.height = h;
		}
	}

	// ------------------------------------------------------------------
	// Maus - umrechnen, dann weiterreichen
	// ------------------------------------------------------------------

	private Click scaled(Click click) {
		if (scale == 1.0F) {
			return click;
		}
		return new Click(click.x() / scale, click.y() / scale, click.buttonInfo());
	}

	@Override
	public final boolean mouseClicked(Click click, boolean doubled) {
		if (closing()) {
			return true;
		}
		return scaledMouseClicked(scaled(click), doubled);
	}

	@Override
	public final boolean mouseReleased(Click click) {
		return scaledMouseReleased(scaled(click));
	}

	@Override
	public final boolean mouseDragged(Click click, double dx, double dy) {
		return scaledMouseDragged(scaled(click), dx / scale, dy / scale);
	}

	@Override
	public final boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
		return scaledMouseScrolled(mouseX / scale, mouseY / scale, horizontal, vertical);
	}

	@Override
	public final void mouseMoved(double mouseX, double mouseY) {
		scaledMouseMoved(mouseX / scale, mouseY / scale);
	}

	protected boolean scaledMouseClicked(Click click, boolean doubled) {
		return super.mouseClicked(click, doubled);
	}

	protected boolean scaledMouseReleased(Click click) {
		return super.mouseReleased(click);
	}

	protected boolean scaledMouseDragged(Click click, double dx, double dy) {
		return super.mouseDragged(click, dx, dy);
	}

	protected boolean scaledMouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
		return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
	}

	protected void scaledMouseMoved(double mouseX, double mouseY) {
		super.mouseMoved(mouseX, mouseY);
	}
}
