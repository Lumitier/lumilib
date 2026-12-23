package com.lumitier.lumilib.mixin;

import com.lumitier.lumilib.client.ServerToast;
import net.minecraft.client.gui.hud.InGameHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Das Letzte, was Minecraft im Bild zeichnet - danach kommt die Meldung (siehe ToastManagerMixin). */
@Mixin(InGameHud.class)
public abstract class InGameHudMixin {

	@Inject(method = "renderDeferredSubtitles()V", at = @At("TAIL"))
	private void lumilib$drawServerNotice(CallbackInfo ci) {
		ServerToast.drawQueued();
	}
}
