package com.lumitier.lumilib.client;

import com.lumitier.lumilib.LumiLib;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.client.toast.SystemToast;
import net.minecraft.text.Text;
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
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(Profiles::onJoin));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(Profiles::onLeave));
	}

	@Nullable
	public static String currentServer() {
		MinecraftClient c = MinecraftClient.getInstance();
		ServerInfo info = c.getCurrentServerEntry();
		if (info == null || c.isInSingleplayer()) {
			return null;
		}
		return info.address.trim().toLowerCase(Locale.ROOT);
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
		MinecraftClient.getInstance().keyboard.setClipboard(code);
		toast("lumilib.share.copied", Integer.toString(code.length()));
	}

	public static void importFromClipboard() {
		String clip = MinecraftClient.getInstance().keyboard.getClipboard();
		Map<String, Map<String, Object>> data = SettingsSnapshot.decode(clip);
		if (data == null) {
			toast("lumilib.share.invalid", "");
			return;
		}
		int n = SettingsSnapshot.apply(data);
		toast("lumilib.share.imported", Integer.toString(n));
	}

	private static void toast(String key, String arg) {
		MinecraftClient c = MinecraftClient.getInstance();
		SystemToast.add(c.getToastManager(), SystemToast.Type.PERIODIC_NOTIFICATION,
			Text.translatable(key + ".title"), Text.translatable(key + ".desc", arg));
	}
}
