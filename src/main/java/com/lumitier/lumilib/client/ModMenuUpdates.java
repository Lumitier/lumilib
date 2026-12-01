package com.lumitier.lumilib.client;

import net.minecraft.client.gui.screens.Screen;
import net.neoforged.neoforge.client.gui.modlist.ModListScreen;

import java.util.List;

/**
 * NeoForge-Fassung: Mod Menu gibt es auf NeoForge nicht, und damit auch
 * keine Update-Pruefung, auf die der Hub zugreifen koennte.
 *
 * Die Klasse bleibt mit derselben Form stehen, damit der Hub zwischen Fabric
 * und NeoForge gleich bleibt. Sie meldet einfach keine Updates, und der
 * Knopf fuehrt zu NeoForges eigener Mod-Liste.
 */
final class ModMenuUpdates {

	private ModMenuUpdates() {}

	static int count() {
		return 0;
	}

	record Item(String id, String name, String installed, String latest,
	            String channel, String link) {}

	static List<Item> list() {
		return List.of();
	}

	/** NeoForges Mod-Liste, mit dem Hub als Rueckweg. */
	static Screen screen(Screen parent) {
		return ModListScreen.create(parent);
	}
}
