package com.lumitier.lumilib.compat;

import net.minecraft.util.StringHelper;

/** Nachbau von net.minecraft.client.input.CharInput (1.21.9+). */
public record CharInput(int codepoint, int modifiers) {
	public boolean isValidChar() {
		return StringHelper.isValidChar((char) codepoint);
	}

	public String asString() {
		return Character.toString(codepoint);
	}
}
