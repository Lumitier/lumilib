package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;
import com.lumitier.lumilib.api.SettingsPage;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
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

	private static final int PAD = 12;
	private static final int IW = 228;
	static final int W = PAD * 2 + IW;
	private static final int TITLE_H = 12;
	private static final int AREA_H = 128;
	private static final int BAR_H = 10;
	private static final int FIELD_H = 22;
	private static final int LABEL_H = 7;
	private static final int SW = 18;
	private static final int BTN_H = 22;
	private static final int R = 6;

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

	static void openAt(SettingsPage.Colour c, int rowRight, int rowBottom, int rowTop,
	                   int screenW, int screenH) {
		open = c;
		dragPart = 0;
		focus = -1;
		original = c.getter().getAsInt();
		opaque = SettingsPage.Colour.isOpaque(c);
		alpha = opaque ? 0xFF : (original >>> 24) & 0xFF;
		setHsv(original);
		H = height();

		px = Math.max(4, Math.min(screenW - W - 4, rowRight - W));
		py = rowBottom + 4;
		openedUp = false;
		if (py + H > screenH - 4) {
			py = Math.max(4, rowTop - H - 4);
			openedUp = true;
		}
		openedAt = Anim.now();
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
		return py + PAD + TITLE_H + 8;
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

	private static int presetsY() {
		return fieldsY() + FIELD_H + 4 + LABEL_H + 12 + LABEL_H + 6;
	}

	private static boolean hasRecent() {
		return !LumiLib.cfg.recentColours.isEmpty();
	}

	private static int recentY() {
		return presetsY() + SW + 10 + LABEL_H + 6;
	}

	private static int buttonsY() {
		return (hasRecent() ? recentY() : presetsY()) + SW + 14;
	}

	private static int height() {
		return buttonsY() + BTN_H + PAD - py;
	}

	/** x und Breite der vier Tippfelder: HEX, R, G, B. */
	private static int[] fieldX(int i) {
		int x = px + PAD + 44 + 8;
		if (i == 0) {
			return new int[] { x, 76 };
		}
		int fx = x + 76 + 6 + (i - 1) * (30 + 4);
		return new int[] { fx, 30 };
	}

	private static int swatchX(int i) {
		return px + PAD + i * (SW + 5);
	}

	// ------------------------------------------------------------------
	// Zeichnen
	// ------------------------------------------------------------------

	static void render(GuiGraphicsExtractor ctx, Font tr, int mouseX, int mouseY) {
		if (open == null) {
			return;
		}
		// Der Verlauf "Zuletzt" kann waehrend des Oeffnens entstehen - Hoehe nachziehen.
		H = height();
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
		Surface.shadowPanel(ctx, px, py, W, H, Theme.SHADOW_SPREAD, Theme.SHADOW_OFFSET, Theme.SHADOW);
		if (!Surface.glassPanel(ctx, px, py, W, H, Theme.PANEL)) {
			Surface.panel(ctx, px, py, W, H, Theme.PANEL);
		}
		Surface.rimPanel(ctx, px, py, W, H, Theme.RIM);

		int x = px + PAD;
		boolean dark = Theme.isDark();
		int text = Theme.TEXT;
		int faint = Theme.TEXT_FAINT;
		int field = dark ? 0xFF1C2027 : 0xFFF0F2F5;
		int fieldLine = dark ? 0xFF2A2F38 : 0xFFDCE0E6;

		// Titel und Hexwert rechts
		Ui.drawTop(ctx, tr, Ui.bold(open.label().getString()), x, py + PAD, Ui.TOP_BODY, text);

		// Feld
		drawArea(ctx, x, areaY());
		// Farbton, Deckkraft
		drawHue(ctx, x, hueY());
		if (!opaque) {
			drawAlpha(ctx, x, alphaY());
		}

		// Vorher | Nachher
		int fy = fieldsY();
		checker(ctx, x, fy, 44, FIELD_H);
		Draw.roundedRect(ctx, x, fy, 22, FIELD_H, 0, original);
		Draw.roundedRect(ctx, x + 22, fy, 22, FIELD_H, 0, current());
		Draw.roundedOutline(ctx, x, fy, 44, FIELD_H, 4, fieldLine);

		// Tippfelder
		String[] labels = { "HEX", "R", "G", "B" };
		int rgb = current() & 0xFFFFFF;
		String[] values = {
			String.format(Locale.ROOT, "%06X", rgb),
			Integer.toString((rgb >> 16) & 0xFF),
			Integer.toString((rgb >> 8) & 0xFF),
			Integer.toString(rgb & 0xFF)
		};
		for (int i = 0; i < 4; i++) {
			int[] f = fieldX(i);
			boolean on = focus == i;
			boolean over = Draw.inside(mouseX, mouseY, f[0], fy, f[1], FIELD_H);
			Draw.roundedRect(ctx, f[0], fy, f[1], FIELD_H, 5, on ? Theme.TOGGLE_ON : (over ? 0xFF3A404B : fieldLine));
			Draw.roundedRect(ctx, f[0] + 1, fy + 1, f[1] - 2, FIELD_H - 2, 4, field);
			String v = on ? edit.toString() : values[i];
			String shown = i == 0 ? "#" + v : v;
			Component tv = Ui.text(shown);
			int tw = Ui.width(tr, shown);
			int tx = i == 0 ? f[0] + 7 : f[0] + (f[1] - tw) / 2;
			Ui.drawTop(ctx, tr, tv, tx, fy + (FIELD_H - Ui.BODY_H) / 2, Ui.TOP_BODY, text);
			if (on && (System.currentTimeMillis() / 530L) % 2L == 0L) {
				int cx = tx + tw + 1;
				ctx.fill(cx, fy + 5, cx + 1, fy + FIELD_H - 5, text);
			}
			Component lt = Ui.small(labels[i]);
			int lx = i == 0 ? f[0] + 2 : f[0] + (f[1] - Ui.widthSmall(tr, labels[i])) / 2;
			Ui.drawTop(ctx, tr, lt, lx, fy + FIELD_H + 4, Ui.TOP_SMALL, faint);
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
		Draw.roundedRect(ctx, cancel[0], by, cancel[1], BTN_H, 6, overC ? (dark ? 0xFF262B34 : 0xFFE6E9EE) : field);
		Draw.roundedOutline(ctx, cancel[0], by, cancel[1], BTN_H, 6, fieldLine);
		Component ct = Ui.text(Component.translatable("lumilib.picker.cancel").getString());
		Ui.drawTop(ctx, tr, ct, cancel[0] + (cancel[1] - Ui.width(tr, ct.getString())) / 2,
			by + (BTN_H - Ui.BODY_H) / 2, Ui.TOP_BODY, text);
		int acc = Theme.TOGGLE_ON;
		Draw.roundedRect(ctx, apply[0], by, apply[1], BTN_H, 6, overA ? Anim.mix(acc, 0xFFFFFFFF, 0.12F) : acc);
		Component at = Ui.bold(Component.translatable("lumilib.picker.apply").getString());
		Ui.drawTop(ctx, tr, at, apply[0] + (apply[1] - Ui.widthBold(tr, at.getString())) / 2,
			by + (BTN_H - Ui.BODY_H) / 2, Ui.TOP_BODY, 0xFFFFFFFF);
	}

	private static int[] applyButton(Font tr) {
		int w = Ui.widthBold(tr, Component.translatable("lumilib.picker.apply").getString()) + 26;
		return new int[] { px + W - PAD - w, w };
	}

	private static int[] cancelButton(Font tr) {
		int[] a = applyButton(tr);
		int w = Ui.width(tr, Component.translatable("lumilib.picker.cancel").getString()) + 26;
		return new int[] { a[0] - 8 - w, w };
	}

	private static void drawSwatch(GuiGraphicsExtractor ctx, int x, int y, int rgb, int mouseX, int mouseY) {
		boolean over = Draw.inside(mouseX, mouseY, x, y, SW, SW);
		boolean sel = (current() & 0xFFFFFF) == (rgb & 0xFFFFFF);
		if (sel || over) {
			Draw.roundedRect(ctx, x - 2, y - 2, SW + 4, SW + 4, 7, sel ? Theme.TEXT : Theme.TEXT_FAINT);
			Draw.roundedRect(ctx, x - 1, y - 1, SW + 2, SW + 2, 6, Theme.isDark() ? 0xFF14171C : 0xFFFFFFFF);
		}
		Draw.roundedRect(ctx, x, y, SW, SW, 5, 0xFF000000 | rgb);
	}

	private static void drawArea(GuiGraphicsExtractor ctx, int x, int y) {
		int pure = hsvToRgb(hue, 1.0F, 1.0F);
		for (int i = 0; i < IW; i++) {
			float t = i / (float) (IW - 1);
			int d = inset(i, IW, AREA_H, R);
			ctx.fill(x + i, y + d, x + i + 1, y + AREA_H - d, 0xFF000000 | lerp(0xFFFFFF, pure, t));
		}
		for (int j = 0; j < AREA_H; j++) {
			int a = Math.round(j / (float) (AREA_H - 1) * 255.0F);
			int d = inset(j, AREA_H, IW, R);
			ctx.fill(x + d, y + j, x + IW - d, y + j + 1, a << 24);
		}
		int cx = x + Math.round(sat * (IW - 1));
		int cy = y + Math.round((1.0F - val) * (AREA_H - 1));
		knob(ctx, cx, cy, 0xFF000000 | hsvToRgb(hue, sat, val));
	}

	private static void drawHue(GuiGraphicsExtractor ctx, int x, int y) {
		for (int i = 0; i < IW; i++) {
			float h = i / (float) (IW - 1) * 360.0F;
			int d = inset(i, IW, BAR_H, BAR_H / 2);
			ctx.fill(x + i, y + d, x + i + 1, y + BAR_H - d, 0xFF000000 | hsvToRgb(h, 1.0F, 1.0F));
		}
		knob(ctx, x + Math.round(hue / 360.0F * (IW - 1)), y + BAR_H / 2,
			0xFF000000 | hsvToRgb(hue, 1.0F, 1.0F));
	}

	private static void drawAlpha(GuiGraphicsExtractor ctx, int x, int y) {
		int rgb = hsvToRgb(hue, sat, val);
		checker(ctx, x, y, IW, BAR_H);
		for (int i = 0; i < IW; i++) {
			int a = Math.round(i / (float) (IW - 1) * 255.0F);
			int d = inset(i, IW, BAR_H, BAR_H / 2);
			ctx.fill(x + i, y + d, x + i + 1, y + BAR_H - d, (a << 24) | rgb);
		}
		knob(ctx, x + Math.round(alpha / 255.0F * (IW - 1)), y + BAR_H / 2, current());
	}

	/** Runder Griff: weisser Ring mit Schatten, innen die Farbe. */
	private static void knob(GuiGraphicsExtractor ctx, int cx, int cy, int argb) {
		Draw.dot(ctx, cx, cy + 1, 8, 0x40000000);
		Draw.dot(ctx, cx, cy, 7, 0xFFFFFFFF);
		Draw.dot(ctx, cx, cy, 5, 0xFF000000 | argb);
	}

	private static int inset(int i, int w, int h, int r) {
		int rr = Math.min(r, Math.min(w, h) / 2);
		if (rr <= 0) {
			return 0;
		}
		float dx;
		if (i < rr) {
			dx = rr - 0.5F - i;
		} else if (i >= w - rr) {
			dx = i - (w - rr) + 0.5F;
		} else {
			return 0;
		}
		return Math.round(rr - (float) Math.sqrt(Math.max(0.0F, rr * rr - dx * dx)));
	}

	private static void checker(GuiGraphicsExtractor ctx, int x, int y, int w, int h) {
		for (int row = 0; row * 4 < h; row++) {
			for (int col = 0; col * 4 < w; col++) {
				int cx = x + col * 4;
				int cy = y + row * 4;
				ctx.fill(cx, cy, Math.min(cx + 4, x + w), Math.min(cy + 4, y + h),
					(row + col) % 2 == 0 ? 0xFFFFFFFF : 0xFFBDBDBD);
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
			if (Draw.inside(mx, my, f[0], fy, f[1], FIELD_H)) {
				focusField(i);
				return true;
			}
		}
		// Vorher-Haelfte: zurueck auf den alten Wert.
		if (Draw.inside(mx, my, x, fy, 22, FIELD_H)) {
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
