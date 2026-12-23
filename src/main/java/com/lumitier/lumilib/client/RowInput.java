package com.lumitier.lumilib.client;

import com.lumitier.lumilib.api.SettingsPage;
import com.lumitier.lumilib.client.gpu.SdfText;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import org.lwjgl.glfw.GLFW;

/**
 * Textfeld in einer Einstellungszeile (SettingsPage.TextInput).
 *
 * WAS GERADE BEARBEITET WIRD, haengt an der id der Zeile und nicht am
 * Objekt: Schickt der Server neue Regeln, baut die Mod ihre Seite neu, und
 * alle Zeilen sind andere Objekte. Der angefangene Text soll das ueberleben.
 *
 * UEBERNEHMEN: Enter oder Klick daneben. Escape verwirft.
 */
final class RowInput {

	static final int W = 210;
	private static final float PX = 10.0F;

	private SettingsPage.TextInput row;
	private Runnable save;
	private final StringBuilder text = new StringBuilder();
	private int cursor;
	private boolean all;

	/** Lage des offenen Felds im letzten Bild, in Koordinaten der Seite. */
	private int x, y, h;

	boolean active() {
		return row != null;
	}

	private boolean isFor(SettingsPage.TextInput in) {
		return row != null && row.id().equals(in.id());
	}

	void start(SettingsPage.TextInput in, Runnable save) {
		if (isFor(in)) {
			all = false;
			cursor = text.length();
			return;
		}
		commit();
		this.row = in;
		this.save = save;
		text.setLength(0);
		text.append(in.getter().get());
		cursor = text.length();
		// Wie in jedem Formular: Lostippen ersetzt, was drinsteht.
		all = text.length() > 0;
	}

	/** Klick ausserhalb des Felds uebernimmt. */
	void clickAt(double mx, double my) {
		if (row != null && !Draw.inside(mx, my, x, y, W, h)) {
			commit();
		}
	}

	void commit() {
		if (row == null) {
			return;
		}
		SettingsPage.TextInput r = row;
		Runnable s = save;
		cancel();
		String value = text.toString().trim();
		if (!value.equals(r.getter().get())) {
			r.setter().accept(value);
			s.run();
		}
	}

	private void cancel() {
		row = null;
		save = null;
		all = false;
	}

	// ------------------------------------------------------------------
	// Tasten
	// ------------------------------------------------------------------

	/** Solange geschrieben wird, gehoeren alle Tasten dem Feld. */
	boolean keyPressed(KeyInput input) {
		if (row == null) {
			return false;
		}
		if (input.isPaste()) {
			String clip = MinecraftClient.getInstance().keyboard.getClipboard();
			if (clip != null) {
				insert(clip.replaceAll("\\p{Cntrl}+", " "));
			}
			return true;
		}
		if (input.isSelectAll()) {
			all = text.length() > 0;
			return true;
		}
		if (input.isCopy() || input.isCut()) {
			if (all) {
				MinecraftClient.getInstance().keyboard.setClipboard(text.toString());
				if (input.isCut()) {
					clear();
				}
			}
			return true;
		}
		switch (input.getKeycode()) {
			case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_TAB -> commit();
			case GLFW.GLFW_KEY_ESCAPE -> cancel();
			case GLFW.GLFW_KEY_BACKSPACE -> {
				if (all) {
					clear();
				} else if (cursor > 0) {
					int from = text.offsetByCodePoints(cursor, -1);
					text.delete(from, cursor);
					cursor = from;
				}
			}
			case GLFW.GLFW_KEY_DELETE -> {
				if (all) {
					clear();
				} else if (cursor < text.length()) {
					text.delete(cursor, text.offsetByCodePoints(cursor, 1));
				}
			}
			case GLFW.GLFW_KEY_LEFT -> {
				cursor = all ? 0 : cursor > 0 ? text.offsetByCodePoints(cursor, -1) : 0;
				all = false;
			}
			case GLFW.GLFW_KEY_RIGHT -> {
				cursor = all || cursor >= text.length() ? text.length() : text.offsetByCodePoints(cursor, 1);
				all = false;
			}
			case GLFW.GLFW_KEY_HOME -> {
				cursor = 0;
				all = false;
			}
			case GLFW.GLFW_KEY_END -> {
				cursor = text.length();
				all = false;
			}
			default -> { }
		}
		return true;
	}

	boolean charTyped(CharInput input) {
		if (row == null) {
			return false;
		}
		if (input.isValidChar()) {
			insert(input.asString());
		}
		return true;
	}

	private void clear() {
		text.setLength(0);
		cursor = 0;
		all = false;
	}

	private void insert(String s) {
		if (all) {
			clear();
		}
		int room = row.max() - text.length();
		String add = s.length() <= room ? s : s.substring(0, Math.max(0, room));
		text.insert(cursor, add);
		cursor += add.length();
	}

	// ------------------------------------------------------------------
	// Zeichnen
	// ------------------------------------------------------------------

	void draw(DrawContext ctx, SettingsPage.TextInput in, int bx, int rowY, int rowH, boolean hover) {
		boolean on = isFor(in);
		int bh = Metrics.SWATCH_H + 4;
		int by = rowY + (rowH - bh) / 2;
		if (on) {
			this.x = bx;
			this.y = by;
			this.h = bh;
			// Nach einem Neuaufbau der Seite die frische Zeile benutzen.
			this.row = in;
		}
		PickerUi.flat(ctx, bx - 1, by - 1, W + 2, bh + 2, 6,
			on ? Theme.TOGGLE_ON : PickerUi.pal(hover ? 0xFF3A414D : 0xFF2A2F38));
		PickerUi.flat(ctx, bx, by, W, bh, 5, PickerUi.pal(0xFF1C2027));

		var tr = MinecraftClient.getInstance().textRenderer;
		int tx = bx + 8;
		int room = W - 16;
		int top = Ui.capTopIn(by, bh, Ui.TOP_SMALL, false);
		String s = on ? text.toString() : in.getter().get();
		if (s.isEmpty()) {
			Ui.drawTop(ctx, tr, Ui.small(Ui.fitSmall(tr, in.placeholder().getString(), room)), tx, top,
				Ui.TOP_SMALL, PickerUi.pal(0xFF5F6673));
		}
		if (!on) {
			Ui.drawTop(ctx, tr, Ui.small(Ui.fitSmall(tr, s, room)), tx, top, Ui.TOP_SMALL, PickerUi.pal(0xFFF1F3F7));
			return;
		}

		// Laenger als das Feld: so weit nach links schieben, dass die
		// Schreibmarke zu sehen bleibt.
		int from = 0;
		while (from < cursor && w(s.substring(from, cursor)) > room - 2) {
			from = s.offsetByCodePoints(from, 1);
		}
		int to = s.length();
		while (to > cursor && w(s.substring(from, to)) > room) {
			to = s.offsetByCodePoints(to, -1);
		}
		String shown = s.substring(from, to);
		if (all) {
			PickerUi.flat(ctx, tx - 2, by + 3, Math.round(w(shown)) + 4, bh - 6, 3,
				(0x55 << 24) | (Theme.TOGGLE_ON & 0xFFFFFF));
		}
		Ui.drawTop(ctx, tr, Ui.small(shown), tx, top, Ui.TOP_SMALL, PickerUi.pal(0xFFF1F3F7));
		if (!all && (Anim.now() / 500) % 2 == 0) {
			Draw.vLine(ctx, tx + Math.round(w(s.substring(from, cursor))), by + 4, bh - 8, PickerUi.pal(0xFFF1F3F7));
		}
	}

	private static float w(String s) {
		float v = SdfText.width(s, PX, false);
		return v >= 0.0F ? v : MinecraftClient.getInstance().textRenderer.getWidth(s);
	}
}
