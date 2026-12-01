#version 330
#extension GL_ARB_separate_shader_objects : require

// LumiLib - Textur mit runden Ecken, Bildpunktteil.
//
// Dieselbe Abstandsfunktion wie bei den Flaechen, hier aber nur als
// Maske: das Bild wird gezeichnet, die Ecken werden weggerechnet. Die
// Kante bleibt dadurch bei jeder Groesse gleich weich - ein vorab rund
// gemaltes PNG waere bei 13 Pixeln eine Treppe.

uniform sampler2D Sampler0;

layout(location = 0) in vec2 vUV;
layout(location = 1) in vec4 vColor;
layout(location = 2) in vec2 vLocal;
layout(location = 3) in vec2 vHalf;
layout(location = 4) in float vRadius;

layout(location = 0) out vec4 fragColor;

void main() {
    vec2 q = abs(vLocal) - vHalf + vRadius;
    float d = min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - vRadius;
    float aa = max(fwidth(d), 0.0001);
    float mask = 1.0 - smoothstep(-aa, aa, d);

    vec4 tex = texture(Sampler0, vUV);
    float a = tex.a * vColor.a * mask;
    if (a <= 0.002) {
        discard;
    }
    fragColor = vec4(tex.rgb * vColor.rgb, a);
}
