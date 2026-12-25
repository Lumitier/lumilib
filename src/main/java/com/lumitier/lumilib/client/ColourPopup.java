package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;
import com.lumitier.lumilib.api.SettingsPage;
import com.lumitier.lumilib.client.gpu.Sdf;
import com.lumitier.lumilib.client.gpu.SdfIcons;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Locale;

/**
 * Der Farbwaehler: oeffnet an einer Farbzeile und schwebt ueber der Seite.
 *
 * AUFBAU von oben nach unten:
 *
 *     Name der Einstellung
 *     Farbrad: Winkel = Farbton, Abstand zur Mitte = Saettigung
 *     Helligkeit, darunter ggf. Deckkraft
 *     Alt|Neu   HEX   Pipette
 *     Vorschlaege, darunter die zuletzt benutzten
 *     Abbrechen  Uebernehmen
 *
 * Bewusst ohne R/G/B-Felder: Vier Tippfelder uebereinander haben den
 * Waehler vollgestopft, und wer Zahlen hat, hat fast immer einen Hexwert.
 *
 * VERHALTEN: Jede Aenderung wirkt sofort (man sieht die Farbe gleich im
 * Menue). "Uebernehmen", Enter, ein Klick daneben oder Rollen behalten sie
 * und merken sie unten in der zweiten Reihe. "Abbrechen" und Escape setzen
 * auf den Wert beim Oeffnen zurueck.
 *
 * ER STEHT FEST. Frueher rollte er mit seiner Zeile mit und hing dann
 * mitten im Bild. Jetzt blendet er aus, sobald die Seite rollt.
 *
 * PIPETTE: Das Menue verschwindet fuer ein Bild, dieses Bild wird
 * festgehalten und gezeigt. Darueber laeuft eine Lupe mit der Maus mit.
 * Eingefroren, weil man sonst die Lupe selbst mit abgreifen wuerde - und
 * weil sich ein stehendes Bild leichter treffen laesst.
 */
final class ColourPopup {

	private ColourPopup() {}

	// ------------------------------------------------------------------
	// Masse (logische Pixel der Seite)
	// ------------------------------------------------------------------

	private static final int PAD = 17;
	private static final int IW = 218;
	static final int W = PAD * 2 + IW;
	private static final int TITLE_H = 12;
	private static final int WHEEL = 164;
	private static final int BAR_H = 10;
	private static final int CTRL_H = 28;
	private static final int CHIP_W = 44;
	private static final int SW = 18;
	private static final int COLS = 9;
	/** Rundung von Feldern und Knoepfen - wie im Rest von LumiLib. */
	private static final int R_CTRL = 8;
	private static final int R_SW = 6;
	private static final int FADE_MS = 120;

	/** Vorschlaege: LumiLib-Blau zuerst, dann einmal um den Farbkreis. */
	private static final int[] PRESETS = {
		0x2B4BFF, 0x0084E8, 0x7C4DFF, 0xE040FB, 0xFF4D6D,
		0xFF8A3D, 0xFFC53D, 0x3DD68C, 0x1FC8C8
	};

	// ------------------------------------------------------------------
	// Zustand
	// ------------------------------------------------------------------

	private static SettingsPage.Colour open;
	/** Name der Einstellung - bleibt fuers Ausblenden, wenn open schon weg ist. */
	private static String title = "";
	private static int original;
	private static boolean opaque;
	private static int px, py;
	private static long openedAt;
	private static long closedAt = -1L;
	private static boolean openedUp;
	/** Deckkraft des ganzen Waehlers, 0 bis 1 - nur beim Ein- und Ausblenden unter 1. */
	private static float shown = 1.0F;

	private static float hue, sat, val;
	private static int alpha;

	/** 1 Farbrad, 2 Helligkeit, 3 Deckkraft. */
	private static int dragPart;

	/** Wird gerade ein Hexwert getippt? */
	private static boolean typing;
	/** Alles markiert: Das naechste Zeichen ersetzt den ganzen Wert. */
	private static boolean marked;
	private static final StringBuilder edit = new StringBuilder();

	private static String tip;
	private static int tipX, tipY;

	static boolean isOpen() {
		return open != null;
	}

	// ------------------------------------------------------------------
	// Oeffnen, Schliessen
	// ------------------------------------------------------------------

	/**
	 * Oeffnen unter oder ueber der Zeile.
	 *
	 * minX/minY/maxX/maxY: der Bereich, in dem der Waehler ganz zu sehen sein
	 * muss (das LumiLib-Fenster), in denselben Koordinaten wie die Zeile.
	 */
	static void openAt(SettingsPage.Colour c, int rowRight, int rowBottom, int rowTop,
	                   int minX, int minY, int maxX, int maxY) {
		open = c;
		title = c.label().getString();
		dragPart = 0;
		typing = false;
		closedAt = -1L;
		original = c.getter().getAsInt();
		opaque = SettingsPage.Colour.isOpaque(c);
		alpha = opaque ? 0xFF : (original >>> 24) & 0xFF;
		setHsv(original);

		int h = height();
		px = Math.max(minX + 6, Math.min(maxX - W - 6, rowRight - W));
		int below = rowBottom + 4;
		int above = rowTop - h - 4;
		if (below + h <= maxY - 6) {
			py = below;
			openedUp = false;
		} else if (above >= minY + 6) {
			py = above;
			openedUp = true;
		} else {
			// Passt weder darueber noch darunter: so weit unten wie moeglich,
			// aber nie ueber den oberen Rand hinaus.
			py = Math.max(minY + 6, maxY - 6 - h);
			openedUp = true;
		}
		openedAt = Anim.now();
	}

	private static int anchorY;

	/** Lage der Liste beim Oeffnen merken. */
	static void anchor(int listY) {
		anchorY = listY;
	}

	/** Hat sich die Liste darunter bewegt (Rad, Balken, Tasten), geht er zu und behaelt die Farbe. */
	static void watch(int listY) {
		if (open != null && listY != anchorY) {
			commit();
		}
	}

	/** Klick daneben: behalten (wie Uebernehmen). */
	static void close() {
		commit();
	}

	/** Uebernehmen: behalten, merken, zu. */
	static void commit() {
		if (open == null) {
			return;
		}
		applyEdit();
		if ((current() & 0xFFFFFF) != (original & 0xFFFFFF)) {
			remember(current() & 0xFFFFFF);
		}
		LumiLib.save();
		shut();
	}

	/** Abbrechen: Wert beim Oeffnen wiederherstellen, zu. */
	static void cancel() {
		if (open == null) {
			return;
		}
		open.setter().accept(original);
		shut();
	}

	private static void shut() {
		open = null;
		dragPart = 0;
		typing = false;
		closedAt = Anim.now();
		stopPipette();
	}

	private static void remember(int rgb) {
		List<Integer> r = LumiLib.cfg.recentColours;
		r.removeIf(v -> (v & 0xFFFFFF) == rgb);
		r.add(0, rgb);
		while (r.size() > COLS) {
			r.remove(r.size() - 1);
		}
	}

	// ------------------------------------------------------------------
	// Lage der Teile - EINE Quelle fuer Zeichnen und Klicken
	// ------------------------------------------------------------------

	private static int wheelX() {
		return px + (W - WHEEL) / 2;
	}

	private static int wheelY() {
		return py + PAD + TITLE_H + 13;
	}

	private static int valY() {
		return wheelY() + WHEEL + 16;
	}

	private static int alphaY() {
		return valY() + BAR_H + 12;
	}

	private static int ctrlY() {
		return (opaque ? valY() : alphaY()) + BAR_H + 16;
	}

	private static int hexX() {
		return px + PAD + CHIP_W + 8;
	}

	private static int hexW() {
		return pipX() - 8 - hexX();
	}

	private static int pipX() {
		return px + PAD + IW - CTRL_H;
	}

	private static int presetsY() {
		return ctrlY() + CTRL_H + 15;
	}

	private static int recentY() {
		return presetsY() + SW + 8;
	}

	private static int buttonsY() {
		return recentY() + SW + 17;
	}

	private static int buttonW() {
		return (IW - 8) / 2;
	}

	private static int height() {
		return buttonsY() + CTRL_H + PAD - py;
	}

	/** Gleichmaessig ueber die ganze Breite verteilt. */
	private static int swatchX(int i) {
		return px + PAD + Math.round(i * (IW - SW) / (float) (COLS - 1));
	}

	/** Der Griff bleibt ganz auf der Leiste, statt an den Enden halb daneben zu haengen. */
	private static int barKnobX(float t) {
		return px + PAD + BAR_H / 2 + Math.round(t * (IW - BAR_H));
	}

	private static float barValue(double mx) {
		return clamp01((float) (mx - px - PAD - BAR_H / 2.0) / (IW - BAR_H));
	}

	// ------------------------------------------------------------------
	// Zeichnen
	// ------------------------------------------------------------------

	static void render(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
		boolean closing = open == null;
		if (closing) {
			if (closedAt < 0L) {
				return;
			}
			float out = Anim.progress(closedAt, FADE_MS);
			if (out >= 1.0F) {
				closedAt = -1L;
				return;
			}
			shown = 1.0F - out;
			mouseX = mouseY = Integer.MIN_VALUE / 2;
		} else {
			shown = Anim.easeOut(Anim.progress(openedAt, Anim.PAGE_MS));
		}
		// EIGENE EBENE: Sonst landen Schrift und Flaechen der Einstellungen
		// darunter (Minecraft zeichnet gleiche Arten gesammelt) mitten im
		// Waehler - Regler, Zahlen und Knoepfe schienen durch.
		ctx.createNewRootLayer();
		var pose = ctx.getMatrices();
		pose.pushMatrix();
		if (shown < 1.0F) {
			float k = 0.96F + 0.04F * shown;
			float ax = px + W;
			float ay = openedUp ? py + height() : py;
			pose.translate(ax, ay);
			pose.scale(k, k);
			pose.translate(-ax, -ay);
		}
		try {
			renderBody(ctx, tr, mouseX, mouseY);
		} finally {
			pose.popMatrix();
			shown = 1.0F;
		}
	}

	private static void renderBody(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
		int h = height();
		Surface.shadowPanel(ctx, px, py, W, h, Theme.SHADOW_SPREAD, Theme.SHADOW_OFFSET, fade(Theme.SHADOW));
		int line = pal(0xFF2A2F38);
		flat(ctx, px - 1, py - 1, W + 2, h + 2, 13, line);
		flat(ctx, px, py, W, h, 12, pal(0xFF181B21));

		int x = px + PAD;
		int text = pal(0xFFF1F3F7);
		int faint = pal(0xFF8C94A1);
		Ui.drawTop(ctx, tr, Ui.bold(Ui.fitBold(tr, title, IW)), x, py + PAD, Ui.TOP_BODY, fade(text));

		// Farbrad und Leisten
		ensureTextures();
		image(ctx, wheelTex, wheelX(), wheelY(), WHEEL, WHEEL, 0);
		// Feine Linie darum: Sonst verschwindet das weisse Ende auf hellem Grund.
		flat(ctx, x - 1, valY() - 1, IW + 2, BAR_H + 2, BAR_H / 2 + 1, line);
		image(ctx, valTex, x, valY(), IW, BAR_H, BAR_H / 2);
		if (!opaque) {
			flat(ctx, x - 1, alphaY() - 1, IW + 2, BAR_H + 2, BAR_H / 2 + 1, line);
			image(ctx, alphaTex, x, alphaY(), IW, BAR_H, BAR_H / 2);
		}
		drawKnobs(ctx);

		// Alt | Neu, HEX, Pipette
		int cy = ctrlY();
		drawChip(ctx, x, cy, line);
		if (Draw.inside(mouseX, mouseY, x, cy, CHIP_W, CTRL_H)) {
			boolean left = mouseX < x + CHIP_W / 2;
			tipAt(x + (left ? CHIP_W / 4 : CHIP_W * 3 / 4), cy + CTRL_H + 6,
				Text.translatable(left ? "lumilib.picker.before" : "lumilib.picker.after").getString());
		}
		drawHex(ctx, tr, mouseX, mouseY, text, faint, line);
		boolean overP = Draw.inside(mouseX, mouseY, pipX(), cy, CTRL_H, CTRL_H);
		control(ctx, pipX(), cy, CTRL_H, overP ? pal(0xFF3A414D) : line);
		SdfIcons.draw(ctx, "pipette", pipX() + (CTRL_H - 15) / 2.0F, cy + (CTRL_H - 15) / 2.0F, 15,
			fade(overP ? text : pal(0xFFB3B9C4)));
		if (overP) {
			tipAt(pipX() + CTRL_H / 2, cy + CTRL_H + 6, Text.translatable("lumilib.picker.pipette").getString());
		}

		// Vorschlaege und zuletzt benutzte, freie Plaetze als leise Felder
		List<Integer> rec = LumiLib.cfg.recentColours;
		for (int i = 0; i < COLS; i++) {
			drawSwatch(ctx, swatchX(i), presetsY(), PRESETS[i], mouseX, mouseY);
			if (i < rec.size()) {
				drawSwatch(ctx, swatchX(i), recentY(), rec.get(i), mouseX, mouseY);
			} else {
				flat(ctx, swatchX(i), recentY(), SW, SW, R_SW, line);
				flat(ctx, swatchX(i) + 1, recentY() + 1, SW - 2, SW - 2, R_SW - 1, pal(0xFF1C2027));
			}
		}

		// Knoepfe: zwei gleich breite, zusammen so breit wie alles darueber
		int by = buttonsY();
		int bw = buttonW();
		boolean overC = Draw.inside(mouseX, mouseY, x, by, bw, CTRL_H);
		boolean overA = Draw.inside(mouseX, mouseY, x + IW - bw, by, bw, CTRL_H);
		int acc = Theme.TOGGLE_ON;
		flat(ctx, x, by, bw, CTRL_H, R_CTRL, overC ? pal(0xFF2A303A) : pal(0xFF22262E));
		flat(ctx, x + IW - bw, by, bw, CTRL_H, R_CTRL, overA ? Anim.mix(acc, 0xFFFFFFFF, 0.12F) : acc);
		Text ct = Ui.text(Text.translatable("lumilib.picker.cancel").getString());
		Text at = Ui.bold(Text.translatable("lumilib.picker.apply").getString());
		Ui.drawTop(ctx, tr, ct, x + (bw - Ui.width(tr, ct.getString())) / 2,
			Ui.capTopIn(by, CTRL_H, Ui.TOP_BODY, false), Ui.TOP_BODY, fade(text));
		Ui.drawTop(ctx, tr, at, x + IW - bw + (bw - Ui.widthBold(tr, at.getString())) / 2,
			Ui.capTopIn(by, CTRL_H, Ui.TOP_BODY, true), Ui.TOP_BODY, fade(Theme.onAccent()));

		if (tip != null) {
			ctx.createNewRootLayer();
			int tw = Ui.width(tr, tip) + 16;
			int th = 22;
			int tx = Math.max(px + 4, Math.min(px + W - 4 - tw, tipX - tw / 2));
			flat(ctx, tx, tipY, tw, th, 6, pal(0xFF2A2F38));
			Ui.drawTop(ctx, tr, Ui.text(tip), tx + 8, Ui.capTopIn(tipY, th, Ui.TOP_BODY, false), Ui.TOP_BODY, fade(text));
			tip = null;
		}
	}

	private static void tipAt(int x, int y, String s) {
		tip = s;
		tipX = x;
		tipY = y;
	}

	/** Umrandetes Feld in Hoehe der Bedienzeile. */
	private static void control(DrawContext ctx, int x, int y, int w, int line) {
		flat(ctx, x, y, w, CTRL_H, R_CTRL, line);
		flat(ctx, x + 1, y + 1, w - 2, CTRL_H - 2, R_CTRL - 1, pal(0xFF1C2027));
	}

	private static void drawHex(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
	                            int text, int faint, int line) {
		int x = hexX();
		int y = ctrlY();
		int w = hexW();
		boolean over = Draw.inside(mouseX, mouseY, x, y, w, CTRL_H);
		control(ctx, x, y, w, typing ? Theme.TOGGLE_ON : (over ? pal(0xFF3A414D) : line));
		int top = Ui.capTopIn(y, CTRL_H, Ui.TOP_BODY, false);
		Ui.drawTop(ctx, tr, Ui.text("#"), x + 10, top, Ui.TOP_BODY, fade(faint));
		String v = typing ? edit.toString() : String.format(Locale.ROOT, "%06X", current() & 0xFFFFFF);
		int tx = x + 10 + Ui.width(tr, "#") + 4;
		int tw = Ui.width(tr, v);
		if (typing && marked && !v.isEmpty()) {
			flat(ctx, tx - 2, y + 6, tw + 4, CTRL_H - 12, 3, Anim.alpha(Theme.TOGGLE_ON, 0.45F));
		}
		Ui.drawTop(ctx, tr, Ui.text(v), tx, top, Ui.TOP_BODY, fade(text));
		if (typing && !marked && (System.currentTimeMillis() / 530L) % 2L == 0L) {
			ctx.fill(tx + tw + 1, y + 7, tx + tw + 2, y + CTRL_H - 7, text);
		}
	}

	private static void drawSwatch(DrawContext ctx, int x, int y, int rgb, int mouseX, int mouseY) {
		boolean over = Draw.inside(mouseX, mouseY, x, y, SW, SW);
		boolean sel = (current() & 0xFFFFFF) == (rgb & 0xFFFFFF);
		if (sel || over) {
			flat(ctx, x - 3, y - 3, SW + 6, SW + 6, R_SW + 3, sel ? pal(0xFFF1F3F7) : pal(0xFF5F6673));
			flat(ctx, x - 2, y - 2, SW + 4, SW + 4, R_SW + 2, pal(0xFF181B21));
		}
		flat(ctx, x, y, SW, SW, R_SW, 0xFF000000 | rgb);
	}

	/** Alt | Neu in einem runden Feld, mit gerader Kante in der Mitte. */
	private static void drawChip(DrawContext ctx, int x, int y, int line) {
		int half = CHIP_W / 2;
		int a = 0xFF000000 | original;
		flat(ctx, x, y, CHIP_W, CTRL_H, R_CTRL, Theme.isDark() ? line : 0xFFB9C0CB);
		flat(ctx, x + 1, y + 1, CHIP_W - 2, CTRL_H - 2, R_CTRL - 1, 0xFF000000 | current());
		flat(ctx, x + 1, y + 1, half - 1, CTRL_H - 2, R_CTRL - 1, a);
		flat(ctx, x + half - R_CTRL, y + 1, R_CTRL, CTRL_H - 2, 0, a);
	}

	/**
	 * Die Griffe kommen auf eine EIGENE EBENE nach den Bildern: Minecraft
	 * sortiert Flaechen innerhalb einer Ebene nach Art, ein Griff koennte
	 * sonst unter dem Farbrad landen.
	 */
	private static void drawKnobs(DrawContext ctx) {
		ctx.createNewRootLayer();
		double a = Math.toRadians(hue);
		float r = sat * (WHEEL / 2.0F - 1.0F);
		knob(ctx, wheelX() + Math.round(WHEEL / 2.0F + (float) Math.cos(a) * r),
			wheelY() + Math.round(WHEEL / 2.0F - (float) Math.sin(a) * r), hsvToRgb(hue, sat, 1.0F));
		knob(ctx, barKnobX(val), valY() + BAR_H / 2, current());
		if (!opaque) {
			knob(ctx, barKnobX(alpha / 255.0F), alphaY() + BAR_H / 2, current());
		}
		if (dragPart == 2 || dragPart == 3) {
			float t = dragPart == 2 ? val : alpha / 255.0F;
			tipAt(barKnobX(t), (dragPart == 2 ? valY() : alphaY()) - 30, Math.round(t * 100) + " %");
		}
	}

	/** Runder Griff: weisser Ring mit Schatten, innen die Farbe. */
	private static void knob(DrawContext ctx, int cx, int cy, int rgb) {
		disc(ctx, cx - 8, cy - 7, 16, 0x48000000);
		disc(ctx, cx - 7, cy - 7, 14, 0xFFFFFFFF);
		disc(ctx, cx - 5, cy - 5, 10, 0xFF000000 | rgb);
	}

	/** Kreis aus einem kleinen Bild: So klein sahen gerundete Rechtecke leicht eckig aus. */
	private static void disc(DrawContext ctx, int x, int y, int d, int argb) {
		if (!Sdf.roundedTexture(ctx, discTex, x, y, d, d, 0, fade(argb))) {
			flat(ctx, x, y, d, d, d / 2, argb);
		}
	}

	// ------------------------------------------------------------------
	// Farbrad und Leisten als kleine Bilder
	// ------------------------------------------------------------------
	//
	// Das Rad ist groesser gerechnet, als es gezeichnet wird, mit weicher
	// Kante im Alphakanal - so bleibt es auch auf 4K rund. Die Farbe laeuft
	// ausserhalb der Kante weiter, sonst zoege der weiche Filter dort einen
	// dunklen Saum hinein.

	private static final int WHEEL_N = 512;
	private static final int BAR_N = 256;
	private static final int DISC_N = 48;
	private static Identifier discTex;
	private static Identifier wheelTex;
	private static Identifier valTex;
	private static Identifier alphaTex;
	private static NativeImageBackedTexture valImg;
	private static NativeImageBackedTexture alphaImg;
	private static int valRgb = -1;
	private static int alphaRgb = -1;

	private static Identifier tex(String name, NativeImageBackedTexture t) {
		Identifier id = Identifier.of(LumiLib.MOD_ID, "picker/" + name);
		MinecraftClient.getInstance().getTextureManager().registerTexture(id, t);
		return id;
	}

	private static void ensureTextures() {
		if (wheelTex == null) {
			NativeImageBackedTexture wheel =
				new NativeImageBackedTexture(() -> "lumilib/picker/wheel", WHEEL_N, WHEEL_N, false);
			NativeImage img = wheel.getImage();
			float mid = WHEEL_N / 2.0F;
			float edge = mid - 2.0F;
			// Kante so weich wie ein gezeichneter Pixel, nicht wie einer im Bild.
			float soft = 2.0F;
			for (int yy = 0; yy < WHEEL_N; yy++) {
				for (int xx = 0; xx < WHEEL_N; xx++) {
					float u = xx + 0.5F - mid;
					float v = yy + 0.5F - mid;
					float d = (float) Math.sqrt(u * u + v * v);
					int a = Math.round(clamp01((edge - d) / soft + 0.5F) * 255.0F);
					img.setColorArgb(xx, yy, (a << 24) | hsvToRgb(angle(u, v), Math.min(1.0F, d / edge), 1.0F));
				}
			}
			wheel.upload();
			wheelTex = tex("wheel", wheel);
			NativeImageBackedTexture disc =
				new NativeImageBackedTexture(() -> "lumilib/picker/disc", DISC_N, DISC_N, false);
			for (int yy = 0; yy < DISC_N; yy++) {
				for (int xx = 0; xx < DISC_N; xx++) {
					float d = (float) Math.hypot(xx + 0.5F - DISC_N / 2.0F, yy + 0.5F - DISC_N / 2.0F);
					int a = Math.round(clamp01((DISC_N / 2.0F - 1.0F - d) / 2.0F + 0.5F) * 255.0F);
					disc.getImage().setColorArgb(xx, yy, (a << 24) | 0xFFFFFF);
				}
			}
			disc.upload();
			discTex = tex("disc", disc);
			valImg = new NativeImageBackedTexture(() -> "lumilib/picker/value", BAR_N, 2, false);
			valTex = tex("value", valImg);
			alphaImg = new NativeImageBackedTexture(() -> "lumilib/picker/alpha", IW, BAR_H, false);
			alphaTex = tex("alpha", alphaImg);
		}
		int full = hsvToRgb(hue, sat, 1.0F);
		if (valRgb != full) {
			valRgb = full;
			NativeImage img = valImg.getImage();
			for (int xx = 0; xx < BAR_N; xx++) {
				int c = 0xFF000000 | lerp(0, full, xx / (float) (BAR_N - 1));
				img.setColorArgb(xx, 0, c);
				img.setColorArgb(xx, 1, c);
			}
			valImg.upload();
		}
		int rgb = hsvToRgb(hue, sat, val);
		if (!opaque && alphaRgb != rgb) {
			alphaRgb = rgb;
			NativeImage img = alphaImg.getImage();
			for (int xx = 0; xx < IW; xx++) {
				float a = xx / (float) (IW - 1);
				for (int yy = 0; yy < BAR_H; yy++) {
					int under = ((xx / 5 + yy / 5) % 2 == 0) ? 0xFFFFFF : 0xD0D0D0;
					img.setColorArgb(xx, yy, 0xFF000000 | lerp(under, rgb, a));
				}
			}
			alphaImg.upload();
		}
	}

	/** Farbton zu einem Punkt neben der Mitte: rechts Rot, gegen den Uhrzeigersinn. */
	private static float angle(float dx, float dy) {
		float a = (float) Math.toDegrees(Math.atan2(-dy, dx));
		return a < 0.0F ? a + 360.0F : a;
	}

	/** Bild mit runden Ecken; ohne Shader eckig, aber sauber. */
	private static void image(DrawContext ctx, Identifier id, int x, int y, int w, int h, int r) {
		if (!Sdf.roundedTexture(ctx, id, x, y, w, h, r, fade(0xFFFFFFFF))) {
			ctx.drawTexture(net.minecraft.client.gl.RenderPipelines.GUI_TEXTURED, id, x, y, 0.0F, 0.0F,
				w, h, w, h, w, h, fade(0xFFFFFFFF));
		}
	}

	private static int pal(int dark) {
		return LumiHubScreen.pal(dark);
	}

	private static int fade(int argb) {
		return shown >= 1.0F ? argb : Anim.alpha(argb, shown);
	}

	/** Runde Flaeche mit glatter Kante; ohne Shader die alte Pixelform. */
	private static void flat(DrawContext ctx, int x, int y, int w, int h, int r, int argb) {
		int c = fade(argb);
		if (!Sdf.roundedRect(ctx, Sdf.Style.FLAT, x, y, w, h, r, c)) {
			Draw.roundedRect(ctx, x, y, w, h, r, c);
		}
	}

	/**
	 * Ein Farbfeld mit feiner Linie. Durchsichtige Farben: links die Farbe
	 * voll, rechts ueber einem feinen, hellen Karo - so sieht man Farbe UND
	 * Deckkraft, ohne dass das ganze Feld grob kariert wirkt.
	 */
	static void colourChip(DrawContext ctx, int x, int y, int w, int h, int argb, int line) {
		int r = Math.min(6, h / 3);
		flat(ctx, x - 1, y - 1, w + 2, h + 2, r + 1, line);
		if ((argb >>> 24) == 0xFF) {
			flat(ctx, x, y, w, h, r, argb);
			return;
		}
		flat(ctx, x, y, w, h, r, 0xFFFFFFFF);
		int half = w / 2;
		int in = r / 2 + 1;
		fineChecker(ctx, x + half, y + in, w - half - in, h - in * 2);
		flat(ctx, x, y, w, h, r, argb);
		// Linke Haelfte voll deckend, mit gerader Kante zur Mitte.
		int solid = 0xFF000000 | argb;
		flat(ctx, x, y, half, h, r, solid);
		flat(ctx, x + half - r, y, r, h, 0, solid);
	}

	/** Feines, kontrastarmes Karo (3 px) fuer Deckkraft. */
	private static void fineChecker(DrawContext ctx, int x, int y, int w, int h) {
		for (int row = 0; row * 3 < h; row++) {
			for (int col = 0; col * 3 < w; col++) {
				if ((row + col) % 2 == 1) {
					int cx = x + col * 3;
					int cy = y + row * 3;
					// Als Flaeche derselben Art wie das Feld darueber - so bleibt
					// die Reihenfolge sicher (gleiche Arten werden gesammelt).
					flat(ctx, cx, cy, Math.min(3, x + w - cx), Math.min(3, y + h - cy), 0, 0xFFD9D9D9);
				}
			}
		}
	}

	// ------------------------------------------------------------------
	// Pipette
	// ------------------------------------------------------------------

	/** 0 aus, 1 ein Bild ohne Menue abwarten, 2 Aufnahme laeuft, 3 Bild steht. */
	private static int pip;
	private static long pipAt;
	private static NativeImageBackedTexture shotImg;
	private static Identifier shotTex;

	/** So viele Bildschirmpixel zeigt die Lupe je Seite; ungerade, damit es eine Mitte gibt. */
	private static final int LENS_PX = 13;
	private static final int LENS_CELL = 14;
	private static final int LENS_N = LENS_PX * LENS_CELL;
	private static NativeImageBackedTexture lensImg;
	private static Identifier lensTex;
	private static int lensX = -1, lensY = -1;

	static boolean pipette() {
		return pip != 0;
	}

	private static void startPipette() {
		typing = false;
		dragPart = 0;
		pip = 1;
		pipAt = Anim.now();
	}

	static void stopPipette() {
		pip = 0;
		lensX = lensY = -1;
		if (shotImg != null) {
			MinecraftClient.getInstance().getTextureManager().destroyTexture(shotTex);
			shotImg = null;
		}
	}

	/**
	 * Statt des Menues gezeichnet, solange die Pipette laeuft. w/h ist die
	 * Flaeche des Bildschirms in den Koordinaten von ctx, k der Massstab des
	 * Menues.
	 */
	static void renderPipette(LumiHubScreen hub, DrawContext ctx, TextRenderer tr, int w, int h, int mouseX, int mouseY, float k) {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (pip == 1) {
			// Dieses Bild bleibt leer. Die Aufgabe laeuft vor dem naechsten,
			// dann steht genau dieses im Bildpuffer - samt Schnellleiste.
			pip = 2;
			mc.send(() -> {
				if (pip != 2) {
					return;
				}
				try {
					net.minecraft.client.util.ScreenshotRecorder.takeScreenshot(mc.getFramebuffer(), img -> {
						if (pip != 2) {
							img.close();
							return;
						}
						shotImg = new NativeImageBackedTexture(() -> "lumilib/picker/shot", img);
						shotTex = tex("shot", shotImg);
						pip = 3;
					});
				} catch (RuntimeException e) {
					stopPipette();
				}
			});
			return;
		}
		if (pip == 2) {
			// Kommt gar nichts zurueck, nicht in einem leeren Bild haengen bleiben.
			if (Anim.now() - pipAt > 2000L) {
				stopPipette();
			}
			return;
		}
		if (pip != 3 || shotImg == null) {
			return;
		}
		ctx.drawTexture(net.minecraft.client.gl.RenderPipelines.GUI_TEXTURED, shotTex, 0, 0, 0.0F, 0.0F,
			w, h, w, h, w, h);
		ctx.createNewRootLayer();

		int sx = shotX(mouseX, w);
		int sy = shotY(mouseY, h);
		drawLens(sx, sy);
		int rgb = shotImg.getImage().getColorArgb(sx, sy) & 0xFFFFFF;
		int d = Math.round(130 * k);
		int gap = Math.round(16 * k);
		int lh = Math.round(28 * k);
		int all = d + Math.round(8 * k) + lh;
		// Rechts oben neben der Maus; am Rand auf die andere Seite.
		int lx = mouseX + gap + d > w - 4 ? mouseX - gap - d : mouseX + gap;
		int ly = mouseY - gap - all < 4 ? mouseY + gap : mouseY - gap - all;
		Sdf.roundedTexture(ctx, lensTex, lx, ly, d, d, 0, 0xFFFFFFFF);

		String hex = "#" + String.format(Locale.ROOT, "%06X", rgb);
		label(hub, ctx, tr, lx + d / 2, ly + d + Math.round(8 * k), lh, hex, rgb, k);
		// Oben, damit die Schnellleiste frei bleibt; ist die Maus dort, weicht der Hinweis aus.
		int hh = Math.round(34 * k);
		label(hub, ctx, tr, w / 2, mouseY < h / 4 ? h * 3 / 4 : Math.round(24 * k), hh,
			Text.translatable("lumilib.picker.pipette.hint").getString(), -1, k);
	}

	/** Dunkles Schild um die Mitte cx, wahlweise mit Farbpunkt davor. */
	private static void label(LumiHubScreen hub, DrawContext ctx, TextRenderer tr, int cx, int y, int h, String s, int rgb, float k) {
		float px = 13.5F * k;
		int pad = Math.round(12 * k);
		int dot = rgb < 0 ? 0 : Math.round(12 * k);
		int gap = rgb < 0 ? 0 : Math.round(7 * k);
		int tw = Ui.width(tr, s, px, false);
		int w = pad * 2 + dot + gap + tw;
		int x = cx - w / 2;
		flat(ctx, x - 1, y - 1, w + 2, h + 2, Math.min(31, h / 2 + 1), pal(0xFF2A2F38));
		flat(ctx, x, y, w, h, Math.min(31, h / 2), pal(0xFF181B21));
		if (dot > 0) {
			flat(ctx, x + pad, y + (h - dot) / 2, dot, dot, dot / 2, 0xFF000000 | rgb);
		}
		hub.label(ctx, s, x + pad + dot + gap, y + h / 2.0F, px, pal(0xFFF1F3F7));
	}

	private static int shotX(double mx, int w) {
		int n = shotImg.getImage().getWidth();
		return Math.max(0, Math.min(n - 1, (int) ((mx + 0.5) * n / w)));
	}

	private static int shotY(double my, int h) {
		int n = shotImg.getImage().getHeight();
		return Math.max(0, Math.min(n - 1, (int) ((my + 0.5) * n / h)));
	}

	/** Lupe neu rechnen: runder Ausschnitt, der getroffene Pixel umrandet. */
	private static void drawLens(int sx, int sy) {
		if (lensImg == null) {
			lensImg = new NativeImageBackedTexture(() -> "lumilib/picker/lens", LENS_N, LENS_N, false);
			lensTex = tex("lens", lensImg);
		} else if (lensX == sx && lensY == sy) {
			return;
		}
		lensX = sx;
		lensY = sy;
		NativeImage src = shotImg.getImage();
		NativeImage out = lensImg.getImage();
		int half = LENS_PX / 2;
		float mid = LENS_N / 2.0F;
		for (int yy = 0; yy < LENS_N; yy++) {
			for (int xx = 0; xx < LENS_N; xx++) {
				int gx = xx / LENS_CELL - half;
				int gy = yy / LENS_CELL - half;
				int ax = sx + gx;
				int ay = sy + gy;
				int c = ax < 0 || ay < 0 || ax >= src.getWidth() || ay >= src.getHeight()
					? 0x101216 : src.getColorArgb(ax, ay) & 0xFFFFFF;
				int ix = xx % LENS_CELL;
				int iy = yy % LENS_CELL;
				if (gx == 0 && gy == 0) {
					int b = Math.min(Math.min(ix, iy), LENS_CELL - 1 - Math.max(ix, iy));
					c = b < 2 ? 0xFFFFFF : b < 3 ? 0x000000 : c;
				}
				float d = (float) Math.hypot(xx + 0.5F - mid, yy + 0.5F - mid);
				// Weisser Ring, aussen eine duenne dunkle Linie: sichtbar auf hell und dunkel.
				c = lerp(c, 0xFFFFFF, clamp01(d - (mid - 9.0F)));
				c = lerp(c, 0x20242B, clamp01(d - (mid - 4.0F)));
				int a = Math.round(clamp01(mid - 1.0F - d) * 255.0F);
				out.setColorArgb(xx, yy, (a << 24) | c);
			}
		}
		lensImg.upload();
	}

	/** Klick, waehrend die Pipette laeuft. Linke Taste nimmt die Farbe, jede andere bricht ab. */
	static void pipetteClick(double mx, double my, int w, int h, int button) {
		if (pip == 3 && shotImg != null && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
			pick(shotImg.getImage().getColorArgb(shotX(Math.floor(mx), w), shotY(Math.floor(my), h)));
		}
		stopPipette();
	}

	// ------------------------------------------------------------------
	// Maus
	// ------------------------------------------------------------------

	static boolean click(double mx, double my) {
		if (open == null) {
			return false;
		}
		int x = px + PAD;
		float dx = (float) (mx - wheelX()) - WHEEL / 2.0F;
		float dy = (float) (my - wheelY()) - WHEEL / 2.0F;
		if (dx * dx + dy * dy <= (WHEEL / 2.0F + 5) * (WHEEL / 2.0F + 5)) {
			// Bei Schwarz aendert das Rad nichts Sichtbares - dann gleich hell machen.
			if (val < 0.02F) {
				val = 1.0F;
			}
			return startDrag(1, mx, my);
		}
		if (Draw.inside(mx, my, x - 6, valY() - 5, IW + 12, BAR_H + 10)) {
			return startDrag(2, mx, my);
		}
		if (!opaque && Draw.inside(mx, my, x - 6, alphaY() - 5, IW + 12, BAR_H + 10)) {
			return startDrag(3, mx, my);
		}
		int cy = ctrlY();
		if (Draw.inside(mx, my, hexX(), cy, hexW(), CTRL_H)) {
			if (typing) {
				marked = false;
			} else {
				startTyping();
			}
			return true;
		}
		endTyping();
		if (Draw.inside(mx, my, pipX(), cy, CTRL_H, CTRL_H)) {
			startPipette();
			return true;
		}
		// Alte Haelfte: zurueck auf den alten Wert.
		if (Draw.inside(mx, my, x, cy, CHIP_W / 2, CTRL_H)) {
			if (!opaque) {
				alpha = (original >>> 24) & 0xFF;
			}
			pick(original);
			return true;
		}
		List<Integer> rec = LumiLib.cfg.recentColours;
		for (int i = 0; i < COLS; i++) {
			if (Draw.inside(mx, my, swatchX(i), presetsY(), SW, SW)) {
				pick(PRESETS[i]);
				return true;
			}
			if (i < rec.size() && Draw.inside(mx, my, swatchX(i), recentY(), SW, SW)) {
				pick(rec.get(i));
				return true;
			}
		}
		if (Draw.inside(mx, my, x, buttonsY(), buttonW(), CTRL_H)) {
			cancel();
			return true;
		}
		if (Draw.inside(mx, my, x + IW - buttonW(), buttonsY(), buttonW(), CTRL_H)) {
			commit();
			return true;
		}
		// Sonst im Fenster: schlucken, nichts tun.
		return Draw.inside(mx, my, px, py, W, height());
	}

	private static void pick(int rgb) {
		typing = false;
		setHsv(0xFF000000 | rgb);
		push();
	}

	private static boolean startDrag(int part, double mx, double my) {
		endTyping();
		dragPart = part;
		drag(mx, my);
		return true;
	}

	static boolean dragging() {
		return dragPart != 0;
	}

	static void drag(double mx, double my) {
		if (open == null || dragPart == 0) {
			return;
		}
		if (dragPart == 1) {
			float dx = (float) (mx - wheelX()) - WHEEL / 2.0F;
			float dy = (float) (my - wheelY()) - WHEEL / 2.0F;
			sat = clamp01((float) Math.sqrt(dx * dx + dy * dy) / (WHEEL / 2.0F - 1.0F));
			if (sat > 0.0F) {
				hue = angle(dx, dy);
			}
		} else if (dragPart == 2) {
			val = barValue(mx);
		} else {
			alpha = Math.round(barValue(mx) * 255.0F);
		}
		push();
	}

	static void endDrag() {
		dragPart = 0;
	}

	// ------------------------------------------------------------------
	// Tastatur: HEX eintippen, kopieren, einfuegen
	// ------------------------------------------------------------------

	private static void startTyping() {
		typing = true;
		marked = true;
		edit.setLength(0);
		edit.append(String.format(Locale.ROOT, "%06X", current() & 0xFFFFFF));
	}

	private static void endTyping() {
		applyEdit();
		typing = false;
	}

	/** Gueltige Eingabe uebernehmen (6 Stellen, oder 3 wie in CSS), ungueltige ignorieren. */
	private static void applyEdit() {
		if (!typing) {
			return;
		}
		String s = edit.toString();
		if (s.length() == 3) {
			s = "" + s.charAt(0) + s.charAt(0) + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2);
		}
		if (s.length() == 6) {
			int rgb = Integer.parseInt(s, 16);
			if (rgb != (current() & 0xFFFFFF)) {
				setHsv(0xFF000000 | rgb);
				push();
			}
		}
	}

	/** Nur Hexziffern; ein # vorne (etwa aus der Zwischenablage) faellt weg. */
	private static void insert(String s) {
		if (marked) {
			edit.setLength(0);
			marked = false;
		}
		for (char c : s.toCharArray()) {
			if (c < 128 && Character.digit(c, 16) >= 0 && edit.length() < 6) {
				edit.append(Character.toUpperCase(c));
			}
		}
		// Sobald es ein vollstaendiger Wert ist, gleich anzeigen.
		if (edit.length() == 6) {
			applyEdit();
		}
	}

	static boolean charTyped(CharInput input) {
		if (open == null || !typing || !input.isValidChar()) {
			return false;
		}
		String s = input.asString();
		if (s != null && !s.isEmpty() && s.charAt(0) < 128 && Character.digit(s.charAt(0), 16) >= 0) {
			insert(s);
		}
		return true;
	}

	/** true = verbraucht. Escape bricht ab, Enter uebernimmt. */
	static boolean keyPressed(KeyInput input) {
		if (open == null) {
			return false;
		}
		int key = input.getKeycode();
		if (pip != 0) {
			if (key == GLFW.GLFW_KEY_ESCAPE) {
				stopPipette();
			}
			return true;
		}
		if (key == GLFW.GLFW_KEY_ESCAPE) {
			cancel();
			return true;
		}
		if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
			commit();
			return true;
		}
		var keyboard = MinecraftClient.getInstance().keyboard;
		// Kopieren und Einfuegen gehen auch, ohne vorher ins Feld zu klicken.
		if (input.isCopy()) {
			keyboard.setClipboard("#" + String.format(Locale.ROOT, "%06X", current() & 0xFFFFFF));
			return true;
		}
		if (input.isPaste()) {
			String clip = keyboard.getClipboard();
			String hex = clip == null ? "" : clip.trim().replaceFirst("^(#|0[xX])", "");
			if (hex.matches("[0-9a-fA-F]{3}|[0-9a-fA-F]{6}")) {
				startTyping();
				insert(hex);
				applyEdit();
			}
			return true;
		}
		if (!typing) {
			return false;
		}
		if (input.isSelectAll()) {
			marked = true;
		} else if (key == GLFW.GLFW_KEY_BACKSPACE || key == GLFW.GLFW_KEY_DELETE) {
			if (marked) {
				edit.setLength(0);
				marked = false;
			} else if (!edit.isEmpty() && key == GLFW.GLFW_KEY_BACKSPACE) {
				edit.setLength(edit.length() - 1);
			}
		} else if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT || key == GLFW.GLFW_KEY_END) {
			marked = false;
		}
		return true;
	}

	// ------------------------------------------------------------------
	// Farbrechnung
	// ------------------------------------------------------------------

	private static void setHsv(int argb) {
		float[] hsv = toHsv(argb);
		// Schwarz hat weder Farbton noch Saettigung, Grau keinen Farbton -
		// die alten behalten, sonst springt der Griff im Rad weg.
		if (hsv[1] > 0.0F) {
			hue = hsv[0];
		}
		if (hsv[2] > 0.0F) {
			sat = hsv[1];
		}
		val = hsv[2];
	}

	private static int current() {
		return (alpha << 24) | hsvToRgb(hue, sat, val);
	}

	private static void push() {
		open.setter().accept(current());
	}

	private static float clamp01(float f) {
		return Math.max(0.0F, Math.min(1.0F, f));
	}

	private static int lerp(int a, int b, float t) {
		int r = Math.round(((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * t);
		int g = Math.round(((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * t);
		int bl = Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * t);
		return (r << 16) | (g << 8) | bl;
	}

	private static float[] toHsv(int argb) {
		float r = ((argb >> 16) & 0xFF) / 255.0F;
		float g = ((argb >> 8) & 0xFF) / 255.0F;
		float b = (argb & 0xFF) / 255.0F;
		float max = Math.max(r, Math.max(g, b));
		float min = Math.min(r, Math.min(g, b));
		float d = max - min;
		float h = 0.0F;
		if (d > 0.0F) {
			if (max == r) {
				h = 60.0F * (((g - b) / d) % 6.0F);
			} else if (max == g) {
				h = 60.0F * ((b - r) / d + 2.0F);
			} else {
				h = 60.0F * ((r - g) / d + 4.0F);
			}
		}
		if (h < 0.0F) {
			h += 360.0F;
		}
		return new float[] { h, max == 0.0F ? 0.0F : d / max, max };
	}

	private static int hsvToRgb(float h, float s, float v) {
		float c = v * s;
		float x = c * (1.0F - Math.abs((h / 60.0F) % 2.0F - 1.0F));
		float m = v - c;
		float r;
		float g;
		float b;
		int seg = (int) Math.floor(h / 60.0F) % 6;
		switch (seg < 0 ? seg + 6 : seg) {
			case 0 -> { r = c; g = x; b = 0.0F; }
			case 1 -> { r = x; g = c; b = 0.0F; }
			case 2 -> { r = 0.0F; g = c; b = x; }
			case 3 -> { r = 0.0F; g = x; b = c; }
			case 4 -> { r = x; g = 0.0F; b = c; }
			default -> { r = c; g = 0.0F; b = x; }
		}
		return (Math.round((r + m) * 255.0F) << 16)
			| (Math.round((g + m) * 255.0F) << 8)
			| Math.round((b + m) * 255.0F);
	}
}
