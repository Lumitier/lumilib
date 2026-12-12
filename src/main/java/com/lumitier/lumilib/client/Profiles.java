package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;

/**
 * Einstellungen teilen und Profile je Server.
 *
 * PROFIL: Beim Betreten eines Servers mit gespeichertem Profil merkt sich
 * LumiLib erst die aktuellen Einstellungen und laedt dann das Profil.
 * Beim Verlassen kommen die gemerkten zurueck - das Profil gilt also nur
 * auf diesem Server.
 */
public final class Profiles {

	private Profiles() {}

	/** Einstellungen vor dem Laden eines Profils, zum Zurueckholen. */
	@Nullable
	private static Map<String, Map<String, Object>> base;

	public static void init() {
		NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn e) ->
			Minecraft.getInstance().execute(Profiles::onJoin));
		NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) ->
			Minecraft.getInstance().execute(Profiles::onLeave));
	}

	@Nullable
	public static String currentServer() {
		Minecraft c = Minecraft.getInstance();
		ServerData info = c.getCurrentServer();
		if (info == null || c.hasSingleplayerServer()) {
			return null;
		}
		return info.ip.trim().toLowerCase(Locale.ROOT);
	}

	private static void onJoin() {
		String addr = currentServer();
		if (addr == null) {
			return;
		}
		String code = LumiLib.cfg.serverProfiles.get(addr);
		Map<String, Map<String, Object>> data = SettingsSnapshot.decode(code);
		if (data == null) {
			return;
		}
		base = SettingsSnapshot.all();
		SettingsSnapshot.apply(data);
		toast("lumilib.profile.loaded", addr);
	}

	private static void onLeave() {
		if (base != null) {
			SettingsSnapshot.apply(base);
			base = null;
		}
	}

	public static void saveForServer() {
		String addr = currentServer();
		if (addr == null) {
			toast("lumilib.profile.no_server", "");
			return;
		}
		LumiLib.cfg.serverProfiles.put(addr, SettingsSnapshot.encode(SettingsSnapshot.all()));
		LumiLib.save();
		toast("lumilib.profile.saved", addr);
	}

	public static void deleteForServer() {
		String addr = currentServer();
		if (addr == null || LumiLib.cfg.serverProfiles.remove(addr) == null) {
			toast("lumilib.profile.none", addr == null ? "" : addr);
			return;
		}
		LumiLib.save();
		toast("lumilib.profile.deleted", addr);
	}

	public static void exportToClipboard() {
		String code = SettingsSnapshot.encode(SettingsSnapshot.all());
		Minecraft.getInstance().keyboardHandler.setClipboard(code);
		toast("lumilib.share.copied", Integer.toString(code.length()));
	}

	public static void importFromClipboard() {
		String clip = Minecraft.getInstance().keyboardHandler.getClipboard();
		Map<String, Map<String, Object>> data = SettingsSnapshot.decode(clip);
		if (data == null) {
			toast("lumilib.share.invalid", "");
			return;
		}
		int n = SettingsSnapshot.apply(data);
		toast("lumilib.share.imported", Integer.toString(n));
	}

	private static void toast(String key, String arg) {
		Minecraft c = Minecraft.getInstance();
		SystemToast.add(c.gui.toastManager(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
			Component.translatable(key + ".title"), Component.translatable(key + ".desc", arg));
	}
}
