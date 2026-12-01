#version 330
#extension GL_ARB_separate_shader_objects : require

// LumiLib - Glas mit Brechung, Eckpunktteil.
//
// Gleiche Packung wie rounded.vsh - siehe dort. Hier kommt nur eines
// dazu: die Lage des Eckpunkts auf dem Bildschirm. Der Bildpunktteil
// braucht sie, um in der Bildschirmkopie nachzusehen, was hinter der
// Flaeche liegt.

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(std140) uniform Projection {
    mat4 ProjMat;
};

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
layout(location = 3) in ivec2 UV2;

layout(location = 0) out vec4 vColor;
layout(location = 1) out vec2 vLocal;
layout(location = 2) out vec2 vHalf;
layout(location = 3) out float vRadius;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    vColor = Color * ColorModulator;
    vLocal = UV0;
    vHalf = vec2(float(UV2.x), float(UV2.y & 1023)) * 0.5;
    vRadius = float((UV2.y >> 10) & 31);
}
