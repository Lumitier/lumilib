package com.lumitier.lumilib.client;

import com.lumitier.lumilib.api.LumiMod;
import com.lumitier.lumilib.api.SettingsPage;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * "Zuletzt geaendert": jede Aenderung auf einer LumiLib-Seite, mit
 * Rueckgaengig. Nur fuer die laufende Spielsitzung - nach einem Neustart
 * gibt es nichts mehr rueckgaengig zu machen, was man nicht mehr weiss.
 */
public final class History {

	private History() {}

	public record Change(String modId, Component modName, String key, Component label,
	                     SettingsPage.Row row, Object before, Object after, long at) {}

	private static final List<Change> CHANGES = new ArrayList<>();
	private static final int MAX = 60;

	public static List<Change> list() {
		return CHANGES;
	}

	/**
	 * Unterschiede zwischen zwei Aufnahmen einer Seite eintragen. Aendert
	 * sich dieselbe Option mehrmals kurz hintereinander (Regler ziehen),
	 * wird der Eintrag erweitert statt verdoppelt.
	 */
	public static void diff(String modId, Component modName, SettingsPage page,
	                        Map<String, Object> before, Map<String, Object> after) {
		for (SettingsPage.Section s : page.sections()) {
			for (SettingsPage.Row r : s.rows()) {
				String k = SettingsSnapshot.key(r);
				Object a = before.get(k);
				Object b = after.get(k);
				if (a == null || b == null || Objects.equals(a, b)) {
					continue;
				}
				long now = System.currentTimeMillis();
				if (!CHANGES.isEmpty()) {
					Change top = CHANGES.get(0);
					if (top.modId().equals(modId) && top.key().equals(k) && now - top.at() < 4000L) {
						CHANGES.set(0, new Change(modId, modName, k, r.label(), r, top.before(), b, now));
						if (Objects.equals(top.before(), b)) {
							CHANGES.remove(0);
						}
						continue;
					}
				}
				CHANGES.add(0, new Change(modId, modName, k, r.label(), r, a, b, now));
				while (CHANGES.size() > MAX) {
					CHANGES.remove(CHANGES.size() - 1);
				}
			}
		}
	}

	/** Alten Wert wiederherstellen; der Eintrag verschwindet. */
	public static boolean undo(Change c) {
		LumiMod m = SettingsSnapshot.mod(c.modId());
		SettingsPage page = SettingsSnapshot.pageOf(m);
		boolean ok = false;
		if (page != null) {
			for (SettingsPage.Section s : page.sections()) {
				for (SettingsPage.Row r : s.rows()) {
					if (SettingsSnapshot.key(r).equals(c.key()) && SettingsSnapshot.set(r, c.before())) {
						ok = true;
					}
				}
			}
			if (ok) {
				page.saveNow();
			}
		}
		CHANGES.remove(c);
		return ok;
	}
}
