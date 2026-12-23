package com.lumitier.lumilib.api;

import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Die Einstellungen einer Mod, wie der Hub sie ZEICHNET.
 *
 * WOZU, obwohl es YACL schon gibt:
 * YACL baut einen eigenen Bildschirm. Wer dort etwas umstellen will, verlaesst
 * den Hub, sieht eine fremde Oberflaeche und kommt ueber Escape zurueck. Das
 * ist ein Bruch mitten in der Benutzung. Hier wird stattdessen BESCHRIEBEN,
 * was es gibt - gezeichnet wird es vom Hub selbst, mit denselben Flaechen,
 * Schriften und Abstaenden wie alles andere.
 *
 * YACL bleibt als Rueckfallebene. Eine Mod, die nur einen YACL-Bildschirm
 * anmeldet, bekommt weiterhin ihren Knopf.
 *
 * SO SIEHT DIE BENUTZUNG AUS - mehr ist es nicht:
 *
 *     SettingsPage.builder("deinemod")
 *         .section("general")
 *             .toggle("show_hud", () -> cfg.showHud, v -> cfg.showHud = v)
 *             .toggle("play_sound", () -> cfg.sound, v -> cfg.sound = v)
 *         .section("advanced")
 *             .action("reset_all", () -> cfg.resetAll())
 *         .save(DeineMod::save)
 *         .build();
 *
 * DIE TEXTE STEHEN NICHT HIER, sondern in der Sprachdatei. Aus Mod-Kennung
 * und Options-Kennung werden die Schluessel gebaut:
 *
 *     &lt;modId&gt;.group.&lt;id&gt;        Ueberschrift eines Abschnitts
 *     &lt;modId&gt;.option.&lt;id&gt;       Beschriftung einer Zeile
 *     &lt;modId&gt;.option.&lt;id&gt;.desc  zweite Zeile darunter, FREIWILLIG
 *
 * Fehlt der .desc-Schluessel, bleibt die zweite Zeile weg und die Zeile wird
 * entsprechend flacher. Das ist genau dasselbe Muster wie in Options, damit
 * eine Mod ihre Sprachdateien nicht anfassen muss, wenn sie von YACL
 * hierher wechselt.
 *
 * ACHTUNG - OEFFENTLICHE API: nur hinzufuegen, nie entfernen oder aendern.
 */
public final class SettingsPage {

	private final List<Section> sections;
	private final @Nullable Runnable save;
	private final Map<Row, Reset> resets;
	private final @Nullable IntSupplier refresh;
	private final @Nullable Supplier<net.minecraft.entity.LivingEntity> preview;
	private final boolean previewPlayer;
	private final @Nullable String previewName;

	private SettingsPage(List<Section> sections, @Nullable Runnable save,
	                     Map<Row, Reset> resets, @Nullable IntSupplier refresh,
	                     @Nullable Supplier<net.minecraft.entity.LivingEntity> preview,
	                     boolean previewPlayer, @Nullable String previewName) {
		this.sections = List.copyOf(sections);
		this.save = save;
		this.resets = resets;
		this.refresh = refresh;
		this.preview = preview;
		this.previewPlayer = previewPlayer;
		this.previewName = previewName;
	}

	/**
	 * Welcher Spieler in der Vorschau steht, wenn er nicht geladen ist -
	 * null fuer einen selbst. Siehe Builder.previewPlayer(String).
	 * Seit LumiLib 2.1.0.
	 */
	public @Nullable String previewPlayerName() {
		return previewName;
	}

	/**
	 * Zeigt die Vorschau den eigenen Spieler? Dann zeichnet der Hub ihn
	 * auch ohne Welt (Hauptmenue) - mit dem eigenen Skin, nur eben ohne
	 * Ruestung und Gegenstaende, weil es ohne Welt keine gibt.
	 * Seit LumiLib 2.1.0.
	 */
	public boolean previewsPlayer() {
		return previewPlayer;
	}

	/**
	 * Hat diese Seite eine Vorschau? Dann zeichnet der Hub rechts neben den
	 * Einstellungen eine Figur, die beim Rollen stehen bleibt.
	 * Seit LumiLib 2.1.0.
	 */
	public boolean hasPreview() {
		return preview != null;
	}

	/**
	 * Was die Vorschau zeigen soll - oder null, wenn gerade nichts da ist
	 * (keine Welt geladen, Spieler nicht in der Naehe). Der Hub zeigt dann
	 * einen Hinweis statt der Figur. Wird in jedem Bild abgefragt.
	 * Seit LumiLib 2.1.0.
	 */
	public @Nullable net.minecraft.entity.LivingEntity previewEntity() {
		if (preview == null) {
			return null;
		}
		try {
			return preview.get();
		} catch (Throwable t) {
			// Eine Mod, deren Vorschau umfaellt, soll den Hub nicht
			// mitreissen - dann eben der Hinweis.
			return null;
		}
	}

	/**
	 * Stand, mit dem diese Seite gebaut wurde - oder 0 ohne refreshWhen.
	 * Der Hub vergleicht ihn in jedem Bild mit dem aktuellen Wert und baut
	 * die Seite neu, sobald er sich aendert. Seit LumiLib 1.3.2.
	 */
	public int refreshKey() {
		return refresh == null ? 0 : refresh.getAsInt();
	}

	public List<Section> sections() {
		return sections;
	}

	// ------------------------------------------------------------------
	// Zuruecksetzen
	//
	// WARUM NICHT ALS FELD IN Toggle, Slider UND Colour:
	// Das waere eine neue Komponente in drei Records gewesen - und damit ein
	// neuer kanonischer Konstruktor. Jede Mod, die gegen eine aeltere Fassung
	// gebaut wurde, haette beim Start einen NoSuchMethodError bekommen. Die
	// Standardwerte liegen deshalb NEBEN den Zeilen, in einer Zuordnung, und
	// die Records bleiben Byte fuer Byte, wie sie waren.
	//
	// IdentityHashMap, nicht HashMap: Records vergleichen sich ueber ihre
	// Inhalte. Zwei Schalter mit gleicher Beschriftung und gleichem Getter
	// waeren damit DERSELBE Schluessel, und der zweite wuerde den
	// Standardwert des ersten zurueckschreiben.
	// ------------------------------------------------------------------

	/** Standardwert einer Zeile: wie man ihn setzt, und ob er schon gilt. */
	private record Reset(Runnable apply, BooleanSupplier atDefault) {}

	/** Hat diese Zeile ueberhaupt einen Standardwert? */
	public boolean canReset(@Nullable Row row) {
		return row != null && resets.containsKey(row);
	}

	/** Gibt es irgendwo auf der Seite etwas zum Zuruecksetzen? */
	public boolean canResetAny() {
		return !resets.isEmpty();
	}

	/**
	 * Steht die Zeile schon auf ihrem Standardwert?
	 *
	 * Zeilen ohne Standardwert gelten als "steht schon richtig" - so muss
	 * der Hub nicht zwei Fragen stellen, um zu wissen, ob der Knopf
	 * abgeblendet gehoert.
	 */
	public boolean isDefault(@Nullable Row row) {
		Reset r = row == null ? null : resets.get(row);
		return r == null || r.atDefault().getAsBoolean();
	}

	/** Setzt die Zeile zurueck und speichert. @return true, wenn etwas geschah */
	public boolean reset(@Nullable Row row) {
		Reset r = row == null ? null : resets.get(row);
		if (r == null || r.atDefault().getAsBoolean()) {
			return false;
		}
		r.apply().run();
		saveNow();
		return true;
	}

	/** Alles auf Standard - einmal gespeichert, nicht pro Zeile. */
	public boolean resetAll() {
		boolean any = false;
		for (Reset r : resets.values()) {
			if (!r.atDefault().getAsBoolean()) {
				r.apply().run();
				any = true;
			}
		}
		if (any) {
			saveNow();
		}
		return any;
	}

	/**
	 * Wird nach JEDER Aenderung gerufen.
	 *
	 * Nicht erst beim Verlassen: Der Hub hat keinen "Fertig"-Knopf, und ein
	 * Absturz oder ein Alt+F4 wuerde die Aenderung sonst verschlucken. Die
	 * Mengen sind winzig, das Schreiben kostet nichts.
	 */
	public void saveNow() {
		if (save != null) {
			save.run();
		}
	}

	/** Ein Abschnitt mit Ueberschrift. */
	public record Section(Text title, List<Row> rows) {}

	/**
	 * Eine Zeile.
	 *
	 * BEWUSST KEIN sealed interface: Kaeme spaeter eine Bauform dazu, wuerde
	 * jedes vollstaendige switch in fremdem Code brechen. Der Hub prueft mit
	 * instanceof und zeichnet, was er kennt.
	 */
	public interface Row {
		Text label();

		@Nullable Text description();
	}

	/** Ja/Nein-Schalter. */
	public record Toggle(Text label, @Nullable Text description,
	                     BooleanSupplier getter, Consumer<Boolean> setter)
		implements Row {}

	/**
	 * Eine von mehreren festen Moeglichkeiten (z. B. Sprache: Spiel /
	 * English / Deutsch). Rechts steht die aktuelle, ein Klick nimmt die
	 * naechste.
	 *
	 * Fuer zwei Moeglichkeiten gibt es Toggle, fuer Zahlen Slider - Choice
	 * ist fuer alles dazwischen, wo die Werte Namen haben.
	 */
	public record Choice(Text label, @Nullable Text description, List<Text> options,
	                     IntSupplier getter, IntConsumer setter)
		implements Row {

		/** Aktuelle Wahl, auf den gueltigen Bereich gebracht. */
		public int index() {
			int i = getter.getAsInt();
			return i < 0 || i >= options.size() ? 0 : i;
		}

		/** Weiter (+1) oder zurueck (-1), am Ende wieder von vorn. */
		public void step(int dir) {
			int n = options.size();
			setter.accept(((index() + dir) % n + n) % n);
		}
	}

	/**
	 * Kurzer Text, direkt in der Zeile eingetippt.
	 *
	 * Uebernommen wird mit Enter oder einem Klick daneben, Escape verwirft.
	 *
	 * @param id  eindeutig je Seite. Daran wird erkannt, welches Feld gerade
	 *            bearbeitet wird - die Zeile selbst kann waehrend des
	 *            Tippens neu gebaut werden.
	 * @param max hoechste Laenge in Zeichen
	 */
	public record TextInput(String id, Text label, @Nullable Text description, Text placeholder,
	                        int max, Supplier<String> getter, Consumer<String> setter)
		implements Row {}

	/** Zeile, die beim Klick etwas tut. Kein Schalter, kein Wert. */
	public record Action(Text label, @Nullable Text description, Runnable onClick)
		implements Row {}

	/**
	 * Zahlenwert zwischen zwei Grenzen.
	 *
	 * ALLES ALS double, auch fuer Ganzzahlen: Sonst braeuchte es zwei fast
	 * gleiche Bauformen, zwei Zeichenwege und zwei Trefferpruefungen. Das
	 * Feld integer sagt nur, wie der Wert ANGEZEIGT und gerundet wird.
	 */
	public record Slider(Text label, @Nullable Text description,
	                     double min, double max, double step, boolean integer,
	                     DoubleSupplier getter, DoubleConsumer setter)
		implements Row {

		/** Wert auf Schrittweite und Grenzen gebracht. */
		public double clamp(double v) {
			double c = Math.max(min, Math.min(max, v));
			if (step > 0.0) {
				c = min + Math.round((c - min) / step) * step;
				c = Math.max(min, Math.min(max, c));
			}
			return integer ? Math.round(c) : c;
		}

		/** Anteil von 0 bis 1 - fuer die Lage des Knopfes. */
		public double fraction() {
			return max <= min ? 0.0
				: Math.max(0.0, Math.min(1.0, (getter.getAsDouble() - min) / (max - min)));
		}
	}

	/**
	 * Farbe als ARGB-Ganzzahl.
	 *
	 * Ein Klick auf die Zeile oeffnet den Farbwaehler mit Farbrad,
	 * Helligkeit, Deckkraft, Hexwert und Pipette (siehe ColourPopup).
	 */
	public record Colour(Text label, @Nullable Text description,
	                     IntSupplier getter, IntConsumer setter)
		implements Row {

		private static final java.util.Set<Colour> OPAQUE =
			java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

		/**
		 * Markiert die Farbe als immer deckend: Der Waehler zeigt dann
		 * keinen Deckkraftbalken und der Hexwert nur #RRGGBB.
		 */
		public Colour opaque() {
			// Erst weg, dann hinein: Baut sich die Seite neu, ist die neue Zeile
			// der alten GLEICH, und die Menge behielte die alte als Schluessel.
			// Die wird aber bald aufgeraeumt - und mit ihr der Eintrag.
			OPAQUE.remove(this);
			OPAQUE.add(this);
			return this;
		}

		public static boolean isOpaque(Colour c) {
			return OPAQUE.contains(c);
		}

		/** Die vier Kanaele als gewoehnliche Regler. */
		public List<Slider> channels() {
			return List.of(
				channel("R", 16), channel("G", 8), channel("B", 0), channel("A", 24));
		}

		/**
		 * Ein Kanal.
		 *
		 * Gelesen und geschrieben wird IMMER die ganze Farbe - so kann
		 * kein Kanal einen veralteten Stand der anderen drei
		 * zurueckschreiben.
		 */
		private Slider channel(String name, int shift) {
			return new Slider(Text.literal(name), null, 0.0, 255.0, 1.0, true,
				() -> (getter.getAsInt() >> shift) & 0xFF,
				v -> {
					int whole = getter.getAsInt();
					int part = ((int) Math.round(v)) & 0xFF;
					setter.accept((whole & ~(0xFF << shift)) | (part << shift));
				});
		}
	}

	/**
	 * Reiner Text, kein Bedienelement.
	 *
	 * Fuer Hinweise, die nur unter einer Bedingung auftauchen - etwa
	 * "Minecrafts eigener Schatten-Schalter ist aus, die Mod tut gerade
	 * nichts". Ohne so eine Zeile sieht das nach einem Fehler aus.
	 */
	public record Note(Text label, @Nullable Text description, boolean warning)
		implements Row {}

	/**
	 * Eine Liste von Eintraegen, von denen jeder eine eigene Unterseite hat.
	 *
	 * WOFUER: Item Drop Tweaks stellt Groesse, Leuchten und Schatten JE ITEM
	 * ein. Das sind beliebig viele Eintraege mit je drei Werten - als flache
	 * Zeilen unbrauchbar.
	 *
	 * WARUM DIE EINTRAEGE AUS EINEM Supplier KOMMEN und nicht als feste
	 * Liste uebergeben werden: Hinzufuegen und Entfernen aendert sie
	 * waehrend die Seite offen ist. Eine Kopie waere ab dem ersten Klick
	 * veraltet, und die Mod muesste die ganze Seite neu bauen.
	 *
	 * WARUM EIN EINTRAG EINE GANZE SettingsPage TRAEGT und nicht nur eine
	 * Liste von Zeilen: Damit die Unterseite ALLES kann, was eine
	 * Hauptseite kann - und zwar wirklich alles, nicht nur das Zeichnen.
	 *
	 * Der erste Versuch gab eine List<Row> mit. Das sah sparsamer aus,
	 * hat aber das Zuruecksetzen verloren: Die Standardwerte stehen in
	 * einer Tabelle AM SEITENOBJEKT, befuellt vom Builder. Zeilen, die
	 * ausserhalb des Builders entstehen, kennt diese Tabelle nicht - also
	 * gab es keine Zuruecksetzen-Knoepfe, und zwar lautlos. Dasselbe haette
	 * fuer Abschnitte und Suche gegolten.
	 *
	 * Mit einer vollstaendigen Seite baut die Mod sie ganz normal ueber
	 * SettingsPage.builder(...), und der Hub zeichnet sie mit demselben
	 * Code wie jede andere.
	 *
	 * ALS Supplier, nicht als fertige Seite: Eine Seite zu bauen kostet
	 * mehr als eine Zeile, und die Eintraege werden bei jedem Bild neu
	 * abgefragt. So entsteht sie erst, wenn der Eintrag aufgeschlagen wird.
	 *
	 * ZUM ICON: ein ItemStack, weil das der einzige Weg ist, in Minecraft
	 * etwas zu zeigen, das wie ein Gegenstand aussieht - Bloecke haben eine
	 * Item-Form, also deckt es beides ab. null heisst: kein Bild, nur Text.
	 *
	 * @param entries  die Eintraege, bei jedem Bild neu abgefragt
	 * @param onAdd    was der Plus-Knopf tut; null blendet ihn aus. Die Mod
	 *                 entscheidet selbst, wie ausgewaehlt wird - fuer Items
	 *                 bietet LumiLib einen passenden Waehler an.
	 * @param onRemove bekommt die Nummer des Eintrags; null blendet die
	 *                 Minus-Knoepfe aus
	 * @param max      hoechstens so viele Eintraege; darueber ist Plus grau.
	 *                 0 oder weniger heisst: keine Grenze.
	 */
	public record ListRow(Text label, @Nullable Text description,
	                      Supplier<List<Entry>> entries,
	                      @Nullable Runnable onAdd,
	                      @Nullable IntConsumer onRemove,
	                      int max)
		implements Row {

		/**
		 * Ein Eintrag der Liste.
		 *
		 * ZWEI ARTEN VON EINTRAG, und genau eine davon gilt:
		 *
		 * Hat der Eintrag eine page, schlaegt ein Klick eine Unterseite auf.
		 * Das ist der Normalfall - ein Item mit mehreren Werten darunter.
		 *
		 * Hat er stattdessen ein onClick, fuehrt der Klick das aus und es
		 * bleibt, wo es ist. Das ist fuer Eintraege, hinter denen genau EIN
		 * Wert steckt: eine eigene Unterseite mit einer einzigen Zeile waere
		 * ein Klick zu viel. Stattdessen oeffnet die Mod ihr eigenes kleines
		 * Fenster - etwa den Verzauberungswaehler, der die Stufe gleich
		 * miterfragt.
		 *
		 * onClick hat Vorrang. Sind beide null, tut der Eintrag nichts;
		 * dann ist er reine Anzeige.
		 *
		 * ZWEI TEXTZEILEN: label oben, sub klein und blass darunter. Das sub
		 * ist fuer das, was einen Eintrag von einem gleichnamigen
		 * unterscheidet - bei Item Drop Tweaks die Verzauberungen. In EINER
		 * Zeile hinter dem Namen las sich das wie ein Satz und man sah
		 * nicht, wo der Name aufhoert.
		 *
		 * @param icon    Bild links; null heisst nur Text
		 * @param label   Beschriftung, erste Zeile
		 * @param sub     zweite Zeile, klein und blass; null heisst
		 *                einzeilig, dann sitzt das label mittig
		 * @param page    die Unterseite, erst beim Aufschlagen gebaut; null,
		 *                wenn es keine gibt
		 * @param muted   true zeichnet den Eintrag durchgestrichen und blass.
		 *                Fuer Eintraege, die gerade nicht wirken - etwa weil
		 *                ein anderer sie verdeckt. Sie bleiben anklickbar,
		 *                denn genau dort behebt man den Grund.
		 * @param onClick statt der Unterseite auszufuehren; null heisst
		 *                Unterseite
		 */
		public record Entry(@Nullable ItemStack icon, Text label, @Nullable Text sub,
		                    @Nullable Supplier<SettingsPage> page, boolean muted,
		                    @Nullable Runnable onClick) {

			public Entry(@Nullable ItemStack icon, Text label,
			             Supplier<SettingsPage> page, boolean muted) {
				this(icon, label, null, page, muted, null);
			}

			public Entry(@Nullable ItemStack icon, Text label,
			             Supplier<SettingsPage> page) {
				this(icon, label, null, page, false, null);
			}

			/** Zweizeiliger Eintrag mit Unterseite. */
			public static Entry of(@Nullable ItemStack icon, Text label,
			                       @Nullable Text sub,
			                       Supplier<SettingsPage> page, boolean muted) {
				return new Entry(icon, label, sub, page, muted, null);
			}

			/** Eintrag, der beim Klick etwas tut statt aufzuklappen. */
			public static Entry action(@Nullable ItemStack icon, Text label,
			                           Runnable onClick) {
				return new Entry(icon, label, null, null, false, onClick);
			}

			/** Zweizeiliger Eintrag, der beim Klick etwas tut. */
			public static Entry action(@Nullable ItemStack icon, Text label,
			                           @Nullable Text sub, Runnable onClick) {
				return new Entry(icon, label, sub, null, false, onClick);
			}
		}

		/** Darf noch einer dazu? */
		public boolean canAdd() {
			return onAdd != null && (max <= 0 || entries.get().size() < max);
		}
	}

	// ------------------------------------------------------------------
	// Aufbau
	// ------------------------------------------------------------------

	public static Builder builder(String modId) {
		return new Builder(modId);
	}

	public static final class Builder {
		private final String modId;
		private final List<Section> sections = new ArrayList<>();
		private final Map<Row, Reset> resets = new IdentityHashMap<>();
		private Text currentTitle;
		private List<Row> currentRows;
		private Runnable save;
		private IntSupplier refresh;
		private Supplier<net.minecraft.entity.LivingEntity> preview;
		private boolean previewPlayer;
		private String previewName;

		private Builder(String modId) {
			this.modId = modId;
		}

		/** Beginnt einen Abschnitt. Der vorige wird abgeschlossen. */
		public Builder section(String id) {
			flush();
			this.currentTitle = Text.translatable(modId + ".group." + id);
			this.currentRows = new ArrayList<>();
			return this;
		}

		public Builder toggle(String id, BooleanSupplier getter, Consumer<Boolean> setter) {
			return row(new Toggle(label(id), description(id), getter, setter));
		}

		/**
		 * Auswahl aus festen Moeglichkeiten. Die Namen stehen in der
		 * Sprachdatei unter &lt;mod&gt;.option.&lt;id&gt;.&lt;wert&gt;.
		 *
		 * @param values  die Werte, z. B. {"game", "en_us", "de_de"}
		 * @param getter  Index des aktuellen Werts in values
		 * @param standard Index des Standardwerts
		 */
		public Builder choice(String id, String[] values, IntSupplier getter, IntConsumer setter,
		                      int standard) {
			List<Text> names = new ArrayList<>(values.length);
			for (String v : values) {
				names.add(Text.translatable(modId + ".option." + id + "." + v));
			}
			Choice c = new Choice(label(id), description(id), List.copyOf(names), getter, setter);
			resets.put(c, new Reset(() -> setter.accept(standard), () -> getter.getAsInt() == standard));
			return row(c);
		}

		public Builder action(String id, Runnable onClick) {
			return row(new Action(label(id), description(id), onClick));
		}

		/** Kommazahl-Regler. Getter und Setter bleiben bei Float. */
		public Builder slider(String id, float min, float max, float step,
		                      Supplier<Float> getter, Consumer<Float> setter) {
			return row(new Slider(label(id), description(id), min, max, step, false,
				() -> getter.get(), v -> setter.accept((float) v)));
		}

		/** Ganzzahl-Regler. Getter und Setter bleiben bei Integer. */
		public Builder intSlider(String id, int min, int max, int step,
		                         Supplier<Integer> getter, Consumer<Integer> setter) {
			return row(new Slider(label(id), description(id), min, max, step, true,
				() -> getter.get(), v -> setter.accept((int) Math.round(v))));
		}

		/** Farbwaehler. Getter und Setter bleiben bei ARGB-Integern. */
		/**
		 * Eine Liste mit eigener Unterseite je Eintrag.
		 *
		 * Ohne Zuruecksetzen: Was zurueckgesetzt werden soll, ist bei
		 * einer Liste nicht eindeutig - der ganze Inhalt, oder die Werte
		 * je Eintrag? Wer das braucht, baut sich eine Action daneben.
		 */
		public Builder list(String id, Supplier<List<ListRow.Entry>> entries,
		                    @Nullable Runnable onAdd, @Nullable IntConsumer onRemove,
		                    int max) {
			return row(new ListRow(label(id), description(id), entries,
				onAdd, onRemove, max));
		}

		public Builder color(String id, Supplier<Integer> getter, Consumer<Integer> setter) {
			return row(new Colour(label(id), description(id),
				() -> getter.get(), v -> setter.accept(v)));
		}

		// --------------------------------------------------------------
		// Dieselben Bauformen MIT Standardwert.
		//
		// Die Kurzformen ohne Standardwert bleiben bestehen und werden
		// nicht veraendert - eine Mod, die gegen die aeltere Fassung
		// gebaut wurde, laeuft unveraendert weiter. Sie bekommt dann
		// eben keine Zuruecksetzen-Knoepfe, bis sie neu gebaut wird.
		// --------------------------------------------------------------

		/** Schalter mit Standardwert. */
		public Builder toggle(String id, BooleanSupplier getter,
		                      Consumer<Boolean> setter, boolean standard) {
			Toggle t = new Toggle(label(id), description(id), getter, setter);
			resets.put(t, new Reset(
				() -> setter.accept(standard),
				() -> getter.getAsBoolean() == standard));
			return row(t);
		}

		/**
		 * Kommazahl-Regler mit Standardwert.
		 *
		 * VERGLICHEN WIRD MIT TOLERANZ, nicht auf Gleichheit: Ein Float,
		 * der durch double und zurueck gelaufen ist, trifft den
		 * Standardwert selten exakt. Ohne Toleranz bliebe der Knopf
		 * dauerhaft aktiv, obwohl der Regler sichtbar am Standard steht.
		 * Eine halbe Schrittweite ist die Grenze, denn naeher kann man
		 * mit dem Regler gar nicht herankommen.
		 */
		public Builder slider(String id, float min, float max, float step,
		                      Supplier<Float> getter, Consumer<Float> setter,
		                      float standard) {
			Slider s = new Slider(label(id), description(id), min, max, step, false,
				() -> getter.get(), v -> setter.accept((float) v));
			float tol = Math.max(step, 1.0e-4F) / 2.0F;
			resets.put(s, new Reset(
				() -> setter.accept(standard),
				() -> Math.abs(getter.get() - standard) <= tol));
			return row(s);
		}

		/** Ganzzahl-Regler mit Standardwert. */
		public Builder intSlider(String id, int min, int max, int step,
		                         Supplier<Integer> getter, Consumer<Integer> setter,
		                         int standard) {
			Slider s = new Slider(label(id), description(id), min, max, step, true,
				() -> getter.get(), v -> setter.accept((int) Math.round(v)));
			resets.put(s, new Reset(
				() -> setter.accept(standard),
				() -> getter.get() == standard));
			return row(s);
		}

		/** Farbwaehler mit Standardwert. */
		public Builder color(String id, Supplier<Integer> getter,
		                     Consumer<Integer> setter, int standard) {
			Colour c = new Colour(label(id), description(id),
				() -> getter.get(), v -> setter.accept(v));
			resets.put(c, new Reset(
				() -> setter.accept(standard),
				() -> getter.get() == standard));
			return row(c);
		}

		/**
		 * Selbstgebaute Zeile mit Standardwert.
		 *
		 * Fuer alles, was die Kurzformen nicht abdecken. atDefault muss
		 * sagen, ob der Standard GERADE gilt - davon haengt ab, ob der
		 * Knopf abgeblendet ist.
		 */
		public Builder row(Row row, Runnable toDefault, BooleanSupplier atDefault) {
			resets.put(row, new Reset(toDefault, atDefault));
			return row(row);
		}

		/** Hinweiszeile. */
		public Builder note(String id) {
			return row(new Note(label(id), description(id), false));
		}

		/** Hinweiszeile in Warnfarbe. */
		public Builder warning(String id) {
			return row(new Note(label(id), description(id), true));
		}

		/** Eine selbstgebaute Zeile, fuer alles, was die Kurzformen nicht abdecken. */
		public Builder row(Row row) {
			if (currentRows == null) {
				// Ohne Abschnitt waere die Zeile heimatlos. Lieber ein
				// namenloser Abschnitt als eine verschluckte Zeile.
				section("");
			}
			currentRows.add(row);
			return this;
		}

		public Builder save(Runnable save) {
			this.save = save;
			return this;
		}

		/**
		 * Seite neu bauen, sobald sich dieser Wert aendert.
		 *
		 * Fuer Seiten, deren AUFBAU vom Zustand abhaengt - etwa eine
		 * Anmeldung, die von "Verbinden" ueber "Code eingeben" zu
		 * "Verbunden als ..." wechselt. Schalter und Regler brauchen das
		 * nicht, die lesen ihren Wert ohnehin in jedem Bild. Der Wert wird
		 * in jedem Bild abgefragt: billig halten, am besten ein Zaehler.
		 * Seit LumiLib 1.3.2.
		 */
		public Builder refreshWhen(IntSupplier version) {
			this.refresh = version;
			return this;
		}

		/**
		 * Vorschau neben den Einstellungen: eine Figur, die man mit der Maus
		 * drehen kann und die beim Rollen stehen bleibt - fuer Mods, die
		 * etwas am Aussehen aendern. So sieht man jede Aenderung sofort,
		 * ohne den Hub zu verlassen.
		 *
		 * Der Supplier wird in jedem Bild gefragt und darf null liefern
		 * (dann steht dort ein Hinweis). Auf schmalen Fenstern laesst der
		 * Hub die Vorschau weg, damit die Einstellungen Platz haben.
		 * Seit LumiLib 2.1.0.
		 */
		public Builder preview(Supplier<net.minecraft.entity.LivingEntity> entity) {
			this.preview = entity;
			this.previewPlayer = false;
			this.previewName = null;
			return this;
		}

		/**
		 * Vorschau mit dem eigenen Spieler - der haeufigste Fall. Geht auch
		 * im Hauptmenue, ohne Welt: Dann zeichnet der Hub eine Figur mit dem
		 * eigenen Skin.
		 * Seit LumiLib 2.1.0.
		 */
		public Builder previewPlayer() {
			preview(() -> net.minecraft.client.MinecraftClient.getInstance().player);
			this.previewPlayer = true;
			return this;
		}

		/**
		 * Vorschau mit einem bestimmten Spieler, nach Name. Ist er in der
		 * Welt geladen, steht er selbst da - mit Ruestung und allem. Sonst
		 * (offline, weit weg, Hauptmenue) eine Figur mit seinem Skin, den
		 * Minecraft dafuer von Mojangs Servern holt.
		 *
		 * Fuer Mods, die etwas nachsehen wollen: Bei dieser Ersatzfigur
		 * steht der Name in PlayerEntityRenderState.playerName, und id ist
		 * Integer.MIN_VALUE - es gibt kein Objekt dazu in der Welt.
		 * Seit LumiLib 2.1.0.
		 */
		public Builder previewPlayer(String name) {
			preview(() -> {
				net.minecraft.client.MinecraftClient client = net.minecraft.client.MinecraftClient.getInstance();
				if (client.world == null || name == null) {
					return null;
				}
				for (net.minecraft.entity.player.PlayerEntity p : client.world.getPlayers()) {
					if (p.getGameProfile().name().equalsIgnoreCase(name)) {
						return p;
					}
				}
				return null;
			});
			this.previewPlayer = true;
			this.previewName = name;
			return this;
		}

		public SettingsPage build() {
			flush();
			return new SettingsPage(sections, save, resets, refresh, preview, previewPlayer, previewName);
		}

		private void flush() {
			if (currentRows != null && !currentRows.isEmpty()) {
				sections.add(new Section(currentTitle, List.copyOf(currentRows)));
			}
			currentRows = null;
		}

		private Text label(String id) {
			return Text.translatable(modId + ".option." + id);
		}

		/**
		 * Zweite Zeile, oder null wenn es keine gibt.
		 *
		 * WIE DAS FEHLEN ERKANNT WIRD: Minecraft gibt bei einem unbekannten
		 * Schluessel den Schluessel selbst zurueck. Kommt also genau der Text
		 * heraus, den wir hineingegeben haben, existiert die Uebersetzung
		 * nicht. Das braucht keine zusaetzliche Abfrage und gilt seit jeher.
		 */
		private @Nullable Text description(String id) {
			String key = modId + ".option." + id + ".desc";
			Text t = Text.translatable(key);
			return key.equals(t.getString()) ? null : t;
		}
	}
}
