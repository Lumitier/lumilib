package com.lumitier.lumilib.compat;

import net.minecraft.client.gui.screen.Screen;

/** Nachbau von net.minecraft.client.input.KeyInput (1.21.9+). */
public record KeyInput(int key, int scancode, int modifiers) {
	public int getKeycode() {
		return key;
	}

	public boolean isPaste() {
		return Screen.isPaste(key);
	}
}
