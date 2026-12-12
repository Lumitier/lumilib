package com.lumitier.lumilib.client;

import com.lumitier.lumilib.client.gpu.Sdf;
import com.lumitier.lumilib.client.gpu.SdfIcons;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import static com.lumitier.lumilib.LumiLib.MOD_ID;

/**
 * Flaechen des Hubs - gezeichnet als GUI-Sprites, nicht als Rechtecke.
 *
 * WARUM NICHT DrawContext.fill:
 * fill() kennt nur Rechtecke. Abgerundete Ecken entstehen dort als
 * Treppenstufen und ein weicher Schatten ist gar nicht moeglich. Genau diese
 * harten Kanten sind der Grund, warum eine selbstgezeichnete Oberflaeche
 * billig aussieht - nicht die Farbwahl.
 *
 * Die Sprites liegen unter assets/lumilib/textures/gui/sprites/ und bringen
 * je eine .mcmeta mit Nine-Slice-Angaben mit, genau wie Vanillas Knopf:
 *
 *     { "gui": { "scaling": { "type": "nine_slice", "width": .., "height": .., "border": .. } } }
 *
 * Minecraft skaliert dabei nur die Mitte und laesst den Rahmen unangetastet.
 * Der Eckradius bleibt also in Pixeln fest - deshalb gibt es drei Groessen
 * statt einer skalierbaren.
 *
 * Alle Sprites sind WEISS mit geglaettetem Alphakanal. Die Farbe kommt zur
 * Laufzeit ueber den letzten Parameter von drawGuiTexture, dadurch reicht
 * eine Textur fuer Fenster, Sidebar, Karten und Hover.
 */
public final class Surface {

	private Surface() {}

	// GUI-Sprites werden ohne "textures/gui/sprites/" und ohne ".png" angesprochen.
	private static final Identifier LG     = Identifier.fromNamespaceAndPath(MOD_ID, "surface_lg");
	private static final Identifier MD     = Identifier.fromNamespaceAndPath(MOD_ID, "surface_md");
	private static final Identifier SM     = Identifier.fromNamespaceAndPath(MOD_ID, "surface_sm");
	private static final Identifier SHADOW_LG = Identifier.fromNamespaceAndPath(MOD_ID, "shadow_lg");
	private static final Identifier SHADOW_SM = Identifier.fromNamespaceAndPath(MOD_ID, "shadow_sm");
	private static final Identifier RIM_LG = Identifier.fromNamespaceAndPath(MOD_ID, "rim_lg");
	private static final Identifier RIM_MD = Identifier.fromNamespaceAndPath(MOD_ID, "rim_md");
	private static final Identifier BEVEL_LG = Identifier.fromNamespaceAndPath(MOD_ID, "bevel_lg");
	private static final Identifier BEVEL_MD = Identifier.fromNamespaceAndPath(MOD_ID, "bevel_md");
	private static final Identifier INNER_LG = Identifier.fromNamespaceAndPath(MOD_ID, "inner_lg");
	private static final Identifier INNER_MD = Identifier.fromNamespaceAndPath(MOD_ID, "inner_md");
	private static final Identifier GLARE_LG = Identifier.fromNamespaceAndPath(MOD_ID, "glare_lg");
	private static final Identifier GLARE_MD = Identifier.fromNamespaceAndPath(MOD_ID, "glare_md");

	private static void sprite(GuiGraphicsExtractor ctx, Identifier id, int x, int y, int w, int h, int argb) {
		if (w <= 0 || h <= 0) {
			return;
		}
		ctx.blitSprite(RenderPipelines.GUI_TEXTURED, id, x, y, w, h, argb);
	}

	/**
	 * Das Fenster als EINE Glasflaeche - Fuellung, Innenschatten, Fase und
	 * Lichtkante in einem Zug.
	 *
	 * Vorher waren das vier Zeichenaufrufe mit vier PNGs, von denen jedes
	 * bei anderer Fenstergroesse anders gedehnt wurde. Der Shader leitet
	 * alle vier aus derselben Abstandsfunktion ab, also sitzen sie immer
	 * zueinander passend.
	 *
	 * @return false, wenn der Shaderweg nicht geht - dann muss der
	 *         Aufrufer die vier Sprites einzeln zeichnen
	 */
	/**
	 * Glas mit echter Brechung - der Hintergrund wird am Rand verbogen.
	 *
	 * Nur fuer das grosse Panel ueber der Welt. Flaechen AUF dem Panel
	 * wuerden dieselbe Kopie brechen, also die Welt statt das Panel
	 * darunter - das saehe an der Panelkante falsch aus. Die bekommen
	 * weiter glassCard.
	 *
	 * @return false, wenn keine Bildschirmkopie da ist; dann faellt der
	 *         Aufrufer auf glassPanel zurueck
	 */
	public static boolean refractPanel(GuiGraphicsExtractor ctx, int x, int y, int w, int h,
	                                   int argb) {
		// Eigene, duennere Toenung - siehe Theme.GLASS_TINT.
		return Sdf.glass(ctx, x, y, w, h, 9, Theme.GLASS_TINT);
	}

	public static boolean glassPanel(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		return Sdf.roundedRect(ctx, Sdf.Style.PANEL, x, y, w, h, 9, argb);
	}

	/**
	 * Karte oder Sidebar als EINE Glasflaeche.
	 *
	 * Ersetzt die Folge card + innerCard + bevelCard + rimCard. Die alte
	 * Folge hatte eine sichtbare Naht auf halber Hoehe: die Fase wurde in
	 * zwei Durchgaengen mit Beschnitt gezeichnet, oben hell, unten dunkel.
	 * Gemessen war das ein Sprung von 21 Helligkeitsstufen mitten in der
	 * Kante. Der Shader kennt die Richtung der Kante an jeder Stelle und
	 * braucht den Trick nicht.
	 *
	 * @return false, wenn der Shaderweg nicht geht
	 */
	public static boolean glassCard(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		// Polyfrost-Stil: flache Karte mit feinem, hellerem Rand statt
		// Glas mit Fase. Die Fuellung wird mit dem Fenstergrund verrechnet
		// und DECKEND gezeichnet - sonst schiene der Rand durch.
		// Dieselben Farben wie die Mod-Karten im LumiLib-Menue, damit
		// Uebersicht und Einstellungen aus einem Guss sind.
		int fill = Theme.isDark() ? 0xFF1A1E24 : 0xFFFFFFFF;
		int border = Theme.isDark() ? 0xFF242931 : 0xFFE3E6EB;
		if (!Sdf.roundedRect(ctx, Sdf.Style.FLAT, x, y, w, h, 10, border)) {
			return false;
		}
		Sdf.roundedRect(ctx, Sdf.Style.FLAT, x + 1, y + 1, w - 2, h - 2, 9, fill);
		return true;
	}

	/** Farbe a ueber deckendem Grund b, Ergebnis deckend. */
	static int over(int a, int b) {
		float al = ((a >>> 24) & 0xFF) / 255.0F;
		int r = Math.round(((a >> 16) & 0xFF) * al + ((b >> 16) & 0xFF) * (1 - al));
		int g = Math.round(((a >> 8) & 0xFF) * al + ((b >> 8) & 0xFF) * (1 - al));
		int bl = Math.round((a & 0xFF) * al + (b & 0xFF) * (1 - al));
		return 0xFF000000 | (r << 16) | (g << 8) | bl;
	}

	/** Grosse Flaeche, grosser Radius - nur die Fuellung, als Sprite. */
	public static void panel(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		sprite(ctx, LG, x, y, w, h, argb);
	}

	/** Mittlere Flaeche - Sidebar und Karten. */
	public static void card(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		sprite(ctx, MD, x, y, w, h, argb);
	}

	/** Kleine Flaeche - Zeilen, Hover, Pillen. */
	public static void row(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		sprite(ctx, SM, x, y, w, h, argb);
	}

	/**
	 * Lichtkante des Fensters. Oben hell, unten zurueckgenommen - das
	 * Gefaelle entsteht durch zwei Durchgaenge, nicht durch die Textur.
	 */
	public static void rimPanel(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		splitTone(ctx, RIM_LG, x, y, w, h, argb, dim(argb, 0.45F));
	}

	/** Alphawert eines ARGB abschwaechen. */
	private static int dim(int argb, float factor) {
		int a = Math.round(((argb >>> 24) & 0xFF) * factor);
		return (a << 24) | (argb & 0x00FFFFFF);
	}

	/** Lichtkante einer Karte. */
	public static void rimCard(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		splitTone(ctx, RIM_MD, x, y, w, h, argb, dim(argb, 0.45F));
	}

	/**
	 * Schlagschatten UNTER einer Flaeche.
	 *
	 * Wird nach allen Seiten um spread ausgeweitet und zusaetzlich um
	 * offsetY nach unten geschoben - Licht faellt von oben, also liegt der
	 * Schatten unterhalb. Vor der Flaeche zeichnen, nicht danach.
	 */
	public static void shadowPanel(GuiGraphicsExtractor ctx, int x, int y, int w, int h,
	                               int spread, int offsetY, int argb) {
		sprite(ctx, SHADOW_LG, x - spread, y - spread + offsetY,
			w + spread * 2, h + spread * 2, argb);
	}

	/** Schlagschatten unter einer Karte. */
	public static void shadowCard(GuiGraphicsExtractor ctx, int x, int y, int w, int h,
	                              int spread, int offsetY, int argb) {
		sprite(ctx, SHADOW_SM, x - spread, y - spread + offsetY,
			w + spread * 2, h + spread * 2, argb);
	}

	// ------------------------------------------------------------------
	// Glas: Fase, Innenschatten, Glanz
	//
	// Diese drei erzeugen den Eindruck einer DICKEN Scheibe. Ohne sie liest
	// das Auge auch eine perfekt durchsichtige Flaeche als aufgeklebtes
	// Papier - Durchsicht allein macht noch kein Glas.
	//
	// Nach der Flaeche und VOR der aeusseren Lichtkante zeichnen.
	// ------------------------------------------------------------------

	/**
	 * Fase des Fensters: helle Bahn innen an der Oberkante, dunkle an der
	 * Unterkante. Genau dieses Gefaelle liest das Auge als Materialdicke.
	 */
	public static void bevelPanel(GuiGraphicsExtractor ctx, int x, int y, int w, int h,
	                              int lightArgb, int darkArgb) {
		splitTone(ctx, BEVEL_LG, x, y, w, h, lightArgb, darkArgb);
	}

	/** Fase einer Karte. */
	public static void bevelCard(GuiGraphicsExtractor ctx, int x, int y, int w, int h,
	                             int lightArgb, int darkArgb) {
		splitTone(ctx, BEVEL_MD, x, y, w, h, lightArgb, darkArgb);
	}

	/**
	 * Zeichnet dasselbe Sprite zweimal - obere Haelfte in der einen Farbe,
	 * untere in der anderen.
	 *
	 * WARUM NICHT EINE VERLAUFSTEXTUR:
	 * Minecraft KACHELT beim Nine-Slice die Randstreifen, es streckt sie
	 * nicht. Bei einer 36er Textur mit Rand 12 ist der linke Randstreifen
	 * 12 Pixel hoch und wiederholt sich ueber die gesamte Fensterhoehe.
	 * Eine Textur mit Verlauf von oben nach unten faengt bei jeder Kachel
	 * von vorn an - das ergab die sichtbaren Streifen am Fensterrand.
	 *
	 * Gleichmaessige Ringe lassen sich dagegen beliebig kacheln. Das
	 * Gefaelle entsteht hier, nicht in der Textur.
	 *
	 * Beschnitte verschachteln sich korrekt: ScissorStack.push verschneidet
	 * mit dem vorherigen Rechteck, der Kartenbeschnitt bleibt also erhalten.
	 */
	private static void splitTone(GuiGraphicsExtractor ctx, Identifier id,
	                              int x, int y, int w, int h,
	                              int topArgb, int bottomArgb) {
		int mid = y + h / 2;
		ctx.enableScissor(x, y, x + w, mid);
		sprite(ctx, id, x, y, w, h, topArgb);
		ctx.disableScissor();

		ctx.enableScissor(x, mid, x + w, y + h);
		sprite(ctx, id, x, y, w, h, bottomArgb);
		ctx.disableScissor();
	}

	/** Dunkler Saum ganz innen - setzt die Flaeche vom Hintergrund ab. */
	public static void innerPanel(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		sprite(ctx, INNER_LG, x, y, w, h, argb);
	}

	public static void innerCard(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		sprite(ctx, INNER_MD, x, y, w, h, argb);
	}

	/**
	 * Beliebiges Sprite als Symbol, eingefaerbt. Fuer Lupe, Statuspunkte und
	 * Mod-Icons. Die betreffenden Sprites tragen "stretch" statt Nine-Slice,
	 * werden also als Ganzes skaliert - bei einem Symbol ist genau das
	 * richtig, ein gekachelter Rand waere Unsinn.
	 */
	/**
	 * Ein kleines Zeichen.
	 *
	 * Erst wird im Abstandsfeld-Atlas nachgesehen - dort liegen die
	 * Lucide-Zeichen, und daraus wird die Kante in der Zielgroesse
	 * gerechnet. Nur was dort fehlt (Mod-Icons, Platzhalter), geht noch
	 * als Sprite durch.
	 *
	 * Der Name im Atlas ist der Pfad der Kennung: aus
	 * lumilib:search wird "search". Damit mussten die Aufrufstellen
	 * nicht angefasst werden.
	 */
	public static void icon(GuiGraphicsExtractor ctx, Identifier id, int x, int y, int size, int argb) {
		if (id.getNamespace().equals(MOD_ID)
			&& SdfIcons.draw(ctx, id.getPath(), x, y, size, argb)) {
			return;
		}
		sprite(ctx, id, x, y, size, size, argb);
	}

	/** Duenner Umriss fuer Eingabefelder. */
	public static void rowOutline(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		sprite(ctx, SM, x, y, w, h, argb);
	}

	/** Diagonale Glanzbahn - eine Scheibe spiegelt, eine Farbflaeche nicht. */
	public static void glarePanel(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		sprite(ctx, GLARE_LG, x, y, w, h, argb);
	}

	public static void glareCard(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int argb) {
		sprite(ctx, GLARE_MD, x, y, w, h, argb);
	}
}
