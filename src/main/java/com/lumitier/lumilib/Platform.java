package com.lumitier.lumilib;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.language.IModInfo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Alles, was auf Fabric FabricLoader erledigt, an einer Stelle fuer NeoForge.
 *
 * WARUM EINE EIGENE KLASSE: Der restliche Code ist zwischen Fabric und
 * NeoForge gleich. Nur hier steht, wie der jeweilige Loader nach Mods,
 * Versionen und Dateien gefragt wird.
 */
public final class Platform {

	private Platform() {}

	public static boolean isModLoaded(String id) {
		return ModList.get() != null && ModList.get().isLoaded(id);
	}

	/** Anzeigeversion einer Mod, oder leer, wenn sie nicht geladen ist. */
	public static Optional<String> version(String id) {
		return container(id).map(c -> c.getModInfo().getVersion().toString());
	}

	public static Path configDir() {
		return FMLPaths.CONFIGDIR.get();
	}

	/**
	 * Pfad des Icons aus der neoforge.mods.toml, falls angegeben.
	 *
	 * 26.3: Quadratische Icons stehen unter iconFile, logoFile ist veraltet
	 * (bleibt als Rueckfall fuer aeltere Mods).
	 */
	public static Optional<String> iconPath(String id) {
		return container(id).flatMap(c -> {
			Optional<String> icon = c.getModInfo().getConfig().<String>getConfigElement("iconFile");
			return icon.isPresent() ? icon : c.getModInfo().getLogoFile();
		});
	}

	/**
	 * Inhalt einer Datei im Jar einer Mod, falls vorhanden.
	 *
	 * Gelesen wird direkt aus der Datei der Mod (Jar oder, beim Entwickeln,
	 * Ordner) - nicht ueber den Klassenlader, denn der saehe alle Mods auf
	 * einmal, und "icon.png" im Wurzelordner haben viele.
	 */
	public static Optional<byte[]> readResource(String id, String path) {
		return container(id).map(c -> {
			try {
				Path root = c.getModInfo().getOwningFile().getFile().getFilePath();
				if (Files.isDirectory(root)) {
					Path p = root.resolve(path);
					return Files.exists(p) ? Files.readAllBytes(p) : null;
				}
				try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(root.toFile())) {
					java.util.zip.ZipEntry e = zip.getEntry(path);
					if (e == null) {
						return null;
					}
					try (java.io.InputStream in = zip.getInputStream(e)) {
						return in.readAllBytes();
					}
				}
			} catch (Throwable t) {
				return null;
			}
		});
	}

	/** Name der Mod, wie er in ihrer neoforge.mods.toml steht. */
	public static Optional<String> name(String id) {
		return container(id).map(c -> c.getModInfo().getDisplayName());
	}

	/** Beschreibung der Mod aus ihrer neoforge.mods.toml. */
	public static Optional<String> description(String id) {
		return container(id).map(c -> c.getModInfo().getDescription());
	}

	/** Spielordner (.minecraft bzw. die Instanz). */
	public static Path gameDir() {
		return FMLPaths.GAMEDIR.get();
	}

	/** IDs aller Mods, die von der angegebenen Mod abhaengen (nicht als Ausschluss). */
	public static List<String> modsDependingOn(String id) {
		List<String> out = new ArrayList<>();
		if (ModList.get() == null) {
			return out;
		}
		for (IModInfo mod : ModList.get().getMods()) {
			for (IModInfo.ModVersion d : mod.getDependencies()) {
				if (d.getModId().equals(id)
						&& d.getType() != IModInfo.DependencyType.INCOMPATIBLE
						&& d.getType() != IModInfo.DependencyType.DISCOURAGED) {
					out.add(mod.getModId());
					break;
				}
			}
		}
		return out;
	}

	private static Optional<? extends ModContainer> container(String id) {
		return ModList.get() == null ? Optional.empty() : ModList.get().getModContainerById(id);
	}
}
