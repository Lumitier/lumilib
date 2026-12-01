package com.lumitier.lumilib.compat;

/**
 * Nachbau von net.minecraft.client.gui.Click aus 1.21.9+.
 *
 * WARUM: 1.21.8 kennt die Eingabe-Records noch nicht, dort heisst es
 * mouseClicked(double, double, int). Mit diesem Nachbau bleibt der Code der
 * Bildschirme gleich wie in der 1.21.11-Fassung; nur ScaledScreen uebersetzt
 * zwischen alter und neuer Form.
 */
public record Click(double x, double y, MouseInput buttonInfo) {
	public Click(double x, double y, int button) {
		this(x, y, new MouseInput(button, 0));
	}

	public int button() {
		return buttonInfo.button();
	}
}
