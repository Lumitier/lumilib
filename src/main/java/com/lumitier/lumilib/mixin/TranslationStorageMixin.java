package com.lumitier.lumilib.mixin;

import com.lumitier.lumilib.client.LangOverride;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Eigene Sprache fuer LumiLib und die Mods darauf, siehe LangOverride.
 *
 * load: Jedes Mal, wenn Minecraft die Sprachdateien laedt (Start, Wechsel
 * der Sprache, F3+T, neues Resource Pack), wird auch die eigene Tabelle
 * neu gebaut - mit denselben Packs.
 *
 * get / hasTranslation: Steht der Schluessel in der eigenen Tabelle, gilt
 * er; sonst laeuft alles wie immer. Bei "Sprache des Spiels" ist die
 * Tabelle leer und es bleibt bei einem Blick in eine leere Map.
 */
@Mixin(ClientLanguage.class)
public abstract class TranslationStorageMixin {

	@Inject(method = "loadFrom(Lnet/minecraft/server/packs/resources/ResourceManager;Ljava/util/List;Z)Lnet/minecraft/client/resources/language/ClientLanguage;",
		at = @At("HEAD"))
	private static void lumilib$rebuild(ResourceManager rm, List<String> definitions, boolean rtl,
	                                    CallbackInfoReturnable<ClientLanguage> cir) {
		LangOverride.rebuild(rm);
	}

	@Inject(method = "getOrDefault(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", at = @At("HEAD"), cancellable = true)
	private void lumilib$get(String key, String fallback, CallbackInfoReturnable<String> cir) {
		String v = LangOverride.get(key);
		if (v != null) {
			cir.setReturnValue(v);
		}
	}

	@Inject(method = "has(Ljava/lang/String;)Z", at = @At("HEAD"), cancellable = true)
	private void lumilib$has(String key, CallbackInfoReturnable<Boolean> cir) {
		if (LangOverride.get(key) != null) {
			cir.setReturnValue(true);
		}
	}
}
