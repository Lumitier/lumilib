package com.lumitier.lumilib.client.gpu;

/**
 * Tiefe des gerade gezeichneten GUI-Elements.
 *
 * NUR 1.21.8: Dort reicht Minecraft die Tiefe an setupVertices weiter und
 * erwartet sie in jedem Eckpunkt. Ab 1.21.9 rechnet Minecraft sie selbst.
 * Gezeichnet wird immer auf dem Render-Thread, nacheinander - ein
 * einzelnes Feld reicht deshalb.
 */
final class GpuDepth {
	static float value;

	private GpuDepth() {
	}
}
