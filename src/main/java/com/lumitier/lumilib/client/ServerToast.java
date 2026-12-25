package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;
import com.lumitier.lumilib.client.gpu.Sdf;
import com.lumitier.lumilib.client.gpu.SdfFont;
import com.lumitier.lumilib.client.gpu.SdfIcons;
import com.lumitier.lumilib.client.gpu.SdfText;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.ScreenRect;
import net.minecraft.client.gui.hud.ChatHud;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.world.LevelLoadingScreen;
import net.minecraft.client.util.Window;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * Meldung in einer Ecke, wenn ein Server Mods ab- oder wieder einschaltet.
 *
 * EINE KARTE STATT EINER JE MOD: Alles, was aus ist, steht als Liste in
 * derselben Karte, mit dem Grund darunter, wenn der Server einen nennt. Ist
 * es nur eine Mod, traegt die Karte gleich deren Namen als Titel.
 *
 * KEIN MINECRAFT-TOAST, UND DAS IST ABSICHT: Minecraft hat fuer Toasts genau
 * fuenf Plaetze zu je 32 Pixel, alle oben rechts.
 *
 * GEZEICHNET WIRD GANZ AM ENDE DES BILDS (siehe ToastManagerMixin):
 * ueber dem Spiel UND ueber jedem Menue, und mit F1 ausgeblendet.
 *
 * GROESSE: Eine Einheit ist ein Bildschirmpunkt bei 1080p, unabhaengig von
 * Minecrafts GUI-Stufe. Mit deren Pixeln gerechnet waere die Karte auf GUI 4
 * doppelt so gross wie auf GUI 2 - und in beiden Faellen klobig, weil die
 * kleinste Schrittweite dann mehrere Bildschirmpunkte ist.
 */
public final class ServerToast {

	private ServerToast() {}

	/** Eine Mod in der Meldung. */
	record Item(String modId, String name) {}

	// ------------------------------------------------------------------
	// Zeiten und Masse
	// ------------------------------------------------------------------

	private static final long SHOW_MS = 6000L;
	/** Je weitere Mod etwas laenger: Es gibt mehr zu lesen. */
	private static final long PER_ROW_MS = 700L;
	private static final long PREVIEW_MS = 2600L;
	private static final int SLIDE_MS = 260;

	private static final int MARGIN = 14;
	private static final int GAP = 8;
	private static final int PAD = 13;
	private static final int RADIUS = 12;
	/** Farbiges Feld mit dem Schloss. */
	private static final int TILE = 26;
	private static final int TILE_GAP = 11;
	private static final int GLYPH = 15;
	private static final int MOD_GLYPH = 24;
	private static final int MIN_TEXT = 150;
	private static final int MAX_TEXT = 250;
	/** Mehr Zeilen als das zeigt die Karte nicht, der Rest wird gezaehlt. */
	private static final int MAX_ROWS = 6;

	private static final float TITLE_PX = 14.0F;
	private static final float NAME_PX = 13.0F;
	private static final float SUB_PX = 12.0F;
	/** Zeilenabstand der kleinen Schrift. */
	private static final int SUB_LEAD = 15;

	// ------------------------------------------------------------------
	// Zustand
	// ------------------------------------------------------------------

	private static final class Row {
		final String modId;
		final String name;
		List<String> reason = List.of();
		int height;

		Row(String modId, String name) {
			this.modId = modId;
			this.name = name;
		}
	}

	private static final class Card {
		final boolean off;
		final List<Item> items = new ArrayList<>();
		long shownAt;
		// Ergebnis von layout():
		String title = "";
		String sub = "";
		List<String> subReason = List.of();
		List<Row> rows = List.of();
		String more = "";
		int w;
		int h;

		Card(boolean off) {
			this.off = off;
		}
	}

	private static final Card OFF = new Card(true);
	private static final Card ON = new Card(false);

	private static long startAt;
	private static long hideAt;
	private static boolean previewing;
	private static boolean dirty;
	/** Abstand zu Minecrafts Toasts, gleitet nach statt zu springen. */
	private static float top = -1.0F;

	/** Nur vom Render-Thread aufrufen. */
	static void show(List<Item> off, List<Item> on) {
		if (off.isEmpty() && on.isEmpty()) {
			return;
		}
		start(false);
		move(off, OFF, ON);
		move(on, ON, OFF);
		int rows = OFF.items.size() + ON.items.size();
		double mult = MinecraftClient.getInstance().getToastManager().getNotificationDisplayTimeMultiplier();
		hideAt = startAt + (long) ((SHOW_MS + PER_ROW_MS * Math.min(MAX_ROWS, rows - 1)) * mult);
	}

	/** Kurzes Beispiel, wenn jemand in den Einstellungen die Ecke wechselt. */
	static void preview() {
		boolean running = previewing && Anim.now() < hideAt;
		start(true);
		move(List.of(new Item("shadowtweaks", "Shadow Tweaks"),
			new Item("itemdroptweaks", "Item Drop Tweaks")), OFF, ON);
		if (running) {
			// Beim Durchklicken der Ecken nicht jedes Mal neu hereinfahren.
			OFF.shownAt = startAt - SLIDE_MS;
		}
		hideAt = startAt + PREVIEW_MS;
	}

	private static void start(boolean preview) {
		long now = Anim.now();
		if (now >= hideAt || preview || previewing) {
			OFF.items.clear();
			ON.items.clear();
		}
		previewing = preview;
		startAt = now;
	}

	private static void move(List<Item> items, Card to, Card from) {
		for (Item it : items) {
			from.items.removeIf(x -> x.modId().equals(it.modId()));
			if (to.items.isEmpty()) {
				to.shownAt = Anim.now();
			}
			to.items.removeIf(x -> x.modId().equals(it.modId()));
			to.items.add(it);
		}
		dirty = true;
	}

	/** Neue Gruende vom Server: beim naechsten Bild neu umbrechen. */
	static void relayout() {
		dirty = true;
	}

	// ------------------------------------------------------------------
	// Aufbau
	// ------------------------------------------------------------------

	private static void layout(Card c) {
		boolean single = c.items.size() == 1;
		String state = Text.translatable(c.off ? "lumilib.server.notice.off" : "lumilib.server.notice.on").getString();
		c.rows = new ArrayList<>();
		c.subReason = List.of();
		c.more = "";

		float want = MIN_TEXT;
		if (single) {
			c.title = c.items.get(0).name();
			c.sub = state;
			c.subReason = reason(c, c.items.get(0).modId());
			want = Math.max(want, width(c.sub, SUB_PX, false));
			for (String l : c.subReason) {
				want = Math.max(want, width(l, SUB_PX, false));
			}
		} else {
			c.title = state;
			c.sub = "";
			int shown = c.items.size() > MAX_ROWS ? MAX_ROWS - 1 : c.items.size();
			for (int i = 0; i < shown; i++) {
				Row r = new Row(c.items.get(i).modId(), fit(c.items.get(i).name(), NAME_PX, false));
				r.reason = reason(c, r.modId);
				r.height = 24 + r.reason.size() * SUB_LEAD;
				want = Math.max(want, width(r.name, NAME_PX, false));
				for (String l : r.reason) {
					want = Math.max(want, width(l, SUB_PX, false));
				}
				c.rows.add(r);
			}
			if (shown < c.items.size()) {
				c.more = Text.translatable("lumilib.server.notice.more", c.items.size() - shown).getString();
			}
		}
		c.title = fit(c.title, TITLE_PX, true);
		want = Math.max(want, width(c.title, TITLE_PX, true));

		c.w = PAD + TILE + TILE_GAP + (int) Math.ceil(Math.min(MAX_TEXT, want)) + PAD + 3;
		int h = PAD + Math.max(TILE, single ? headBlock(c) : 0);
		if (!single) {
			h += 6;
			for (Row r : c.rows) {
				h += r.height;
			}
			h += c.more.isEmpty() ? 0 : 20;
			h -= 1;
		}
		// Luft, Balken, Luft.
		c.h = h + 11 + 2 + 9;
	}

	/** Hoehe von Titel, Zustand und Grund, wenn es nur eine Mod ist. */
	private static int headBlock(Card c) {
		return 11 + 17 + c.subReason.size() * SUB_LEAD;
	}

	private static List<String> reason(Card c, String modId) {
		String r = !c.off ? "" : previewing
			? ("shadowtweaks".equals(modId) ? Text.translatable("lumilib.server.notice.example").getString() : "")
			: ServerRules.reason(modId);
		if (r.isBlank()) {
			return List.of();
		}
		// Hoechstens zwei Zeilen: Es ist eine Meldung, kein Regelwerk.
		List<String> out = new ArrayList<>();
		StringBuilder line = new StringBuilder();
		for (String word : r.split(" ")) {
			String next = line.isEmpty() ? word : line + " " + word;
			if (line.isEmpty() || width(next, SUB_PX, false) <= MAX_TEXT) {
				line.setLength(0);
				line.append(next);
				continue;
			}
			out.add(line.toString());
			line.setLength(0);
			line.append(word);
		}
		out.add(line.toString());
		if (out.size() > 2) {
			String rest = String.join(" ", out.subList(1, out.size()));
			out = new ArrayList<>(List.of(out.get(0), rest));
		}
		out.replaceAll(l -> fit(l, SUB_PX, false));
		return out;
	}

	// ------------------------------------------------------------------
	// Zeichnen
	// ------------------------------------------------------------------

	/** Bildschirmpunkte je Einheit. */
	private static float unit(Window win) {
		float base = win.getFramebufferHeight() / 1080.0F;
		// Fenster mit Titelleiste sind ein paar Punkte niedriger als 1080.
		// Auf ganze Punkte gerundet bleiben Kanten scharf.
		if (Math.abs(base - Math.round(base)) < 0.15F) {
			base = Math.round(base);
		}
		float step = switch (LumiLib.cfg.guiScale) {
			case 1 -> 0.85F;
			case 3 -> 1.15F;
			case 4 -> 1.3F;
			default -> 1.0F;
		};
		return Math.max(0.75F, base * step);
	}

	private static DrawContext queuedCtx;
	private static int queuedSlots;

	/** Aus ToastManager.draw gerufen: In diesem Bild sind Meldungen erlaubt. */
	public static void queue(DrawContext ctx, int occupiedSlots) {
		queuedCtx = ctx;
		queuedSlots = occupiedSlots;
	}

	/** Ganz am Ende des Bilds, ueber allem anderen. */
	public static void drawQueued() {
		DrawContext ctx = queuedCtx;
		queuedCtx = null;
		if (ctx != null) {
			draw(ctx, queuedSlots);
		}
	}

	/**
	 * @param occupiedSlots wie viele 32-Pixel-Plaetze Minecrafts Toasts oben
	 *                      rechts belegen
	 */
	private static void draw(DrawContext ctx, int occupiedSlots) {
		if (OFF.items.isEmpty() && ON.items.isEmpty()) {
			return;
		}
		long now = Anim.now();
		// Waehrend die Welt noch laedt, laeuft die Zeit nicht: Sonst ist die
		// Meldung auf einem langsamen Server vorbei, bevor man etwas sieht.
		if (MinecraftClient.getInstance().currentScreen instanceof LevelLoadingScreen) {
			hideAt += now - startAt;
			OFF.shownAt = ON.shownAt = startAt = now;
			return;
		}
		// Im LumiLib-Menue steht dasselbe an den Karten, und die Meldung laege
		// genau auf dem Schliessen-Knopf. Nur die Vorschau zeigt sich dort.
		if (!previewing && MinecraftClient.getInstance().currentScreen instanceof LumiHubScreen) {
			return;
		}
		if (now >= hideAt + (Anim.enabled() ? SLIDE_MS : 0)) {
			OFF.items.clear();
			ON.items.clear();
			top = -1.0F;
			return;
		}
		if (dirty) {
			layout(OFF);
			layout(ON);
			dirty = false;
		}

		MinecraftClient mc = MinecraftClient.getInstance();
		Window win = mc.getWindow();
		int gui = Math.max(1, win.getScaleFactor());
		float u = unit(win);
		int screenW = Math.round(win.getFramebufferWidth() / u);
		int screenH = Math.round(win.getFramebufferHeight() / u);

		int corner = LumiLib.cfg.noticeCorner;
		boolean left = corner == 0 || corner == 2;
		boolean bottom = corner >= 2;

		// Was in der Ecke schon steht: Minecrafts Toasts oder der Chat.
		float busy = 0.0F;
		if (corner == 1) {
			busy = occupiedSlots * 32.0F * gui / u;
		} else if (corner == 2 && mc.world != null) {
			boolean chat = mc.currentScreen instanceof ChatScreen;
			double open = (chat ? mc.options.getChatHeightFocused() : mc.options.getChatHeightUnfocused()).getValue();
			busy = (float) ((40 + ChatHud.getHeight(open) * mc.options.getChatScale().getValue()) * gui / u);
		}
		top = top < 0.0F ? busy : top + (busy - top) * 0.2F;

		// Ueber allem zeichnen, was schon auf dem Schirm ist.
		ctx.createNewRootLayer();
		ScreenRect oldClip = Sdf.clip();
		Sdf.clip(null);
		var pose = ctx.getMatrices();
		pose.pushMatrix();
		pose.scale(u / gui, u / gui);
		try {
			int edge = Math.round(top) + (busy > 0.0F ? 8 : MARGIN);
			float out = now < hideAt ? 0.0F : Anim.easeIn(Anim.progress(hideAt, SLIDE_MS));
			for (Card c : new Card[] {OFF, ON}) {
				if (c.items.isEmpty()) {
					continue;
				}
				float shown = Anim.easeOut(Anim.progress(c.shownAt, SLIDE_MS)) * (1.0F - out);
				int x = left ? MARGIN : screenW - MARGIN - c.w;
				int y = bottom ? screenH - edge - c.h : edge;
				pose.pushMatrix();
				pose.translate((left ? -1 : 1) * (1.0F - shown) * 28.0F, 0.0F);
				drawCard(ctx, c, x, y, shown, now);
				pose.popMatrix();
				edge += c.h + GAP;
			}
		} finally {
			pose.popMatrix();
			Sdf.clip(oldClip);
		}
	}

	private static void drawCard(DrawContext ctx, Card c, int x, int y, float a, long now) {
		int accent = c.off ? Theme.TOGGLE_ON : LumiHubScreen.pal(0xFF5FD08A);
		int onAccent = c.off ? Theme.onAccent() : (Theme.isDark() ? 0xFF0E1A13 : 0xFFFFFFFF);
		int text = LumiHubScreen.pal(0xFFF1F3F7);
		int body = LumiHubScreen.pal(0xFFC9CED8);
		int muted = LumiHubScreen.pal(0xFF8C94A1);

		Surface.shadowPanel(ctx, x, y, c.w, c.h, 14, 5,
			Anim.alpha(Theme.isDark() ? 0x66000000 : 0x38000000, a));
		flat(ctx, x, y, c.w, c.h, RADIUS, Anim.alpha(LumiHubScreen.pal(0xFF262A32), a));
		flat(ctx, x + 1, y + 1, c.w - 2, c.h - 2, RADIUS - 1, Anim.alpha(LumiHubScreen.pal(0xFF14171C), a));

		// Kopf: Schloss im Akzentfeld, daneben Titel.
		int ix = x + PAD;
		int iy = y + PAD;
		int tx = ix + TILE + TILE_GAP;
		flat(ctx, ix, iy, TILE, TILE, 8, Anim.alpha(accent, a));
		icon(ctx, c.off ? "lock" : "lock_open", ix + (TILE - 14) / 2.0F, iy + (TILE - 14) / 2.0F, 14, Anim.alpha(onAccent, a));

		if (c.sub.isEmpty()) {
			txt(ctx, c.title, tx, iy + (TILE - cap(TITLE_PX, true)) / 2.0F, TITLE_PX, Anim.alpha(text, a), true);
		} else {
			// Titel und Zustand als Block mittig zum Feld; der Grund haengt darunter.
			float block = 17 + cap(SUB_PX, false);
			float ty = iy + (TILE - block) / 2.0F;
			txt(ctx, c.title, tx, ty, TITLE_PX, Anim.alpha(text, a), true);
			txt(ctx, c.sub, tx, ty + 17, SUB_PX, Anim.alpha(c.subReason.isEmpty() ? muted : body, a), false);
			for (int i = 0; i < c.subReason.size(); i++) {
				txt(ctx, c.subReason.get(i), tx, ty + 17 + SUB_LEAD * (i + 1), SUB_PX, Anim.alpha(muted, a), false);
			}
		}

		// Liste: Zeichen in der Flucht des Schlosses, Namen in der des Titels.
		int ry = iy + TILE + 6;
		for (Row r : c.rows) {
			float mid = ry + 12;
			modGlyph(ctx, r.modId, ix + (TILE - GLYPH) / 2.0F, mid - GLYPH / 2.0F, Anim.alpha(muted, a), a);
			float nameTop = mid - cap(NAME_PX, false) / 2.0F;
			txt(ctx, r.name, tx, nameTop, NAME_PX, Anim.alpha(body, a), false);
			for (int i = 0; i < r.reason.size(); i++) {
				txt(ctx, r.reason.get(i), tx, nameTop + 16 + i * SUB_LEAD, SUB_PX, Anim.alpha(muted, a), false);
			}
			ry += r.height;
		}
		if (!c.more.isEmpty()) {
			txt(ctx, c.more, tx, ry + 10 - cap(SUB_PX, false) / 2.0F, SUB_PX, Anim.alpha(muted, a), false);
		}

		// Restzeit als feiner Balken in der Akzentfarbe.
		int bw = c.w - PAD * 2;
		int by = y + c.h - 9 - 2;
		float left = hideAt <= startAt ? 0.0F
			: Math.max(0.0F, Math.min(1.0F, (hideAt - now) / (float) (hideAt - startAt)));
		flat(ctx, ix, by, bw, 2, 1, Anim.alpha(LumiHubScreen.pal(0xFF22262D), a));
		int filled = Math.round(bw * left);
		if (filled > 0) {
			flat(ctx, ix, by, filled, 2, 1, Anim.alpha(accent, a));
		}
	}

	/** Zeichen der eigenen Mods aus dem Icon-Atlas, sonst das Bild der Mod. */
	private static void modGlyph(DrawContext ctx, String modId, float x, float y, int argb, float a) {
		// Die Zeichen der Mods haben rundherum Luft, deshalb groesser gezogen.
		float grow = (MOD_GLYPH - GLYPH) / 2.0F;
		if (SdfIcons.draw(ctx, "mod_" + modId, x - grow, y - grow, MOD_GLYPH, argb)) {
			return;
		}
		Identifier tex = ModIcons.get(modId);
		if (tex == null) {
			icon(ctx, "package", x, y, GLYPH, argb);
			return;
		}
		int white = Anim.alpha(0xFFFFFFFF, a);
		if (!Sdf.roundedTexture(ctx, tex, Math.round(x), Math.round(y), GLYPH, GLYPH, 4, white)) {
			ctx.drawTexture(RenderPipelines.GUI_TEXTURED, tex, Math.round(x), Math.round(y),
				0.0F, 0.0F, GLYPH, GLYPH, GLYPH, GLYPH, white);
		}
	}

	private static void icon(DrawContext ctx, String name, float x, float y, int size, int argb) {
		SdfIcons.draw(ctx, name, x, y, size, argb);
	}

	private static void flat(DrawContext ctx, int x, int y, int w, int h, int r, int argb) {
		if (!Sdf.roundedRect(ctx, Sdf.Style.FLAT, x, y, w, h, r, argb)) {
			Draw.roundedRect(ctx, x, y, w, h, r, argb);
		}
	}

	/** Text mit der Oberkante der Grossbuchstaben bei top. */
	private static void txt(DrawContext ctx, String s, float x, float top, float px, int argb, boolean bold) {
		// drawTop erwartet die Kante des Abstandsfelds, die liegt etwas hoeher.
		SdfFont f = SdfText.font(bold);
		if (f != null) {
			top -= f.inkTopOffset(px);
		}
		if (!SdfText.drawTop(ctx, s, x, top, px, argb, bold)) {
			ctx.drawText(MinecraftClient.getInstance().textRenderer, s, Math.round(x), Math.round(top), argb, false);
		}
	}

	private static float width(String s, float px, boolean bold) {
		float w = SdfText.width(s, px, bold);
		return w >= 0.0F ? w : MinecraftClient.getInstance().textRenderer.getWidth(s);
	}

	private static float cap(float px, boolean bold) {
		SdfFont f = SdfText.font(bold);
		return f == null ? 7.0F : f.capInk(px);
	}

	/** Zu lang? Dann mit Auslassungspunkten auf die Textbreite kuerzen. */
	private static String fit(String s, float px, boolean bold) {
		if (width(s, px, bold) <= MAX_TEXT) {
			return s;
		}
		int n = s.length();
		while (n > 1 && width(s.substring(0, n).stripTrailing() + "\u2026", px, bold) > MAX_TEXT) {
			n--;
		}
		return s.substring(0, n).stripTrailing() + "\u2026";
	}
}
