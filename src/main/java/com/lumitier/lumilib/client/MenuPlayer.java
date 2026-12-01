package com.lumitier.lumilib.client;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.component.ResolvableProfile;

/**
 * Eine Spielerfigur ohne Spieler - fuer die Vorschau, wenn keiner geladen
 * ist: im Hauptmenue, oder fuer jemanden, der offline oder weit weg ist.
 *
 * Statt eines echten Spielers wird hier nur der Zustand gebaut, den
 * Minecraft zum Zeichnen braucht: Skin, Groesse, welche Skin-Ebenen an
 * sind. Der laeuft durch denselben Spieler-Renderer wie ein echter Spieler -
 * samt allem, was andere Mods dort anhaengen. Genau deshalb sieht man ihre
 * Aenderungen auch hier.
 *
 * WIE MODS DIE FIGUR ERKENNEN: id ist Integer.MIN_VALUE (kein Objekt in der
 * Welt hat diese Nummer), und playerName traegt den Namen.
 *
 * DER SKIN kommt von Mojangs Servern und ist beim ersten Mal eventuell
 * noch nicht da. Bis dahin steht Minecrafts Standard-Skin da, danach der
 * richtige - ohne dass man etwas tun muss.
 */
final class MenuPlayer {

	private MenuPlayer() {}

	static final int ID = Integer.MIN_VALUE;

	private static Supplier<PlayerSkin> ownSkin;
	/** Skins anderer Spieler, nach Name - einmal angefragt, dann gemerkt. */
	private static final Map<String, Supplier<PlayerSkin>> SKINS = new HashMap<>();
	private static final AvatarRenderState STATE = new AvatarRenderState();

	/** @param name Spielername, oder null fuer einen selbst */
	static AvatarRenderState state(String name) {
		Minecraft client = Minecraft.getInstance();
		boolean self = name == null || name.equalsIgnoreCase(client.getUser().getName());
		AvatarRenderState s = STATE;

		s.entityType = net.minecraft.world.entity.EntityTypes.PLAYER;
		s.id = ID;
		s.skin = self ? ownSkin(client) : skinOf(client, name);
		s.scoreText = Component.literal(self ? client.getUser().getName() : name);
		s.boundingBoxWidth = 0.6F;
		s.boundingBoxHeight = 1.8F;
		s.eyeHeight = 1.62F;
		s.scale = 1.0F;
		s.ageScale = 1.0F;
		s.isInvisible = false;
		s.isSpectator = false;
		s.nameTag = null;
		s.nameTagAttachment = null;
		// Laufende Zeit in Ticks - davon haengt das leichte Armschwingen ab.
		s.ageInTicks = (System.currentTimeMillis() % 1_000_000L) / 50.0F;
		// Derselbe Zustand wird jedes Bild wiederverwendet. Was die Vorschau
		// fuer einen Moment setzt (Treffer, Sprung, Laufen), muss hier
		// zurueck - sonst blinkt die Figur nach einem Treffer fuer immer rot.
		s.hasRedOverlay = false;
		s.y = 0.0;
		s.walkAnimationSpeed = 0.0F;
		s.walkAnimationPos = 0.0F;

		// Die Skin-Ebenen: bei einem selbst so, wie man sie in den Optionen
		// eingestellt hat. Bei anderen weiss man es nicht - dann alle an,
		// so wie die meisten spielen.
		Options o = client.options;
		s.showHat = !self || o.isModelPartEnabled(PlayerModelPart.HAT);
		s.showJacket = !self || o.isModelPartEnabled(PlayerModelPart.JACKET);
		s.showLeftSleeve = !self || o.isModelPartEnabled(PlayerModelPart.LEFT_SLEEVE);
		s.showRightSleeve = !self || o.isModelPartEnabled(PlayerModelPart.RIGHT_SLEEVE);
		s.showLeftPants = !self || o.isModelPartEnabled(PlayerModelPart.LEFT_PANTS_LEG);
		s.showRightPants = !self || o.isModelPartEnabled(PlayerModelPart.RIGHT_PANTS_LEG);
		s.showCape = s.skin.cape() != null
			&& (!self || o.isModelPartEnabled(PlayerModelPart.CAPE));
		s.mainArm = self ? o.mainHand().get() : net.minecraft.world.entity.HumanoidArm.RIGHT;
		return s;
	}

	private static PlayerSkin ownSkin(Minecraft client) {
		if (ownSkin == null) {
			ownSkin = client.getSkinManager().createLookup(client.getGameProfile(), false);
		}
		return ownSkin.get();
	}

	private static PlayerSkin skinOf(Minecraft client, String name) {
		Supplier<PlayerSkin> supplier = SKINS.computeIfAbsent(name.toLowerCase(Locale.ROOT), k -> {
			// Dieselbe Abfrage wie bei einem Spielerkopf mit diesem Namen:
			// Name -> Profil -> Skin, alles von Minecraft zwischengespeichert.
			var entry = client.playerSkinRenderCache().createLookup(ResolvableProfile.createUnresolved(name));
			return () -> entry.get().playerSkin();
		});
		try {
			return supplier.get();
		} catch (Throwable t) {
			return DefaultPlayerSkin.getDefaultSkin();
		}
	}
}
