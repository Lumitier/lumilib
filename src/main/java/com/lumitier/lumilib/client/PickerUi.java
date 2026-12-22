package com.lumitier.lumilib.client;

import com.lumitier.lumilib.client.gpu.Sdf;
import com.lumitier.lumilib.client.gpu.SdfIcons;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;

/**
 * Gemeinsame Bausteine der Auswahlfenster (Item, Verzauberung, Spieler).
 *
 * Die drei Fenster hatten jeweils eigene Kopien von Hover, Leerzustand und
 * Rollen - und keines zeigte an, dass es ueberhaupt weitergeht. Hier liegt
 * das einmal, in den Farben des Menues.
 */
final class PickerUi {

	private PickerUi() {}

	static int pal(int dark) {
		return LumiHubScreen.pal(dark);
	}

	/** Runde Flaeche mit glatter Kante. */
	static void flat(DrawContext ctx, int x, int y, int w, int h, int r, int argb) {
		if (!Sdf.roundedRect(ctx, Sdf.Style.FLAT, x, y, w, h, r, argb)) {
			Draw.roundedRect(ctx, x, y, w, h, r, argb);
		}
	}

	/** Zeile oder Zelle unter der Maus. */
	static void hover(DrawContext ctx, int x, int y, int w, int h) {
		flat(ctx, x, y, w, h, 6, pal(0xFF2A303A));
	}

	/** Rollbalken rechts neben einer Liste, nur wenn es etwas zu rollen gibt. */
	static void scrollbar(DrawContext ctx, int x, int y, int h, int first, int visible, int total) {
		if (total <= visible) {
			return;
		}
		int th = Math.max(24, Math.round(h * (visible / (float) total)));
		int ty = y + Math.round((h - th) * (first / (float) (total - visible)));
		flat(ctx, x, y, 3, h, 1, pal(0xFF22262D));
		flat(ctx, x, ty, 3, th, 1, pal(0xFF5F6673));
	}

	/** Leerzustand: Zeichen und ein Satz, mittig. */
	static void empty(DrawContext ctx, TextRenderer tr, String icon, String text, int x, int y, int w, int h) {
		int lineH = Ui.advance(Ui.BODY_H, Ui.BODY_D, 3);
		java.util.List<String> lines = Ui.wrap(tr, text, w - 40);
		int top = y + (h - 24 - 12 - lines.size() * lineH) / 2;
		SdfIcons.draw(ctx, icon, x + w / 2.0F - 11, top, 22, pal(0xFF5F6673));
		int ty = top + 34;
		for (String line : lines) {
			Ui.drawTop(ctx, tr, Ui.text(line), x + (w - Ui.width(tr, line)) / 2, ty, Ui.TOP_BODY, pal(0xFF8C94A1));
			ty += lineH;
		}
	}

	/** Knopf mit Beschriftung in der Mitte. */
	static void button(DrawContext ctx, TextRenderer tr, String label, int x, int y, int w, int h,
	                   boolean primary, boolean over) {
		int fill = primary
			? (over ? Anim.mix(Theme.TOGGLE_ON, 0xFFFFFFFF, 0.12F) : Theme.TOGGLE_ON)
			: (over ? pal(0xFF2A303A) : pal(0xFF22262E));
		flat(ctx, x, y, w, h, 8, fill);
		var text = primary ? Ui.bold(label) : Ui.text(label);
		int tw = primary ? Ui.widthBold(tr, label) : Ui.width(tr, label);
		Ui.drawTop(ctx, tr, text, x + (w - tw) / 2, Ui.capTopIn(y, h, Ui.TOP_BODY, primary), Ui.TOP_BODY,
			primary ? Theme.onAccent() : pal(0xFFF1F3F7));
	}
}
