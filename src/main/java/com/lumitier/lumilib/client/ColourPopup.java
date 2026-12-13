package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;
import com.lumitier.lumilib.api.SettingsPage;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;

import java.util.List;
import java.util.Locale;

/**
 * Der Farbwaehler: haengt an einer Farbzeile und schwebt ueber der Seite.
 *
 * AUFBAU von oben nach unten:
 *
 *     Name der Einstellung
 *     Feld Saettigung (waagrecht) x Helligkeit (senkrecht)
 *     Farbton-Leiste, darunter ggf. Deckkraft
 *     Vorher/Nachher | HEX | R | G | B   (alle Felder tippbar)
 *     Vorschlaege
 *     Zuletzt benutzt (nur wenn es welche gibt)
 *     Abbrechen  Uebernehmen
 *
 * VERHALTEN: Jede Aenderung wirkt sofort (man sieht die Farbe gleich im
 * Menue). "Uebernehmen", Enter oder ein Klick daneben behalten sie und
 * merken sie unter "Zuletzt benutzt". "Abbrechen" und Escape setzen auf
 * den Wert beim Oeffnen zurueck.
 *
 * GEZEICHNET NUR MIT MINECRAFTS EIGENEN FLAECHEN (Draw.*), nicht mit dem
 * Abstandsfeld-Shader: Die Glasflaeche des Waehlers kommt beim Zeichnen
 * nach den Shader-Flaechen der Seite an die Reihe - alles, was darauf
 * liegen soll, muss deshalb denselben Weg nehmen wie sie.
 */
final class ColourPopup {

	private ColourPopup() {}

	// ------------------------------------------------------------------
	// Masse (logische Pixel der Seite)
	// ------------------------------------------------------------------

	private static final int PAD = 14;
	private static final int IW = 236;
	static final int W = PAD * 2 + IW;
	private static final int TITLE_H = 12;
	private static final int AREA_H = 128;
	private static final int BAR_H = 10;
	private static final int FIELD_H = 26;
	private static final int LABEL_H = 7;
	private static final int SW = 18;
	private static final int BTN_H = 26;
	/** Rundung von Feldern und Knoepfen - wie im Rest von LumiLib. */
	private static final int R_CTRL = 8;

	/** Vorschlaege: LumiLib-Blau zuerst, dann einmal um den Farbkreis, zuletzt Grau. */
	private static final int[] PRESETS = {
		0x2B4BFF, 0x0084E8, 0x7C4DFF, 0xE040FB, 0xFF4D6D,
		0xFF8A3D, 0xFFC53D, 0x3DD68C, 0x1FC8C8, 0x9AA3B5
	};

	// ------------------------------------------------------------------
	// Zustand
	// ------------------------------------------------------------------

	private static SettingsPage.Colour open;
	private static int original;
	private static boolean opaque;
	private static int px, py, H;
	private static long openedAt;
	private static boolean openedUp;

	private static float hue, sat, val;
	private static int alpha;

	/** 1 Feld, 2 Farbton, 3 Deckkraft. */
	private static int dragPart;

	/** Tippfeld: -1 keins, 0 HEX, 1 R, 2 G, 3 B. */
	private static int focus = -1;
	private static final StringBuilder edit = new StringBuilder();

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
	 * Frueher wurde nur gegen 4 und die Bildschirmbreite begrenzt - in der
	 * vergroesserten Seite liegt 4 aber weit ueber dem oberen Bildschirmrand,
	 * und der Waehler ragte oben aus dem Bild.
	 */
	static void openAt(SettingsPage.Colour c, int rowRight, int rowBottom, int rowTop,
	                   int minX, int minY, int maxX, int maxY) {
		open = c;
		dragPart = 0;
		focus = -1;
		original = c.getter().getAsInt();
		opaque = SettingsPage.Colour.isOpaque(c);
		alpha = opaque ? 0xFF : (original >>> 24) & 0xFF;
		setHsv(original);

		ColourPopup.rowTop = rowTop;
		ColourPopup.rowBottom = rowBottom;
		px = Math.max(minX + 6, Math.min(maxX - W - 6, rowRight - W));
		// Hoehe haengt an py (alles relativ dazu), also einmal bei 0 messen.
		py = 0;
		H = height();
		int below = rowBottom + 4;
		int above = rowTop - H - 4;
		if (below + H <= maxY - 6) {
			py = below;
			openedUp = false;
		} else if (above >= minY + 6) {
			py = above;
			openedUp = true;
		} else {
			// Passt weder darueber noch darunter: so weit unten wie moeglich,
			// aber nie ueber den oberen Rand hinaus.
			py = Math.max(minY + 6, maxY - 6 - H);
			openedUp = true;
		}
		H = height();
		openedAt = Anim.now();
	}

	private static int anchorY;

	/** Lage der Liste beim Oeffnen merken - davon aus rollt der Waehler mit. */
	static void anchor(int listY) {
		anchorY = listY;
	}

	private static int rowTop, rowBottom;

	/**
	 * Mitrollen: Hat sich die Liste seit dem Oeffnen verschoben, wandert der
	 * Waehler um genau so viel mit. Rollt seine Zeile aus dem sichtbaren
	 * Bereich, geht er zu (und behaelt die Farbe, wie ein Klick daneben).
	 */
	static void follow(int listY, int viewTop, int viewBottom) {
		if (open == null) {
			return;
		}
		int d = listY - anchorY;
		if (d == 0) {
			return;
		}
		anchorY = listY;
		py += d;
		rowTop += d;
		rowBottom += d;
		if (rowBottom < viewTop || rowTop > viewBottom) {
			commit();
		}
	}

	/** Klick daneben: behalten (wie Uebernehmen). */
	static void close() {
		if (open != null) {
			commit();
		}
	}

	/** Uebernehmen: behalten, unter "Zuletzt" merken, zu. */
	static void commit() {
		if (open == null) {
			return;
		}
		applyEdit();
		remember(current() & 0xFFFFFF);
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
		focus = -1;
	}

	private static void remember(int rgb) {
		List<Integer> r = LumiLib.cfg.recentColours;
		r.removeIf(v -> (v & 0xFFFFFF) == rgb);
		r.add(0, rgb);
		while (r.size() > 10) {
			r.remove(r.size() - 1);
		}
	}

	// ------------------------------------------------------------------
	// Lage der Teile - EINE Quelle fuer Zeichnen und Klicken
	// ------------------------------------------------------------------

	private static int areaY() {
		return py + PAD + TITLE_H + 10;
	}

	private static int hueY() {
		return areaY() + AREA_H + 12;
	}

	private static int alphaY() {
		return hueY() + BAR_H + 10;
	}

	private static int fieldsY() {
		return (opaque ? hueY() + BAR_H : alphaY() + BAR_H) + 14;
	}

	/** Zweite Zeile: R, G, B. */
	private static int rgbY() {
		return fieldsY() + FIELD_H + 6;
	}

	private static int fieldY(int i) {
		return i == 0 ? fieldsY() : rgbY();
	}

	private static int presetsY() {
		return rgbY() + FIELD_H + 14 + LABEL_H + 7;
	}

	private static boolean hasRecent() {
		return !LumiLib.cfg.recentColours.isEmpty();
	}

	private static int recentY() {
		return presetsY() + SW + 12 + LABEL_H + 7;
	}

	private static int buttonsY() {
		return (hasRecent() ? recentY() : presetsY()) + SW + 16;
	}

	private static int height() {
		return buttonsY() + BTN_H + PAD - py;
	}

	/**
	 * x und Breite der vier Tippfelder: HEX, R, G, B. Zusammen genau bis
	 * zum rechten Rand (frueher ragte B ein paar Pixel darueber hinaus).
	 */
	private static int[] fieldX(int i) {
		int x = px + PAD;
		if (i == 0) {
			// Oben: Vorschau, daneben HEX ueber den Rest der Breite.
			int hx = x + CHIP_W + 6;
			return new int[] { hx, IW - CHIP_W - 6 };
		}
		// Darunter: R, G, B gleich breit, zusammen genau so breit wie das Feld.
		int gap = 6;
		int w = (IW - 2 * gap) / 3;
		int fx = x + (i - 1) * (w + gap);
		return new int[] { fx, i == 3 ? x + IW - fx : w };
	}

	/** Gleichmaessig ueber die ganze Breite verteilt. */
	private static int swatchX(int i) {
		return px + PAD + Math.round(i * (IW - SW) / (float) (PRESETS.length - 1));
	}

	/** Vorschau: links die alte, rechts die neue Farbe in einem Feld. */
	private static final int CHIP_W = 34;

	// ------------------------------------------------------------------
	// Zeichnen
	// ------------------------------------------------------------------

	static void render(GuiGraphicsExtractor ctx, Font tr, int mouseX, int mouseY) {
		if (open == null) {
			return;
		}
		// Der Verlauf "Zuletzt" kann waehrend des Oeffnens entstehen - Hoehe nachziehen.
		H = height();
		// EIGENE EBENE: Sonst landen Schrift und Flaechen der Einstellungen
		// darunter (Minecraft zeichnet gleiche Arten gesammelt) mitten im
		// Waehler - Regler, Zahlen und Knoepfe schienen durch.
		ctx.nextStratum();
		float t = Anim.easeOut(Anim.progress(openedAt, Anim.PAGE_MS));
		var pose = ctx.pose();
		pose.pushMatrix();
		if (t < 1.0F) {
			float k = 0.94F + 0.06F * t;
			float ax = px + W;
			float ay = openedUp ? py + H : py;
			pose.translate(ax, ay);
			pose.scale(k, k);
			pose.translate(-ax, -ay);
		}
		try {
			renderBody(ctx, tr, mouseX, mouseY);
		} finally {
			pose.popMatrix();
		}
	}

	private static void renderBody(GuiGraphicsExtractor ctx, Font tr, int mouseX, int mouseY) {
		// Im Stil des Menues: ruhige Flaeche mit feiner Linie statt Glas.
		Surface.shadowPanel(ctx, px, py, W, H, Theme.SHADOW_SPREAD, Theme.SHADOW_OFFSET, Theme.SHADOW);
		flat(ctx, px - 1, py - 1, W + 2, H + 2, 11, pal(0xFF2A2F38));
		flat(ctx, px, py, W, H, 10, pal(0xFF181B21));

		int x = px + PAD;
		boolean dark = Theme.isDark();
		int text = pal(0xFFF1F3F7);
		int faint = pal(0xFF8C94A1);
		int field = pal(0xFF1C2027);
		int fieldLine = pal(0xFF2A2F38);

		// Titel und Hexwert rechts
		Ui.drawTop(ctx, tr, Ui.bold(open.label().getString()), x, py + PAD, Ui.TOP_BODY, text);

		// Feld
		ensureTextures();
		drawArea(ctx, x, areaY());
		// Farbton, Deckkraft
		drawHue(ctx, x, hueY());
		if (!opaque) {
			drawAlpha(ctx, x, alphaY());
		}
		drawKnobs(ctx, x);

		// Vorschau: ein Feld, links alt, rechts neu. Ohne Beschriftung
		// darunter - die kleinen Woerter unter jedem Feld machten die
		// Zeile unruhig. Was was ist, sagt der Tooltip.
		int fy = fieldsY();
		previewChip(ctx, x, fy, CHIP_W, FIELD_H, original, current(), fieldLine);
		if (Draw.inside(mouseX, mouseY, x, fy, CHIP_W, FIELD_H)) {
			boolean left = mouseX < x + CHIP_W / 2;
			tip = Component.translatable(left ? "lumilib.picker.before" : "lumilib.picker.after").getString();
			tipX = mouseX;
			tipY = fy + FIELD_H + 6;
		}

		// Tippfelder: HEX mit #, R G B mit dem Buchstaben leise vorne
		String[] labels = { "#", "R", "G", "B" };
		int rgb = current() & 0xFFFFFF;
		String[] values = {
			String.format(Locale.ROOT, "%06X", rgb),
			Integer.toString((rgb >> 16) & 0xFF),
			Integer.toString((rgb >> 8) & 0xFF),
			Integer.toString(rgb & 0xFF)
		};
		for (int i = 0; i < 4; i++) {
			int[] f = fieldX(i);
			int fyi = fieldY(i);
			int textTop = fyi + (FIELD_H - Ui.BODY_H) / 2;
			boolean on = focus == i;
			boolean over = Draw.inside(mouseX, mouseY, f[0], fyi, f[1], FIELD_H);
			flat(ctx, f[0], fyi, f[1], FIELD_H, R_CTRL, on ? Theme.TOGGLE_ON : (over ? pal(0xFF3A414D) : fieldLine));
			flat(ctx, f[0] + 1, fyi + 1, f[1] - 2, FIELD_H - 2, R_CTRL - 1, field);
			int lw = Ui.width(tr, labels[i]);
			Ui.drawTop(ctx, tr, Ui.text(labels[i]), f[0] + (i == 0 ? 8 : 10), textTop, Ui.TOP_BODY, faint);
			String v = on ? edit.toString() : values[i];
			int tw = Ui.width(tr, v);
			// HEX links nach dem #, Zahlen rechtsbuendig: so stehen die
			// Ziffern von R, G und B sauber untereinander.
			int tx = i == 0 ? f[0] + 8 + lw + 3 : f[0] + f[1] - 10 - tw;
			Ui.drawTop(ctx, tr, Ui.text(v), tx, textTop, Ui.TOP_BODY, text);
			if (on && (System.currentTimeMillis() / 530L) % 2L == 0L) {
				int cx = tx + tw + 1;
				ctx.fill(cx, fyi + 7, cx + 1, fyi + FIELD_H - 7, text);
			}
		}

		// Vorschlaege
		int sy = presetsY();
		Ui.drawTop(ctx, tr, Ui.small(Component.translatable("lumilib.picker.presets").getString()),
			x, sy - LABEL_H - 6, Ui.TOP_SMALL, faint);
		for (int i = 0; i < PRESETS.length; i++) {
			drawSwatch(ctx, swatchX(i), sy, PRESETS[i], mouseX, mouseY);
		}
		// Zuletzt benutzt
		if (hasRecent()) {
			int ry = recentY();
			Ui.drawTop(ctx, tr, Ui.small(Component.translatable("lumilib.picker.recent").getString()),
				x, ry - LABEL_H - 6, Ui.TOP_SMALL, faint);
			List<Integer> rec = LumiLib.cfg.recentColours;
			for (int i = 0; i < Math.min(10, rec.size()); i++) {
				drawSwatch(ctx, swatchX(i), ry, rec.get(i), mouseX, mouseY);
			}
		}

		// Knoepfe rechts unten
		int by = buttonsY();
		int[] apply = applyButton(tr);
		int[] cancel = cancelButton(tr);
		boolean overA = Draw.inside(mouseX, mouseY, apply[0], by, apply[1], BTN_H);
		boolean overC = Draw.inside(mouseX, mouseY, cancel[0], by, cancel[1], BTN_H);
		flat(ctx, cancel[0], by, cancel[1], BTN_H, R_CTRL, overC ? pal(0xFF2A303A) : pal(0xFF22262E));
		Component ct = Ui.text(Component.translatable("lumilib.picker.cancel").getString());
		Ui.drawTop(ctx, tr, ct, cancel[0] + (cancel[1] - Ui.width(tr, ct.getString())) / 2,
			by + (BTN_H - Ui.BODY_H) / 2, Ui.TOP_BODY, text);
		int acc = Theme.TOGGLE_ON;
		flat(ctx, apply[0], by, apply[1], BTN_H, R_CTRL, overA ? Anim.mix(acc, 0xFFFFFFFF, 0.12F) : acc);
		Component at = Ui.bold(Component.translatable("lumilib.picker.apply").getString());
		Ui.drawTop(ctx, tr, at, apply[0] + (apply[1] - Ui.widthBold(tr, at.getString())) / 2,
			by + (BTN_H - Ui.BODY_H) / 2, Ui.TOP_BODY, 0xFFFFFFFF);

		if (tip != null) {
			ctx.nextStratum();
			int tw = Ui.width(tr, tip) + 16;
			int th = 22;
			int tx = Math.max(px + 4, Math.min(px + W - 4 - tw, tipX - tw / 2));
			flat(ctx, tx, tipY, tw, th, 6, pal(0xFF2A2F38));
			Ui.drawTop(ctx, tr, Ui.text(tip), tx + 8, tipY + (th - Ui.BODY_H) / 2, Ui.TOP_BODY, text);
			tip = null;
		}
	}

	private static String tip;
	private static int tipX, tipY;

	private static int[] applyButton(Font tr) {
		int w = Ui.widthBold(tr, Component.translatable("lumilib.picker.apply").getString()) + 32;
		return new int[] { px + W - PAD - w, w };
	}

	private static int[] cancelButton(Font tr) {
		int[] a = applyButton(tr);
		int w = Ui.width(tr, Component.translatable("lumilib.picker.cancel").getString()) + 32;
		return new int[] { a[0] - 8 - w, w };
	}

	private static void drawSwatch(GuiGraphicsExtractor ctx, int x, int y, int rgb, int mouseX, int mouseY) {
		boolean over = Draw.inside(mouseX, mouseY, x, y, SW, SW);
		boolean sel = (current() & 0xFFFFFF) == (rgb & 0xFFFFFF);
		if (sel || over) {
			flat(ctx, x - 3, y - 3, SW + 6, SW + 6, (SW + 6) / 2, sel ? pal(0xFFF1F3F7) : pal(0xFF5F6673));
			flat(ctx, x - 2, y - 2, SW + 4, SW + 4, (SW + 4) / 2, pal(0xFF181B21));
		}
		flat(ctx, x, y, SW, SW, SW / 2, 0xFF000000 | rgb);
	}

	// ------------------------------------------------------------------
	// Feld, Farbton und Deckkraft als kleine Bilder
	// ------------------------------------------------------------------
	//
	// Frueher: 228 einzelne Spalten plus ein Verlauf darueber. In der
	// vergroesserten Seite liegen die Spalten auf krummen Pixeln - unten
	// blieb eine gepunktete Linie, und die Ecken waren eckig.
	// Jetzt ist jeder Teil ein kleines Bild, das mit weichem Filter
	// gestreckt und mit runden Ecken gezeichnet wird (wie die Mod-Logos).
	// Saettigung mal Helligkeit ist ein bilinearer Verlauf - den rechnet
	// der weiche Filter ohnehin exakt nach, 64x64 reicht also.

	private static final int SV_N = 64;
	private static final int HUE_N = 256;
	private static final int R_AREA = 8;
	private static Identifier svTex;
	private static Identifier hueTex;
	private static Identifier alphaTex;
	private static DynamicTexture svImg;
	private static DynamicTexture alphaImg;
	private static float svHue = -1.0F;
	private static int alphaRgb = -1;

	private static Identifier tex(String name, DynamicTexture t) {
		Identifier id = Identifier.fromNamespaceAndPath(LumiLib.MOD_ID, "picker/" + name);
		net.minecraft.client.Minecraft.getInstance().getTextureManager().register(id, t);
		return id;
	}

	private static void ensureTextures() {
		if (svTex == null) {
			svImg = new DynamicTexture(() -> "lumilib/picker/sv", SV_N, SV_N, false);
			svTex = tex("sv", svImg);
			DynamicTexture hue = new DynamicTexture(() -> "lumilib/picker/hue", HUE_N, 2, false);
			NativeImage img = hue.getPixels();
			for (int i = 0; i < HUE_N; i++) {
				int c = 0xFF000000 | hsvToRgb(i / (float) (HUE_N - 1) * 359.9F, 1.0F, 1.0F);
				img.setPixel(i, 0, c);
				img.setPixel(i, 1, c);
			}
			hue.upload();
			hueTex = tex("hue", hue);
			alphaImg = new DynamicTexture(() -> "lumilib/picker/alpha", IW, BAR_H, false);
			alphaTex = tex("alpha", alphaImg);
		}
		if (svHue != hue) {
			svHue = hue;
			int pure = hsvToRgb(hue, 1.0F, 1.0F);
			NativeImage img = svImg.getPixels();
			for (int yy = 0; yy < SV_N; yy++) {
				float v = 1.0F - yy / (float) (SV_N - 1);
				for (int xx = 0; xx < SV_N; xx++) {
					int c = lerp(0xFFFFFF, pure, xx / (float) (SV_N - 1));
					img.setPixel(xx, yy, 0xFF000000 | scale(c, v));
				}
			}
			svImg.upload();
		}
		int rgb = hsvToRgb(hue, sat, val);
		if (!opaque && alphaRgb != rgb) {
			alphaRgb = rgb;
			NativeImage img = alphaImg.getPixels();
			for (int xx = 0; xx < IW; xx++) {
				float a = xx / (float) (IW - 1);
				for (int yy = 0; yy < BAR_H; yy++) {
					int under = ((xx / 4 + yy / 4) % 2 == 0) ? 0xFFFFFF : 0xD0D0D0;
					img.setPixel(xx, yy, 0xFF000000 | lerp(under, rgb, a));
				}
			}
			alphaImg.upload();
		}
	}

	private static int scale(int rgb, float f) {
		int r = Math.round(((rgb >> 16) & 0xFF) * f);
		int g = Math.round(((rgb >> 8) & 0xFF) * f);
		int b = Math.round((rgb & 0xFF) * f);
		return (r << 16) | (g << 8) | b;
	}

	/** Bild mit runden Ecken; ohne Shader eckig, aber sauber. */
	private static void image(GuiGraphicsExtractor ctx, Identifier id, int x, int y, int w, int h, int r, int texW, int texH) {
		if (!com.lumitier.lumilib.client.gpu.Sdf.roundedTexture(ctx, id, x, y, w, h, r, 0xFFFFFFFF)) {
			ctx.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, id, x, y, 0.0F, 0.0F,
				w, h, texW, texH, texW, texH);
		}
	}

	private static void drawArea(GuiGraphicsExtractor ctx, int x, int y) {
		image(ctx, svTex, x, y, IW, AREA_H, R_AREA, SV_N, SV_N);
	}

	private static void drawHue(GuiGraphicsExtractor ctx, int x, int y) {
		image(ctx, hueTex, x, y, IW, BAR_H, BAR_H / 2, HUE_N, 2);
	}

	private static void drawAlpha(GuiGraphicsExtractor ctx, int x, int y) {
		image(ctx, alphaTex, x, y, IW, BAR_H, BAR_H / 2, IW, BAR_H);
	}

	/**
	 * Die Griffe kommen auf eine EIGENE EBENE nach den Bildern: Minecraft
	 * sortiert Flaechen innerhalb einer Ebene nach Art, ein Griff koennte
	 * sonst unter dem Feld landen.
	 */
	private static void drawKnobs(GuiGraphicsExtractor ctx, int x) {
		ctx.nextStratum();
		int cx = x + Math.round(sat * (IW - 1));
		int cy = areaY() + Math.round((1.0F - val) * (AREA_H - 1));
		knob(ctx, cx, cy, 0xFF000000 | hsvToRgb(hue, sat, val));
		knob(ctx, x + Math.round(hue / 360.0F * (IW - 1)), hueY() + BAR_H / 2,
			0xFF000000 | hsvToRgb(hue, 1.0F, 1.0F));
		if (!opaque) {
			knob(ctx, x + Math.round(alpha / 255.0F * (IW - 1)), alphaY() + BAR_H / 2, current());
		}
	}

	/** Runder Griff: weisser Ring mit Schatten, innen die Farbe. */
	private static void knob(GuiGraphicsExtractor ctx, int cx, int cy, int argb) {
		// Kreise als runde Flaechen: glatt statt Pixeltreppe.
		flat(ctx, cx - 8, cy - 7, 16, 16, 8, 0x40000000);
		flat(ctx, cx - 7, cy - 7, 14, 14, 7, 0xFFFFFFFF);
		flat(ctx, cx - 5, cy - 5, 10, 10, 5, 0xFF000000 | argb);
	}

	private static int pal(int dark) {
		return LumiHubScreen.pal(dark);
	}

	/** Runde Flaeche mit glatter Kante; ohne Shader die alte Pixelform. */
	private static void flat(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int r, int argb) {
		if (!com.lumitier.lumilib.client.gpu.Sdf.roundedRect(ctx,
				com.lumitier.lumilib.client.gpu.Sdf.Style.FLAT, x, y, w, h, r, argb)) {
			Draw.roundedRect(ctx, x, y, w, h, r, argb);
		}
	}

	/**
	 * Ein Farbfeld mit feiner Linie. Durchsichtige Farben: links die Farbe
	 * voll, rechts ueber einem feinen, hellen Karo - so sieht man Farbe UND
	 * Deckkraft, ohne dass das ganze Feld grob kariert wirkt.
	 */
	static void colourChip(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb, int line) {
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

	/** Alt | Neu in einem runden Feld, mit gerader Kante in der Mitte. */
	private static void previewChip(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int before, int after, int line) {
		int r = R_CTRL;
		flat(ctx, x - 1, y - 1, w + 2, h + 2, r + 1, line);
		int half = w / 2;
		int a = 0xFF000000 | before;
		int b = 0xFF000000 | after;
		flat(ctx, x, y, w, h, r, b);
		flat(ctx, x, y, half, h, r, a);
		flat(ctx, x + half - r, y, r, h, 0, a);
	}

	/** Feines, kontrastarmes Karo (3 px) fuer Deckkraft. */
	private static void fineChecker(GuiGraphicsExtractor ctx, int x, int y, int w, int h) {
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
	// Maus
	// ------------------------------------------------------------------

	static boolean click(double mx, double my) {
		if (open == null) {
			return false;
		}
		int x = px + PAD;
		Font tr = net.minecraft.client.Minecraft.getInstance().font;

		if (Draw.inside(mx, my, x - 4, areaY() - 4, IW + 8, AREA_H + 8)) {
			focusField(-1);
			dragPart = 1;
			applyDrag(mx, my);
			return true;
		}
		if (Draw.inside(mx, my, x - 6, hueY() - 5, IW + 12, BAR_H + 10)) {
			focusField(-1);
			dragPart = 2;
			applyDrag(mx, my);
			return true;
		}
		if (!opaque && Draw.inside(mx, my, x - 6, alphaY() - 5, IW + 12, BAR_H + 10)) {
			focusField(-1);
			dragPart = 3;
			applyDrag(mx, my);
			return true;
		}
		int fy = fieldsY();
		for (int i = 0; i < 4; i++) {
			int[] f = fieldX(i);
			if (Draw.inside(mx, my, f[0], fieldY(i), f[1], FIELD_H)) {
				focusField(i);
				return true;
			}
		}
		// Vorher-Haelfte: zurueck auf den alten Wert.
		if (Draw.inside(mx, my, x, fy, CHIP_W / 2, FIELD_H)) {
			focusField(-1);
			setHsv(original);
			push();
			return true;
		}
		for (int i = 0; i < PRESETS.length; i++) {
			if (Draw.inside(mx, my, swatchX(i), presetsY(), SW, SW)) {
				pick(PRESETS[i]);
				return true;
			}
		}
		if (hasRecent()) {
			List<Integer> rec = LumiLib.cfg.recentColours;
			for (int i = 0; i < Math.min(10, rec.size()); i++) {
				if (Draw.inside(mx, my, swatchX(i), recentY(), SW, SW)) {
					pick(rec.get(i));
					return true;
				}
			}
		}
		int by = buttonsY();
		int[] a = applyButton(tr);
		if (Draw.inside(mx, my, a[0], by, a[1], BTN_H)) {
			commit();
			return true;
		}
		int[] c = cancelButton(tr);
		if (Draw.inside(mx, my, c[0], by, c[1], BTN_H)) {
			cancel();
			return true;
		}
		// Sonst im Fenster: schlucken, nichts tun.
		focusField(-1);
		return Draw.inside(mx, my, px, py, W, H);
	}

	private static void pick(int rgb) {
		focusField(-1);
		setHsv(0xFF000000 | rgb);
		push();
	}

	static boolean dragging() {
		return dragPart != 0;
	}

	static void drag(double mx, double my) {
		if (open != null && dragPart != 0) {
			applyDrag(mx, my);
		}
	}

	static void endDrag() {
		dragPart = 0;
	}

	private static void applyDrag(double mx, double my) {
		int x = px + PAD;
		if (dragPart == 1) {
			sat = clamp01((float) (mx - x) / (IW - 1));
			val = 1.0F - clamp01((float) (my - areaY()) / (AREA_H - 1));
		} else if (dragPart == 2) {
			hue = clamp01((float) (mx - x) / (IW - 1)) * 359.9F;
		} else if (dragPart == 3) {
			alpha = Math.round(clamp01((float) (mx - x) / (IW - 1)) * 255.0F);
		}
		push();
	}

	// ------------------------------------------------------------------
	// Tastatur: HEX und R/G/B eintippen
	// ------------------------------------------------------------------

	private static void focusField(int i) {
		if (focus >= 0 && i != focus) {
			applyEdit();
		}
		focus = i;
		edit.setLength(0);
		if (i >= 0) {
			int rgb = current() & 0xFFFFFF;
			edit.append(switch (i) {
				case 0 -> String.format(Locale.ROOT, "%06X", rgb);
				case 1 -> Integer.toString((rgb >> 16) & 0xFF);
				case 2 -> Integer.toString((rgb >> 8) & 0xFF);
				default -> Integer.toString(rgb & 0xFF);
			});
		}
	}

	/** Gueltige Eingabe sofort uebernehmen, ungueltige ignorieren. */
	private static void applyEdit() {
		if (focus < 0) {
			return;
		}
		String s = edit.toString().trim();
		int rgb = current() & 0xFFFFFF;
		try {
			if (focus == 0) {
				if (s.startsWith("#")) {
					s = s.substring(1);
				}
				if (s.length() == 3) {
					s = "" + s.charAt(0) + s.charAt(0) + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2);
				}
				if (s.length() != 6) {
					return;
				}
				rgb = Integer.parseInt(s, 16);
			} else {
				if (s.isEmpty()) {
					return;
				}
				int v = Math.max(0, Math.min(255, Integer.parseInt(s)));
				int shift = focus == 1 ? 16 : focus == 2 ? 8 : 0;
				rgb = (rgb & ~(0xFF << shift)) | (v << shift);
			}
		} catch (NumberFormatException e) {
			return;
		}
		setHsv(0xFF000000 | rgb);
		push();
	}

	static boolean charTyped(CharacterEvent input) {
		if (open == null || focus < 0 || !input.isAllowedChatCharacter()) {
			return false;
		}
		String s = input.codepointAsString();
		if (s == null) {
			return true;
		}
		for (char c : s.toCharArray()) {
			boolean ok = focus == 0
				? (Character.digit(c, 16) >= 0 || (c == '#' && edit.isEmpty()))
				: Character.isDigit(c);
			int max = focus == 0 ? 7 : 3;
			if (ok && edit.length() < max) {
				edit.append(focus == 0 ? Character.toUpperCase(c) : c);
			}
		}
		// Sobald es ein vollstaendiger Wert ist, gleich anzeigen.
		String v = edit.toString().replace("#", "");
		if ((focus == 0 && v.length() == 6) || (focus > 0 && !v.isEmpty())) {
			int keep = focus;
			String keepText = edit.toString();
			applyEdit();
			focus = keep;
			edit.setLength(0);
			edit.append(keepText);
		}
		return true;
	}

	/** true = verbraucht. Escape bricht ab, Enter uebernimmt, Tab springt weiter. */
	static boolean keyPressed(KeyEvent input) {
		if (open == null) {
			return false;
		}
		int key = input.input();
		if (key == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE) {
			cancel();
			return true;
		}
		if (key == com.mojang.blaze3d.platform.InputConstants.KEY_RETURN || key == com.mojang.blaze3d.platform.InputConstants.KEY_NUMPADENTER) {
			commit();
			return true;
		}
		if (focus < 0) {
			return false;
		}
		if (key == com.mojang.blaze3d.platform.InputConstants.KEY_TAB) {
			focusField((focus + 1) % 4);
			return true;
		}
		if (key == com.mojang.blaze3d.platform.InputConstants.KEY_BACKSPACE) {
			if (!edit.isEmpty()) {
				edit.setLength(edit.length() - 1);
			}
			return true;
		}
		return true;
	}

	// ------------------------------------------------------------------
	// Farbrechnung
	// ------------------------------------------------------------------

	private static void setHsv(int argb) {
		float[] hsv = toHsv(argb);
		// Bei Grau gibt es keinen Farbton - den alten behalten, sonst
		// springt die Leiste beim Klick auf Grau nach links.
		if (hsv[1] > 0.0F) {
			hue = hsv[0];
		}
		sat = hsv[1];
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
