package dev.pointbridge.remote.ui.nodes

/**
 * The desktop's LiquidGlass.java programs in GLSL ES 3.00: the canvas backdrop (gravity clouds and warped grid,
 * smoke, grain, contours), the two-pass Gaussian blur, and the melted liquid glass (nil_liquid's SDF shaded like
 * nilmod's glass_rect). The shading math is unchanged; only the headers, precision and the quad vertex differ.
 * Plus small programs the desktop gets from GpuContext: a full-screen copy, textured sprites, logo outlines from a
 * distance field, and per-vertex coloured triangles for the links.
 */
internal object Shaders {
    private const val HEADER = "#version 300 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\n"

    val VERTEX = HEADER + """
        layout(location = 0) in vec2 corner;
        uniform vec4 rect;      // x0, y0, x1, y1 in framebuffer px, y down
        uniform vec2 viewport;
        out vec2 TexCoord;      // 0..1 over the quad, y up
        void main() {
            vec2 p = mix(rect.xy, rect.zw, corner);
            gl_Position = vec4(p.x / viewport.x * 2.0 - 1.0, 1.0 - p.y / viewport.y * 2.0, 0.0, 1.0);
            TexCoord = vec2(corner.x, 1.0 - corner.y);
        }
    """.trimIndent()

    val LIQUID = HEADER + """
        uniform sampler2D Sampler0;   // blurred scene  — body / frost
        uniform sampler2D Sampler1;   // sharp scene    — clarity and the crisp lip
        uniform sampler2D Sampler2;   // prims: texel(0,i)=center.xy,half.xy  texel(1,i)=cornerR,weight,expo,-

        uniform vec4  uRegion;
        uniform float uCount;
        uniform float uMelt;
        uniform float uExpo;
        uniform float uAlpha;
        uniform float uGlass;
        uniform vec3  uBase;
        uniform vec4  uTint;
        uniform vec2  uLens;
        uniform float uHalfMin;
        uniform float uClarity;
        uniform float uSaturate;
        uniform float uVivid;
        uniform vec3  uAnchor;
        uniform float uBand;
        uniform float uRimPow;
        uniform float uLipLight;
        uniform float uFrost;
        uniform vec4  uRim;
        uniform float uRimW;
        uniform float uSpecular;
        uniform vec2  uLightDir;
        uniform vec4  uRing;
        uniform vec2  uRingShape;

        out vec4 fragColor;

        float sdBox(vec2 p, vec2 b, float r, float n){
            vec2  q  = abs(p) - b + r;
            vec2  qp = max(q, vec2(0.0));
            float S  = pow(qp.x, n) + pow(qp.y, n);
            float corner = pow(max(S, 1e-8), 1.0 / n);
            float d  = min(max(q.x, q.y), 0.0) + corner - r;
            float gmag = 1.0;
            if (S > 1e-8){
                vec2 g = vec2(pow(qp.x, n - 1.0), pow(qp.y, n - 1.0)) * pow(max(S, 1e-8), 1.0 / n - 1.0);
                gmag = max(length(g), 1e-4);
            }
            return d / gmag;
        }

        float smin(float a, float b, float k){
            if (k < 0.001) return min(a, b);
            float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
            return mix(b, a, h) - k * h * (1.0 - h);
        }

        void main(){
            vec2 fpx = gl_FragCoord.xy;
            int cnt = int(uCount + 0.5);
            if (cnt <= 0){ fragColor = vec4(0.0); return; }

            float d = 1e9, dmin = 1e9;
            for (int i = 0; i < cnt; i++){
                vec4 c0 = texelFetch(Sampler2, ivec2(0, i), 0);
                vec4 c1 = texelFetch(Sampler2, ivec2(1, i), 0);
                vec2 eh = vec2(c0.z * smoothstep(0.0, 1.0, clamp(c1.y, 0.0, 1.0)), c0.w);
                if (eh.x < 0.5) continue;
                float di = sdBox(fpx - c0.xy, eh, min(c1.x, min(eh.x, eh.y)), c1.z > 1.5 ? c1.z : uExpo);
                d = smin(d, di, uMelt);
                dmin = min(dmin, di);
            }
            vec2 centre = vec2(0.0);
            float weights = 0.0;
            for (int i = 0; i < cnt; i++){
                vec4 c0 = texelFetch(Sampler2, ivec2(0, i), 0);
                vec4 c1 = texelFetch(Sampler2, ivec2(1, i), 0);
                vec2 eh = vec2(c0.z * smoothstep(0.0, 1.0, clamp(c1.y, 0.0, 1.0)), c0.w);
                if (eh.x < 0.5) continue;
                float di = sdBox(fpx - c0.xy, eh, min(c1.x, min(eh.x, eh.y)), c1.z > 1.5 ? c1.z : uExpo);
                float w = exp(-(di - dmin) / max(0.3 * uHalfMin, 1.0));
                centre += c0.xy * w;
                weights += w;
            }
            centre = weights > 0.0 ? centre / weights : fpx;

            float aa = max(fwidth(d), 1.0);
            float cov = 1.0 - smoothstep(-aa, aa, d);
            float ringMask = uRing.a * (1.0 - smoothstep(uRingShape.y * 0.5, uRingShape.y * 0.5 + aa, abs(d - uRingShape.x)));
            if (cov <= 0.002 && ringMask <= 0.002){ fragColor = vec4(0.0); return; }

            float band = max(uBand * uHalfMin, 2.5);
            float eg   = 1.0 - clamp(abs(d) / band, 0.0, 1.0);
            float rim  = pow(eg, uRimPow);
            vec2  away = fpx - centre;
            vec2  dir  = dot(away, away) > 1.0 ? normalize(away) : vec2(0.0);
            vec3  col;
            if (uGlass > 0.5){
                vec2 uv = (fpx - uRegion.xy) / uRegion.zw;
                vec2 lensUV = uv + dir * rim * uLens / uRegion.zw;
                vec3 blurBody  = texture(Sampler0, lensUV).rgb;
                vec3 sharpBody = texture(Sampler1, lensUV).rgb;
                col = mix(blurBody, sharpBody, uClarity);
                col = mix(col, sharpBody, rim * clamp(uFrost, 0.0, 1.0));
                float lum = dot(col, vec3(0.2126, 0.7152, 0.0722));
                col = mix(vec3(lum), col, uSaturate);
                col = clamp(uAnchor + (col - uAnchor) * uVivid, 0.0, 1.0);
            } else {
                col = uBase;
            }
            float facing = dot(dir, normalize(uLightDir + vec2(1e-4))) * 0.5 + 0.5;
            col = mix(col, uRim.rgb, clamp(rim * uLipLight * mix(0.35, 1.0, facing), 0.0, 1.0));
            col = mix(col, uTint.rgb, clamp(uTint.a, 0.0, 1.0));

            float edge = clamp(1.0 - (-d) / max(uRimW, 0.5), 0.0, 1.0) * cov;
            float spec = pow(clamp(dot(dir, normalize(uLightDir + vec2(1e-4))) * 0.5 + 0.5, 0.0, 1.0), 3.0) * uSpecular;
            vec3  rimCol = mix(uRim.rgb, vec3(1.0), spec);
            col = mix(col, rimCol, edge * uRim.a);

            float ringA = ringMask * (1.0 - cov);
            vec4 premul = vec4(col * cov, cov);
            premul = vec4(uRing.rgb * ringA, ringA) + premul * (1.0 - ringA);
            fragColor = premul * uAlpha;
        }
    """.trimIndent()

    val BLUR = HEADER + """
        in vec2 TexCoord;
        uniform sampler2D Sampler0;
        uniform vec2  uHalfTexelSize;
        uniform vec2  uAxis;
        const int   kSize = 15;
        const float sigma = 6.93;
        out vec4 fragColor;
        float normpdf(float x, float s) {
            return 0.39894 * exp(-0.5 * x * x / (s * s)) / s;
        }
        void main() {
            vec3 res = vec3(0.0);
            float Z  = 0.0;
            vec2 stepUV = uHalfTexelSize * 2.0 * uAxis;
            for (int i = -kSize; i <= kSize; i++) {
                float w = normpdf(float(i), sigma);
                Z += w;
                res += w * texture(Sampler0, TexCoord + stepUV * float(i)).rgb;
            }
            fragColor = vec4(res / Z, 1.0);
        }
    """.trimIndent()

    val BACKDROP = HEADER + """
        uniform vec2  viewport;
        uniform vec2  uOrigin;
        uniform float uScale;
        uniform float uPx;
        uniform float uTime;
        uniform int   uMode;
        uniform vec3  uHue;
        uniform int   uMassCount;
        uniform vec3  uMass[64];
        uniform vec3  uBase;
        uniform vec3  uInk;
        uniform vec4  uPanel;
        uniform float uRadius;
        uniform float uExpo;
        uniform float uAlpha;
        uniform sampler2D uNoise;
        out vec4 fragColor;

        float noise(vec2 x) {
            vec2 i = floor(x), f = fract(x);
            f = f * f * (3.0 - 2.0 * f);
            ivec2 a = ivec2(mod(i, 256.0)), b = ivec2(mod(i + 1.0, 256.0));
            return mix(mix(texelFetch(uNoise, a, 0).r, texelFetch(uNoise, ivec2(b.x, a.y), 0).r, f.x),
                       mix(texelFetch(uNoise, ivec2(a.x, b.y), 0).r, texelFetch(uNoise, b, 0).r, f.x), f.y);
        }

        float fbm(vec2 p, int octaves) {
            float sum = 0.0, amp = 0.5, norm = 0.0;
            for (int i = 0; i < octaves; i++) {
                sum += amp * noise(p);
                norm += amp;
                p = mat2(1.6, 1.2, -1.2, 1.6) * p + vec2(3.1, 7.7);
                amp *= 0.5;
            }
            return sum / norm;
        }

        float field(vec2 world, int octaves) {
            vec2 p = world / 240.0;
            float t = uTime * 0.012;
            vec2 warp = vec2(fbm(p + vec2(0.0, t), 2), fbm(p + vec2(4.7, 1.9) - vec2(t, 0.0), 2)) - 0.5;
            return fbm(p + 0.9 * warp + vec2(0.35 * t, -0.25 * t), octaves);
        }

        vec2 cumulus(vec2 world, float t) {
            vec2 p = world / 560.0;
            vec2 wind = vec2(t, 0.35 * t);
            vec2 w = vec2(fbm(p * 0.55 + wind * 0.4, 2), fbm(p * 0.55 + vec2(3.1, 1.7) - wind * 0.3, 2)) - 0.5;
            vec2 q = p + 0.28 * w + wind;
            float body = fbm(q, 5);
            float billow = 1.0 - abs(2.0 * fbm(q * 2.6 + vec2(7.0, 2.0) - wind * 1.4, 3) - 1.0);
            float d = body * 0.78 + billow * 0.22;
            float towardLight = fbm(q + vec2(-0.035, 0.05), 5) * 0.78 + billow * 0.22;
            float coverage = smoothstep(0.44, 0.74, d);
            float light = clamp((d - towardLight) * 7.0 + 0.5, 0.0, 1.0);
            return vec2(coverage, light);
        }

        vec3 warp(vec2 world) {
            vec2 shift = vec2(0.0);
            float depth = 0.0;
            for (int i = 0; i < uMassCount; i++) {
                vec2 d = world - uMass[i].xy;
                float r = 70.0, dd = dot(d, d) + 1e-3, len = sqrt(dd);
                float falloff = r * r * r / pow(dd + r * r, 1.5);
                shift += d / len * (0.75 * uMass[i].z * len * falloff);
                depth += uMass[i].z * r * r / (dd + r * r);
            }
            return vec3(world + shift, depth);
        }

        float gridLines(vec2 g, float spacing, float halfWidth) {
            vec2 cell = g / spacing;
            vec2 fw = max(fwidth(cell), vec2(1e-5));
            vec2 dist = abs(fract(cell + 0.5) - 0.5) / fw;
            float line = 1.0 - smoothstep(halfWidth - 0.5, halfWidth + 0.5, min(dist.x, dist.y));
            float crowd = 1.0 - smoothstep(0.08, 0.2, max(fw.x, fw.y));
            return line * crowd;
        }

        float hash(vec2 p) {
            vec3 p3 = fract(vec3(p.xyx) * 0.1031);
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }

        void main() {
            vec2 frag = vec2(gl_FragCoord.x, viewport.y - gl_FragCoord.y);
            vec2 c = (uPanel.xy + uPanel.zw) * 0.5, b = (uPanel.zw - uPanel.xy) * 0.5;
            vec2 q = abs(frag - c) - b + uRadius, qq = max(q, 0.0);
            float corner = qq.x > 0.0 || qq.y > 0.0 ? pow(pow(qq.x, uExpo) + pow(qq.y, uExpo), 1.0 / uExpo) : 0.0;
            float mask = clamp(0.5 - (corner + min(max(q.x, q.y), 0.0) - uRadius), 0.0, 1.0) * uAlpha;
            if (mask <= 0.0) discard;

            vec2 world = (frag - uOrigin) / uScale;
            vec3 colour = uBase;
            if (uMode == 1) {
                colour += (field(world, 4) - 0.42) * 0.12;
            } else if (uMode == 2) {
                float h = field(world, 3) * 12.0;
                float fw = max(fwidth(h), 1e-5);
                float d = abs(fract(h + 0.5) - 0.5) / fw;
                float halfWidth = max(0.5, 0.45 * uPx);
                float line = 1.0 - smoothstep(halfWidth - 0.5, halfWidth + 0.5, d);
                float major = 1.0 - step(0.5, mod(floor(h + 0.5), 4.0));
                float sparse = 1.0 - smoothstep(0.05, 0.14, fw);
                colour = mix(colour, uInk, line * sparse * mix(0.035, 0.065, major));
            } else if (uMode == 4) {
                float t = uTime * 0.006;
                vec2 cl = cumulus(world, t);
                float lift = mix(-0.03, 0.1, cl.x) + 0.09 * cl.x * (cl.y - 0.5);
                colour = uBase + (uInk - uBase) * lift + (uHue - uBase) * 0.07 * cl.x;
                vec3 bent = warp(world);
                float halfWidth = max(0.5, 0.42 * uPx);
                float minor = gridLines(bent.xy, 44.0, halfWidth);
                float major = gridLines(bent.xy, 44.0 * 4.0, halfWidth);
                float lines = max(minor * 0.04, major * 0.085) * (1.0 + 0.5 * min(bent.z, 2.0));
                colour = mix(colour, uInk, lines);
                colour = mix(colour, uBase * 0.82, clamp(bent.z, 0.0, 1.5) * 0.28);
            } else if (uMode == 3) {
                vec2 p = world / 420.0;
                float t = uTime * 0.02;
                vec2 q2 = vec2(fbm(p + vec2(0.0, t), 3), fbm(p + vec2(5.2, 1.3) - vec2(0.7 * t, 0.0), 3));
                vec2 r = vec2(fbm(p + 3.0 * q2 + vec2(1.7, 9.2) + 0.15 * t, 3), fbm(p + 3.0 * q2 + vec2(8.3, 2.8) - 0.12 * t, 3));
                float f = fbm(p + 2.5 * r, 4);
                float cloud = smoothstep(0.28, 0.78, f);
                float folds = smoothstep(0.55, 0.95, length(r));
                colour = uBase + (uInk - uBase) * (mix(-0.055, 0.065, cloud) + 0.03 * folds * cloud);
            }
            colour += (hash(floor(gl_FragCoord.xy)) - 0.5) * (3.5 / 255.0);
            fragColor = vec4(colour * mask, mask);
        }
    """.trimIndent()

    /** Full-screen copy of the scene texture (y up in the texture, y down on screen via the quad). */
    val COPY = HEADER + """
        in vec2 TexCoord;
        uniform sampler2D Sampler0;
        out vec4 fragColor;
        void main() { fragColor = vec4(texture(Sampler0, TexCoord).rgb, 1.0); }
    """.trimIndent()

    /** A premultiplied texture drawn with a premultiplied tint. The quad's y-up TexCoord is flipped for bitmaps. */
    val SPRITE = HEADER + """
        in vec2 TexCoord;
        uniform sampler2D Sampler0;
        uniform vec4 uTint;
        out vec4 fragColor;
        void main() { fragColor = texture(Sampler0, vec2(TexCoord.x, 1.0 - TexCoord.y)) * uTint; }
    """.trimIndent()

    /**
     * Icons.outlineImage as a shader: a ring [uGap, uGap + uWidth] px outside a logo's silhouette, read from a distance
     * field (texels past the edge, encoded 0.5 + d / (2 * range)) scaled to the size the logo is drawn at.
     */
    val OUTLINE = HEADER + """
        in vec2 TexCoord;
        uniform sampler2D Sampler0;
        uniform float uRange;     // texels the encoding spans each way
        uniform float uPxPerTexel;
        uniform float uGap;       // px
        uniform float uWidth;     // px
        uniform vec4 uTint;       // premultiplied
        out vec4 fragColor;
        void main() {
            float enc = texture(Sampler0, vec2(TexCoord.x, 1.0 - TexCoord.y)).r;
            float d = (enc - 0.5) * 2.0 * uRange * uPxPerTexel;
            float a = clamp(d - uGap + 0.5, 0.0, 1.0) * clamp(uGap + uWidth - d + 0.5, 0.0, 1.0);
            fragColor = uTint * a;
        }
    """.trimIndent()

    /** Links: triangle strips in framebuffer px (y down) with premultiplied vertex colours. */
    val COLOR_VERTEX = HEADER + """
        layout(location = 0) in vec2 position;
        layout(location = 1) in vec4 colour;
        uniform vec2 viewport;
        out vec4 vColour;
        void main() {
            gl_Position = vec4(position.x / viewport.x * 2.0 - 1.0, 1.0 - position.y / viewport.y * 2.0, 0.0, 1.0);
            vColour = colour;
        }
    """.trimIndent()

    val COLOR = HEADER + """
        in vec4 vColour;
        out vec4 fragColor;
        void main() { fragColor = vColour; }
    """.trimIndent()
}
