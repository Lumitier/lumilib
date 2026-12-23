package com.lumitier.lumilib.mixin;

import com.lumitier.lumilib.client.ServerToast;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.toast.ToastManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.BitSet;

/**
 * Merkt vor, dass LumiLibs Server-Meldung in diesem Bild dran ist.
 *
 * WARUM HIER: Minecraft malt seine Toasts ueber dem Spiel UND ueber jedem
 * Menue, und blendet sie mit F1 aus. Genau das soll die Meldung auch.
 *
 * WARUM TAIL: Bei ausgeblendetem HUD kehrt draw() vorzeitig zurueck - TAIL
 * trifft nur das Ende, die Meldung ist dann ebenfalls aus.
 *
 * GEZEICHNET wird erst in InGameHudMixin: HUD-Elemente anderer Mods, die sich
 * ueber Fabric hinten anstellen, kommen naemlich NACH den Toasts. Eine
 * Tastenanzeige oben links lag deshalb quer ueber der Meldung.
 *
 * occupiedSpaces: welche der fuenf 32-Pixel-Plaetze Minecrafts Toasts gerade
 * belegen. length() ist der unterste belegte plus eins.
 */
@Mixin(ToastManager.class)
public abstract class ToastManagerMixin {

	@Shadow
	@Final
	private BitSet occupiedSpaces;

	@Inject(method = "draw(Lnet/minecraft/client/gui/DrawContext;)V", at = @At("TAIL"))
	private void lumilib$drawServerNotices(DrawContext ctx, CallbackInfo ci) {
		ServerToast.queue(ctx, this.occupiedSpaces.length());
	}
}
