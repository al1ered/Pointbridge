import org.lwjgl.BufferUtils;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import static org.lwjgl.opengl.GL33C.*;

/**
 * Liquid glass for the team canvas (melted bubbles) and for glass panels such as the context menu
 * over a grouped agent. It is nilmod's own "Liquid Glass": an opaque frosted body of the blurred
 * backdrop with a refractive lip that pulls what lies just outside into the edge, a translucent
 * panel tint on top and the Arraylist Liquid style's thin rim.
 *
 * <p>Ported from nilmod (read-only sources):
 * <ul>
 *   <li>{@code src/main/resources/assets/nil/shaders/core/rect/glass_rect.fsh} ("Liquid Glass", rockstar
 *       v6) — the shading: body = blurred scene leaning 15% to the sharp one; a rim band
 *       max(0.11 × short half-size, 2.5 px) with a cubic mask; the sample pushed outward along the
 *       direction from the panel centre by uLens × 0.5; the sharp scene leaning into that lip by
 *       uFrost; then mix(col, panel colour, uMix). Driven as {@code NilKawaseBlur} does: uLens =
 *       Glass Refraction 0.6 × 0.30, uFrost 0.15, uMix = Blend 0.60 ({@code HudSettings}).</li>
 *   <li>{@code src/main/resources/assets/nil/shaders/include/common.glsl} — {@code rsdBoxSq}, the
 *       superellipse rounded box, so glass panels get the same squircle corners as Render2D.</li>
 *   <li>{@code src/main/resources/assets/nil/shaders/core/post/nil_liquid.fsh} and
 *       {@code src/main/java/nilware/nil/util/render/shader/LiquidShader.java} — the melted SDF
 *       (smin of prims in an RGBA32F texture, framebuffer px y up), AA from screen derivatives, and
 *       the thin rim with its light-facing highlight as {@code Arraylist} drives it (specular 0.35,
 *       light 0.4, 0.9).</li>
 *   <li>{@code src/main/resources/assets/nil/shaders/core/post/blur/downscale.fsh} + {@code upscale.fsh}
 *       and {@code NilKawaseBlur.java} — the Gaussian chain (kSize 15, sigma 8, one H+V pair per Blur
 *       Strength unit, default 3) and the sharp snapshot next to the blurred copy.</li>
 * </ul>
 *
 * <p>Pointbridge changes: plain GLSL 330 core; snapshots cover only the rectangle a surface needs
 * (the canvas for bubbles, the panel plus its lip reach for panels), so backdrop UVs are relative to
 * it; the blur runs once at half resolution with the sigma of nilmod's three full-resolution pairs
 * (8 px × √3, i.e. 6.9 half-resolution texels); a melted bubble refracts along the direction from
 * a blend of its members' centres (the panel centre, for a panel); bubbles and panels share
 * glass_rect's scene-UV lip distort (so the same share of the framebuffer), with the lip band a
 * fraction of the short half-size; no glow or shimmer; a 1px ring outside for selection and drop targets.
 * Output is premultiplied for {@link GpuContext}'s blend. If anything fails to compile,
 * {@link #ready()} is false and the caller draws flat shapes.
 */
final class LiquidGlass implements AutoCloseable {
    /** Look of one surface. Colours are ARGB (final, already themed by the caller); lengths are UI units. */
    static final class Style {
        /** glass_rect's gradient colour (nilmod's panel background) and uMix (HudSettings Blend). */
        int tint = 0xff0e0e0e;
        float blend = .6f;
        /** Glass Refraction slider (glass_rect uLens = refraction × 0.30), body clarity and lip crispness (uFrost). */
        float refraction = .6f, clarity = .15f, frost = .15f;
        /** Refracting lip depth as a fraction of the short half-size (glass_rect: 0.11) and its falloff power (3). */
        float band = .11f, rimPower = 3;
        /** Saturation and contrast (around the canvas colour) of what the glass refracts; 1 leaves it as is. */
        float saturate = 1, vivid = 1;
        /**
         * Lip reach in short half-sizes (0 = glass_rect's scene-UV distort) and the light the lip catches
         * (0..1, toward the rim colour, strongest facing the light) so the edge reads over a flat backdrop.
         */
        float reach = 0, lipLight = 0;
        /** nil_liquid rim: colour (alpha = strength), width, specular toward white and the light direction. */
        int rim = 0x59ffffff;
        float rimWidth = 1, specular = .35f, lightX = .4f, lightY = .9f;
        /** A bubble's short half-size (one member's glass radius), melt width, ring offset and width. */
        float halfSize = 23, melt = 14, ringOffset = 4.5f, ringWidth = 1;
        int ring;
        float alpha = 1;
    }


    private static final String VERTEX = """
            #version 330 core
            layout(location = 0) in vec2 corner;
            uniform vec4 rect;      // x0, y0, x1, y1 in framebuffer px, y down
            uniform vec2 viewport;
            out vec2 TexCoord;      // 0..1 over the quad, y up
            void main() {
                vec2 p = mix(rect.xy, rect.zw, corner);
                gl_Position = vec4(p.x / viewport.x * 2.0 - 1.0, 1.0 - p.y / viewport.y * 2.0, 0.0, 1.0);
                TexCoord = vec2(corner.x, 1.0 - corner.y);
            }
            """;

    // nil_liquid.fsh's melted SDF shaded as rect/glass_rect.fsh — see the class comment.
    private static final String LIQUID = """
            #version 330 core

            uniform sampler2D Sampler0;   // blurred scene  — body / frost
            uniform sampler2D Sampler1;   // sharp scene    — clarity and the crisp lip
            uniform sampler2D Sampler2;   // prims: texel(0,i)=center.xy,half.xy  texel(1,i)=cornerR,weight,-,-

            uniform vec4  uRegion;        // snapshot rectangle: x, y (y-up), w, h in framebuffer px
            uniform float uCount;         // prim count (as float)
            uniform float uMelt;          // smooth-union k, px
            uniform float uExpo;          // corner superellipse exponent (2 = circular; common.glsl rsdBoxSq)
            uniform float uAlpha;         // global multiply
            uniform float uGlass;         // 1 = backdrop captured, 0 = plain tinted body
            uniform vec3  uBase;          // body colour when there is no snapshot
            uniform vec4  uTint;          // glass_rect gradient colour RGB, a = uMix
            uniform vec2  uLens;          // glass_rect uLens * 0.5 as px per axis at the very rim
            uniform float uHalfMin;       // short half-size, px (rim band)
            uniform float uClarity;       // glass_rect clarity
            uniform float uSaturate;      // Pointbridge: saturation of what the glass shows (1 = as is)
            uniform float uVivid;         // Pointbridge: contrast of what the glass shows around the canvas colour
            uniform vec3  uAnchor;        // Pointbridge: the canvas colour that contrast pivots on
            uniform float uBand;          // lip band fraction of the short half-size (glass_rect 0.11)
            uniform float uRimPow;        // lip falloff power (glass_rect 3)
            uniform float uLipLight;      // Pointbridge: light caught in the lip
            uniform float uFrost;         // glass_rect uFrost: sharp scene leaning into the lip
            uniform vec4  uRim;           // nil_liquid rim colour RGB, a = strength
            uniform float uRimW;          // rim band width, px
            uniform float uSpecular;      // rim highlight toward white where it faces the light
            uniform vec2  uLightDir;
            uniform vec4  uRing;          // Pointbridge: 1px outline ring colour RGB, a = strength
            uniform vec2  uRingShape;     // Pointbridge: ring offset outside the surface, ring width (px)

            out vec4 fragColor;

            // common.glsl rsdBoxSq: superellipse rounded box, gradient-normalised so AA stays ~1px.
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
                vec2 fpx = gl_FragCoord.xy;                 // framebuffer px, y-up
                int cnt = int(uCount + 0.5);
                if (cnt <= 0){ fragColor = vec4(0.0); return; }

                // ── melted distance field (nil_liquid) ──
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
                // glass_rect refracts along the direction from the panel centre. A melted bubble's centre is a
                // blend of its members' centres weighted toward the nearest, so necks bend outward smoothly.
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

                // AA from screen derivatives, in uniform control flow before any early-out.
                float aa = max(fwidth(d), 1.0);
                float cov = 1.0 - smoothstep(-aa, aa, d);
                float ringMask = uRing.a * (1.0 - smoothstep(uRingShape.y * 0.5, uRingShape.y * 0.5 + aa, abs(d - uRingShape.x)));
                if (cov <= 0.002 && ringMask <= 0.002){ fragColor = vec4(0.0); return; }

                // ── glass_rect ──
                float band = max(uBand * uHalfMin, 2.5);
                float eg   = 1.0 - clamp(abs(d) / band, 0.0, 1.0);    // 1 at the rim -> 0 inside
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
                    // Pointbridge: the glass shows a more vivid, more saturated version of what is behind it.
                    float lum = dot(col, vec3(0.2126, 0.7152, 0.0722));
                    col = mix(vec3(lum), col, uSaturate);
                    col = clamp(uAnchor + (col - uAnchor) * uVivid, 0.0, 1.0);
                } else {
                    col = uBase;
                }
                // Pointbridge: the lip catches light (more on the side facing it), so the glass has a visible
                // thick edge even where there is little behind it to bend.
                float facing = dot(dir, normalize(uLightDir + vec2(1e-4))) * 0.5 + 0.5;
                col = mix(col, uRim.rgb, clamp(rim * uLipLight * mix(0.35, 1.0, facing), 0.0, 1.0));
                col = mix(col, uTint.rgb, clamp(uTint.a, 0.0, 1.0));

                // ── nil_liquid rim + light-facing highlight ──
                float edge = clamp(1.0 - (-d) / max(uRimW, 0.5), 0.0, 1.0) * cov;
                float spec = pow(clamp(dot(dir, normalize(uLightDir + vec2(1e-4))) * 0.5 + 0.5, 0.0, 1.0), 3.0) * uSpecular;
                vec3  rimCol = mix(uRim.rgb, vec3(1.0), spec);
                col = mix(col, rimCol, edge * uRim.a);

                // Opaque body (glass_rect: the transparency is the backdrop baked in), ring over transparent
                // space, premultiplied for the UI blend.
                float ringA = ringMask * (1.0 - cov);
                vec4 premul = vec4(col * cov, cov);
                premul = vec4(uRing.rgb * ringA, ringA) + premul * (1.0 - ringA);
                fragColor = premul * uAlpha;
            }
            """;

    // blur/downscale.fsh (horizontal) and blur/upscale.fsh (vertical) as one program with an axis.
    private static final String BLUR = """
            #version 330 core

            in vec2 TexCoord;

            uniform sampler2D Sampler0;
            uniform vec2  uHalfTexelSize; // 0.5 / texSize (full-texel = *2 below)
            uniform vec2  uAxis;          // (1,0) horizontal pass, (0,1) vertical pass
            uniform int   uRadius;        // taps each side (15 at half resolution)
            uniform float uSigma;         // in texels of the texture being blurred

            out vec4 fragColor;

            float normpdf(float x, float s) {
                return 0.39894 * exp(-0.5 * x * x / (s * s)) / s;
            }

            void main() {
                vec3 res = vec3(0.0);
                float Z  = 0.0;
                vec2 stepUV = uHalfTexelSize * 2.0 * uAxis;
                for (int i = -uRadius; i <= uRadius; i++) {
                    float w = normpdf(float(i), uSigma);
                    Z += w;
                    res += w * texture(Sampler0, TexCoord + stepUV * float(i)).rgb;
                }
                fragColor = vec4(res / Z, 1.0);
            }
            """;
    /** nilmod: sigma 8 px, 3 H+V pairs at full resolution = 8√3 px = 6.93 half-resolution texels (13.9 px), over 15 taps each side. */
    private static final float BLUR_SIGMA_HALF = 6.93f;
    /**
     * How far the frost's copy is reduced before blurring: 4 blurs a quarter-resolution copy (made in two halvings, so fine
     * lines average instead of flickering) with the same sigma in pixels, a sixth of the work of the half-resolution blur;
     * 2 is nilmod's half-resolution path. The result is the same within a level or two (tests compare the two).
     */
    static int blurDivisor = 4;

    // Pointbridge backdrop: a slowly drifting monochrome field anchored to world coordinates, so it pans
    // and zooms with the canvas and the glass has something to refract. Mode 1 (grain) shades the
    // canvas by a few percent; mode 2 (contours) draws faint topographic lines of the same field.
    // Value noise reads a small random texture with texelFetch and interpolates in float precision
    // (hardware filtering steps would show as kinks in the contour lines).
    private static final String BACKDROP = """
            #version 330 core
            uniform vec2  viewport;
            uniform vec2  uOrigin;     // framebuffer px (y down) of world (0,0)
            uniform float uScale;      // framebuffer px per world unit
            uniform float uPx;         // framebuffer px per UI unit
            uniform float uTime;       // seconds, frozen when motion is reduced
            uniform int   uMode;       // 1 grain, 2 contours, 3 smoke, 4 gravity (clouds under a warped grid)
            uniform vec3  uHue;        // gravity: faint tint in the cloud highlights (the glass saturates it)
            uniform int   uMassCount;  // gravity: masses warping the grid
            uniform vec3  uMass[64];   // gravity: world x, y, weight
            uniform vec3  uBase;       // canvas colour
            uniform vec3  uInk;        // contour line colour
            uniform vec4  uPanel;      // panel rect x0, y0, x1, y1 (y down)
            uniform float uRadius;     // squircle corner radius, px (matches Render2D)
            uniform float uExpo;       // squircle exponent (2 = circular)
            uniform float uAlpha;
            uniform sampler2D uNoise;  // 256x256 random bytes
            uniform int   uLayer;      // 0 all here; 1 only the soft field, into a coarse texture; 2 the soft field read from uSoft
            uniform sampler2D uSoft;   // the coarse soft field (layer 2)
            uniform vec2  uSoftOrigin; // framebuffer px (y down) of the coarse texture's first texel corner
            uniform float uSoftScale;  // framebuffer px per coarse texel
            uniform vec2  uSoftSize;   // the coarse texture's size, texels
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

            // Soft, slow cumulus: a gently warped fbm with billowed detail, lit from the upper left by
            // comparing the density with a sample shifted toward the light. Returns coverage and light.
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

            // Space-time: each mass pulls the grid toward itself (a narrow well that falls off with distance cubed),
            // so lines bend around agents and bubbles. Also returns how deep in a well the point is.
            vec3 warp(vec2 world) {
                vec2 shift = vec2(0.0);
                float depth = 0.0;
                for (int i = 0; i < uMassCount; i++) {
                    vec2 d = world - uMass[i].xy;
                    float r = GRAVITY_RADIUS, dd = dot(d, d) + 1e-3, len = sqrt(dd);
                    float falloff = r * r * r / pow(dd + r * r, 1.5);
                    shift += d / len * (GRAVITY_PULL * uMass[i].z * len * falloff);
                    depth += uMass[i].z * r * r / (dd + r * r);
                }
                return vec3(world + shift, depth);
            }

            float gridLines(vec2 g, float spacing, float halfWidth) {
                vec2 cell = g / spacing;
                vec2 fw = max(fwidth(cell), vec2(1e-5));
                vec2 dist = abs(fract(cell + 0.5) - 0.5) / fw;
                float line = 1.0 - smoothstep(halfWidth - 0.5, halfWidth + 0.5, min(dist.x, dist.y));
                float crowd = 1.0 - smoothstep(0.08, 0.2, max(fw.x, fw.y));   // fade where cells get tiny
                return line * crowd;
            }

            // The smooth part of a backdrop (everything but lines and grain): clouds, smoke or the grain field. It varies over
            // tens of pixels, so it can be evaluated on a coarse grid and interpolated; a single value noise costs 4 fetches.
            vec2 softValues(vec2 world) {
                if (uMode == 4) return cumulus(world, uTime * 0.006);
                if (uMode == 3) {
                    // Dark clouds: a slow, twice domain-warped fbm (smoke folding over itself), shaded from deeper than
                    // the canvas to a soft haze toward the ink, with a little extra light along the folds. The glass
                    // bends these shapes, so the refraction always has something to show.
                    vec2 p = world / 420.0;
                    float t = uTime * 0.02;
                    vec2 q = vec2(fbm(p + vec2(0.0, t), 3), fbm(p + vec2(5.2, 1.3) - vec2(0.7 * t, 0.0), 3));
                    vec2 r = vec2(fbm(p + 3.0 * q + vec2(1.7, 9.2) + 0.15 * t, 3), fbm(p + 3.0 * q + vec2(8.3, 2.8) - 0.12 * t, 3));
                    float f = fbm(p + 2.5 * r, 4);
                    return vec2(smoothstep(0.28, 0.78, f), smoothstep(0.55, 0.95, length(r)));
                }
                return vec2(field(world, 4), 0.0);
            }

            float hash(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            void main() {
                if (uLayer == 1) {
                    // Texel row 0 is the top of the region, so rows follow framebuffer y downward.
                    vec2 world = (uSoftOrigin + gl_FragCoord.xy * uSoftScale - uOrigin) / uScale;
                    fragColor = vec4(softValues(world), 0.0, 1.0);
                    return;
                }
                vec2 frag = vec2(gl_FragCoord.x, viewport.y - gl_FragCoord.y);
                vec2 c = (uPanel.xy + uPanel.zw) * 0.5, b = (uPanel.zw - uPanel.xy) * 0.5;
                vec2 q = abs(frag - c) - b + uRadius, qq = max(q, 0.0);
                float corner = qq.x > 0.0 || qq.y > 0.0 ? pow(pow(qq.x, uExpo) + pow(qq.y, uExpo), 1.0 / uExpo) : 0.0;
                float mask = clamp(0.5 - (corner + min(max(q.x, q.y), 0.0) - uRadius), 0.0, 1.0) * uAlpha;
                if (mask <= 0.0) discard;

                vec2 world = (frag - uOrigin) / uScale;
                vec3 colour = uBase;
                vec2 soft = uMode == 2 ? vec2(0.0)
                        : uLayer == 2 ? texture(uSoft, (frag - uSoftOrigin) / (uSoftScale * uSoftSize)).rg
                        : softValues(world);
                if (uMode == 1) {
                    colour += (soft.x - 0.42) * GRAIN_FIELD;    // the warped field averages about 0.42
                } else if (uMode == 2) {
                    float h = field(world, 3) * CONTOUR_LEVELS;
                    float fw = max(fwidth(h), 1e-5);
                    float d = abs(fract(h + 0.5) - 0.5) / fw;             // px to the nearest level
                    float halfWidth = max(0.5, 0.45 * uPx);
                    float line = 1.0 - smoothstep(halfWidth - 0.5, halfWidth + 0.5, d);
                    float major = 1.0 - step(0.5, mod(floor(h + 0.5), 4.0));
                    float sparse = 1.0 - smoothstep(0.05, 0.14, fw);      // fade where lines crowd together
                    colour = mix(colour, uInk, line * sparse * mix(CONTOUR_MINOR, CONTOUR_MAJOR, major));
                } else if (uMode == 4) {
                    vec2 c = soft;
                    float lift = mix(GRAVITY_SKY, GRAVITY_CLOUD, c.x) + GRAVITY_LIGHT * c.x * (c.y - 0.5);
                    colour = uBase + (uInk - uBase) * lift + (uHue - uBase) * GRAVITY_HUE * c.x;
                    vec3 bent = warp(world);
                    float halfWidth = max(0.5, 0.42 * uPx);
                    float minor = gridLines(bent.xy, GRAVITY_CELL, halfWidth);
                    float major = gridLines(bent.xy, GRAVITY_CELL * 4.0, halfWidth);
                    float lines = max(minor * GRAVITY_MINOR, major * GRAVITY_MAJOR) * (1.0 + 0.5 * min(bent.z, 2.0));
                    colour = mix(colour, uInk, lines);
                    colour = mix(colour, uBase * 0.82, clamp(bent.z, 0.0, 1.5) * GRAVITY_WELL);
                } else if (uMode == 3) {
                    float cloud = soft.x, folds = soft.y;
                    colour = uBase + (uInk - uBase) * (mix(CLOUD_LOW, CLOUD_HIGH, cloud) + CLOUD_FOLD * folds * cloud);
                }
                colour += (hash(floor(gl_FragCoord.xy)) - 0.5) * GRAIN;
                fragColor = vec4(colour * mask, mask);
            }
            """
            .replace("GRAIN_FIELD", "0.12").replace("CONTOUR_LEVELS", "12.0").replace("CONTOUR_MINOR", "0.035")
            .replace("CONTOUR_MAJOR", "0.065").replace("CLOUD_LOW", "-0.055").replace("CLOUD_HIGH", "0.065")
            .replace("CLOUD_FOLD", "0.03").replace("GRAVITY_RADIUS", "70.0").replace("GRAVITY_PULL", "0.75")
            .replace("GRAVITY_SKY", "-0.03").replace("GRAVITY_CLOUD", "0.1").replace("GRAVITY_LIGHT", "0.09")
            .replace("GRAVITY_HUE", "0.07").replace("GRAVITY_CELL", "44.0").replace("GRAVITY_MINOR", "0.04")
            .replace("GRAVITY_MAJOR", "0.085").replace("GRAVITY_WELL", "0.28").replace("GRAIN", "(3.5 / 255.0)");

    /** Canvas backdrops, in the order Settings lists them. */
    static final int BACKDROP_GRAVITY = 0, BACKDROP_SMOKE = 1, BACKDROP_GRAIN = 2, BACKDROP_CONTOURS = 3, BACKDROP_PLAIN = 4;
    static final int MAX_MASSES = 64;

    /** A captured backdrop: a full-resolution sharp copy and a half-resolution blurred copy of a framebuffer rectangle. */
    private static final class Snapshot {
        int sharpTex, halfTex, halfFbo;
        final int[] blurTex = new int[2], blurFbo = new int[2];
        int w, h, blurW, blurH, halfW, halfH, divisor;
        float x, y;
        boolean captured;
    }

    private int liquid, blur, backdrop, vao, vbo;
    private int primTex, noiseTex;
    /**
     * The backdrop's soft field on a coarse grid ({@link #SOFT_TEXEL} framebuffer px per texel) anchored to the world, so
     * panning slides it instead of re-sampling it. Redrawn only when what it shows changes (the clock, the zoom, a
     * different stretch of the world); a still canvas reuses it.
     */
    private int softTex, softFbo, softAllocW, softAllocH;
    private final double[] softKey = new double[7];
    static final float SOFT_TEXEL = 3;
    /** Off draws the soft field at full resolution (tests compare the two). */
    static boolean coarseSoftField = true;
    /** The canvas (for bubbles) and a panel's own snapshot, kept apart so neither reallocates the other every frame. */
    private final Snapshot canvasShot = new Snapshot(), panelShot = new Snapshot();
    private boolean ready;
    private FloatBuffer primBuffer = BufferUtils.createFloatBuffer(8 * 32);

    /** Compiles the programs. Runs mid-frame, so the context's batch is flushed first and its state restored after. */
    LiquidGlass(GpuContext gpu) {
        gpu.flush();
        try {
            liquid = program(VERTEX, LIQUID);
            blur = program(VERTEX, BLUR);
            backdrop = program(VERTEX, BACKDROP);
            vao = glGenVertexArrays();
            vbo = glGenBuffers();
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glBufferData(GL_ARRAY_BUFFER, new float[]{0, 0, 1, 0, 0, 1, 1, 1}, GL_STATIC_DRAW);
            glEnableVertexAttribArray(0);
            glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0);
            primTex = texture(GL_NEAREST);
            for (Snapshot shot : new Snapshot[]{canvasShot, panelShot}) {
                shot.sharpTex = texture(GL_LINEAR);
                shot.halfTex = texture(GL_LINEAR);
                shot.halfFbo = glGenFramebuffers();
                for (int i = 0; i < 2; i++) {
                    shot.blurTex[i] = texture(GL_LINEAR);
                    shot.blurFbo[i] = glGenFramebuffers();
                }
            }
            noiseTex = noiseTexture();
            softTex = texture(GL_LINEAR);
            softFbo = glGenFramebuffers();
            ready = true;
        } catch (RuntimeException e) {
            System.err.println("Pointbridge: liquid glass unavailable, drawing flat bubbles instead: " + e.getMessage());
            ready = false;
        }
        while (glGetError() != GL_NO_ERROR) { /* a failed compile must not fail the frame's error check */ }
        gpu.resumeAfterExternalProgram();
    }

    boolean ready() { return ready; }

    private static int program(String vertexSource, String fragmentSource) {
        int vertex = shader(GL_VERTEX_SHADER, vertexSource), fragment = shader(GL_FRAGMENT_SHADER, fragmentSource);
        int program = glCreateProgram();
        glAttachShader(program, vertex);
        glAttachShader(program, fragment);
        glLinkProgram(program);
        glDeleteShader(vertex);
        glDeleteShader(fragment);
        if (glGetProgrami(program, GL_LINK_STATUS) == 0) {
            String log = glGetProgramInfoLog(program);
            glDeleteProgram(program);
            throw new IllegalStateException(log);
        }
        return program;
    }

    private static int shader(int type, String source) {
        int s = glCreateShader(type);
        glShaderSource(s, source);
        glCompileShader(s);
        if (glGetShaderi(s, GL_COMPILE_STATUS) == 0) {
            String log = glGetShaderInfoLog(s);
            glDeleteShader(s);
            throw new IllegalStateException(log);
        }
        return s;
    }

    private static int texture(int filter) {
        int id = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, id);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return id;
    }

    private static void quad(int program, float x0, float y0, float x1, float y1, float viewportW, float viewportH) {
        glUniform4f(glGetUniformLocation(program, "rect"), x0, y0, x1, y1);
        glUniform2f(glGetUniformLocation(program, "viewport"), viewportW, viewportH);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }

    /** Framebuffer pixels per UI unit under the context's current transform. */
    static float unitScale(GpuContext gpu) {
        return (float) Math.hypot(gpu.deviceX(1, 0) - gpu.deviceX(0, 0), gpu.deviceY(1, 0) - gpu.deviceY(0, 0));
    }

    /** 256x256 random bytes for the backdrop's value noise (fixed seed, so the canvas looks the same every run). */
    private static int noiseTexture() {
        ByteBuffer bytes = BufferUtils.createByteBuffer(256 * 256);
        java.util.SplittableRandom random = new java.util.SplittableRandom(0x5eed);
        for (int i = 0; i < 256 * 256; i++) bytes.put((byte) random.nextInt(256));
        bytes.flip();
        int id = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, id);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, 256, 256, 0, GL_RED, GL_UNSIGNED_BYTE, bytes);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        return id;
    }

    // ── Backdrop ──────────────────────────────────────────────────────────

    /**
     * Fills a panel (UI units) with the canvas backdrop in {@code mode} ({@link #BACKDROP_GRAIN} or
     * {@link #BACKDROP_CONTOURS}; plain draws nothing). {@code originX/Y} is where world (0,0) lands
     * and {@code zoom} the UI units per world unit. {@code radius} is the panel's corner radius as
     * passed to Render2D, so the squircle edge matches the panel underneath.
     */
    void backdrop(GpuContext gpu, int mode, float x, float y, float w, float h, float radius, float originX, float originY,
                  float zoom, double time, int base) {
        backdrop(gpu, mode, x, y, w, h, radius, originX, originY, zoom, time, base, null, 0);
    }

    /** As above; {@code masses} holds world x, y and weight per mass for the gravity grid. */
    void backdrop(GpuContext gpu, int mode, float x, float y, float w, float h, float radius, float originX, float originY,
                  float zoom, double time, int base, float[] masses, int massCount) {
        if (!ready || mode == BACKDROP_PLAIN) return;
        gpu.flush();
        float s = unitScale(gpu);
        float x0 = gpu.deviceX(x, y), y0 = gpu.deviceY(x, y), x1 = gpu.deviceX(x + w, y + h), y1 = gpu.deviceY(x + w, y + h);
        float sm = Render2D.smoothingFor(radius, w, h);
        glUseProgram(backdrop);
        glBindVertexArray(vao);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, noiseTex);
        glUniform1i(glGetUniformLocation(backdrop, "uNoise"), 0);
        int shaderMode = switch (mode) {
            case BACKDROP_CONTOURS -> 2;
            case BACKDROP_SMOKE -> 3;
            case BACKDROP_GRAVITY -> 4;
            default -> 1;
        };
        glUniform1i(glGetUniformLocation(backdrop, "uMode"), shaderMode);
        float scale = Math.max(1e-3f, zoom * s), originDX = gpu.deviceX(originX, originY), originDY = gpu.deviceY(originX, originY);
        float t = (float) (time % 100_000);
        // Contour lines need their field at full resolution; every other backdrop draws its soft part coarsely first.
        boolean layered = shaderMode != 2 && coarseSoftField;
        if (layered) softLayer(gpu, shaderMode, Math.min(x0, x1), Math.min(y0, y1), Math.max(x0, x1), Math.max(y0, y1), originDX, originDY, scale, s, t);
        glUniform1i(glGetUniformLocation(backdrop, "uLayer"), layered ? 2 : 0);
        int count = masses == null ? 0 : Math.min(MAX_MASSES, massCount);
        glUniform1i(glGetUniformLocation(backdrop, "uMassCount"), count);
        if (count > 0) glUniform3fv(glGetUniformLocation(backdrop, "uMass"), java.util.Arrays.copyOf(masses, count * 3));
        int hue = GpuContext.themed(Ui.BLUE);
        glUniform3f(glGetUniformLocation(backdrop, "uHue"), ((hue >> 16) & 255) / 255f, ((hue >> 8) & 255) / 255f, (hue & 255) / 255f);
        glUniform2f(glGetUniformLocation(backdrop, "uOrigin"), originDX, originDY);
        glUniform1f(glGetUniformLocation(backdrop, "uScale"), scale);
        glUniform1f(glGetUniformLocation(backdrop, "uPx"), s);
        glUniform1f(glGetUniformLocation(backdrop, "uTime"), t);
        base = GpuContext.themed(base);
        int ink = GpuContext.themed(0xffffffff);
        glUniform3f(glGetUniformLocation(backdrop, "uBase"), ((base >> 16) & 255) / 255f, ((base >> 8) & 255) / 255f, (base & 255) / 255f);
        glUniform3f(glGetUniformLocation(backdrop, "uInk"), ((ink >> 16) & 255) / 255f, ((ink >> 8) & 255) / 255f, (ink & 255) / 255f);
        glUniform4f(glGetUniformLocation(backdrop, "uPanel"), x0, y0, x1, y1);
        glUniform1f(glGetUniformLocation(backdrop, "uRadius"), Render2D.cornerRadius(radius, sm, Math.min(w, h) / 2) * s);
        glUniform1f(glGetUniformLocation(backdrop, "uExpo"), 2 + sm * 3);
        glUniform1f(glGetUniformLocation(backdrop, "uAlpha"), gpu.opacity());
        quad(backdrop, x0, y0, x1, y1, gpu.frameWidth(), gpu.frameHeight());
        glActiveTexture(GL_TEXTURE0);
        gpu.resumeAfterExternalProgram();
    }

    /**
     * Brings the coarse soft field up to date for the framebuffer rectangle (px0, py0)–(px1, py1) and binds it to texture
     * unit 1 with its uniforms. The grid is anchored to the world origin, and a texel of margin on every side keeps the
     * interpolation at the panel's edges from reaching outside what was drawn.
     */
    private void softLayer(GpuContext gpu, int shaderMode, float px0, float py0, float px1, float py1, float originX, float originY, float scale, float unit, float time) {
        float step = SOFT_TEXEL;
        long kx = (long) Math.floor((px0 - originX) / step) - 1, ky = (long) Math.floor((py0 - originY) / step) - 1;
        float softX = (float) (originX + kx * step), softY = (float) (originY + ky * step);
        int w = (int) Math.ceil((px1 - softX) / step) + 2, h = (int) Math.ceil((py1 - softY) / step) + 2;
        if (w > softAllocW || h > softAllocH) {
            softAllocW = Math.max(softAllocW, (w + 63) / 64 * 64);
            softAllocH = Math.max(softAllocH, (h + 63) / 64 * 64);
            glBindTexture(GL_TEXTURE_2D, softTex);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, softAllocW, softAllocH, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
            glBindFramebuffer(GL_FRAMEBUFFER, softFbo);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, softTex, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glBindTexture(GL_TEXTURE_2D, noiseTex); // unit 0 holds the noise for the pass below
            softKey[0] = Double.NaN;
        }
        // What the texels hold depends only on these; the origin's fraction within a texel just slides the texture.
        double[] key = {shaderMode, kx, ky, w, h, scale, time};
        if (!java.util.Arrays.equals(key, softKey)) {
            System.arraycopy(key, 0, softKey, 0, key.length);
            boolean scissor = glIsEnabled(GL_SCISSOR_TEST);
            int[] box = new int[4];
            glGetIntegerv(GL_SCISSOR_BOX, box);
            glDisable(GL_SCISSOR_TEST);
            glDisable(GL_BLEND);
            glBindFramebuffer(GL_FRAMEBUFFER, softFbo);
            glViewport(0, 0, w, h);
            glUniform1i(glGetUniformLocation(backdrop, "uLayer"), 1);
            glUniform2f(glGetUniformLocation(backdrop, "uOrigin"), originX, originY);
            glUniform1f(glGetUniformLocation(backdrop, "uScale"), scale);
            glUniform1f(glGetUniformLocation(backdrop, "uPx"), unit);
            glUniform1f(glGetUniformLocation(backdrop, "uTime"), time);
            glUniform2f(glGetUniformLocation(backdrop, "uSoftOrigin"), softX, softY);
            glUniform1f(glGetUniformLocation(backdrop, "uSoftScale"), step);
            quad(backdrop, 0, 0, w, h, w, h);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glViewport(0, 0, gpu.frameWidth(), gpu.frameHeight());
            glEnable(GL_BLEND);
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            if (scissor) {
                glEnable(GL_SCISSOR_TEST);
                glScissor(box[0], box[1], box[2], box[3]);
            }
        }
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, softTex);
        glActiveTexture(GL_TEXTURE0);
        glUniform1i(glGetUniformLocation(backdrop, "uSoft"), 1);
        glUniform2f(glGetUniformLocation(backdrop, "uSoftOrigin"), softX, softY);
        glUniform1f(glGetUniformLocation(backdrop, "uSoftScale"), step);
        glUniform2f(glGetUniformLocation(backdrop, "uSoftSize"), softAllocW, softAllocH);
    }

    /**
     * Snapshots everything drawn so far inside a rectangle (UI units) for the bubbles: a
     * full-resolution sharp copy for the lip and a blurred half-resolution copy for the frost.
     */
    void capture(GpuContext gpu, float x, float y, float w, float h) {
        canvasShot.captured = false;
        if (!ready) return;
        capture(gpu, canvasShot, gpu.deviceX(x, y), gpu.deviceY(x, y), gpu.deviceX(x + w, y + h), gpu.deviceY(x + w, y + h));
    }

    /** Captures a framebuffer rectangle given in framebuffer pixels (y down) into {@code shot}. */
    private void capture(GpuContext gpu, Snapshot shot, float x0, float y0, float x1, float y1) {
        shot.captured = false;
        gpu.flush();
        int fw = gpu.frameWidth(), fh = gpu.frameHeight();
        int left = Math.max(0, (int) Math.floor(Math.min(x0, x1))), top = Math.max(0, (int) Math.floor(Math.min(y0, y1)));
        int right = Math.min(fw, (int) Math.ceil(Math.max(x0, x1))), bottom = Math.min(fh, (int) Math.ceil(Math.max(y0, y1)));
        int rw = right - left, rh = bottom - top, rx = left, ry = fh - bottom;
        if (rw < 4 || rh < 4) return;

        boolean scissor = glIsEnabled(GL_SCISSOR_TEST);
        int[] box = new int[4];
        glGetIntegerv(GL_SCISSOR_BOX, box);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_BLEND);

        int divisor = blurDivisor >= 4 ? 4 : 2;
        if (rw != shot.w || rh != shot.h || divisor != shot.divisor) {
            shot.w = rw;
            shot.h = rh;
            shot.divisor = divisor;
            shot.halfW = Math.max(1, rw / 2);
            shot.halfH = Math.max(1, rh / 2);
            shot.blurW = Math.max(1, rw / divisor);
            shot.blurH = Math.max(1, rh / divisor);
            glBindTexture(GL_TEXTURE_2D, shot.sharpTex);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, rw, rh, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
            if (divisor == 4) {
                glBindTexture(GL_TEXTURE_2D, shot.halfTex);
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, shot.halfW, shot.halfH, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
                glBindFramebuffer(GL_FRAMEBUFFER, shot.halfFbo);
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, shot.halfTex, 0);
            }
            for (int i = 0; i < 2; i++) {
                glBindTexture(GL_TEXTURE_2D, shot.blurTex[i]);
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, shot.blurW, shot.blurH, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
                glBindFramebuffer(GL_FRAMEBUFFER, shot.blurFbo[i]);
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, shot.blurTex[i], 0);
            }
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }
        shot.x = rx;
        shot.y = ry;

        // Sharp snapshot at full resolution (the lip's crisp source).
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, shot.sharpTex);
        glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, rx, ry, rw, rh);

        // A reduced copy (halving at a time, so each step averages 2×2 texels), then the horizontal and vertical Gaussian passes.
        glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
        if (divisor == 4) {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, shot.halfFbo);
            glBlitFramebuffer(rx, ry, rx + rw, ry + rh, 0, 0, shot.halfW, shot.halfH, GL_COLOR_BUFFER_BIT, GL_LINEAR);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, shot.halfFbo);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, shot.blurFbo[0]);
            glBlitFramebuffer(0, 0, shot.halfW, shot.halfH, 0, 0, shot.blurW, shot.blurH, GL_COLOR_BUFFER_BIT, GL_LINEAR);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
        } else {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, shot.blurFbo[0]);
            glBlitFramebuffer(rx, ry, rx + rw, ry + rh, 0, 0, shot.blurW, shot.blurH, GL_COLOR_BUFFER_BIT, GL_LINEAR);
        }
        glViewport(0, 0, shot.blurW, shot.blurH);
        glUseProgram(blur);
        glBindVertexArray(vao);
        glUniform1i(glGetUniformLocation(blur, "Sampler0"), 0);
        glUniform2f(glGetUniformLocation(blur, "uHalfTexelSize"), .5f / shot.blurW, .5f / shot.blurH);
        float sigma = BLUR_SIGMA_HALF * 2 / divisor;
        glUniform1f(glGetUniformLocation(blur, "uSigma"), sigma);
        glUniform1i(glGetUniformLocation(blur, "uRadius"), divisor == 2 ? 15 : (int) Math.ceil(sigma * 15 / BLUR_SIGMA_HALF));
        for (int pass = 0; pass < 2; pass++) {
            glBindFramebuffer(GL_FRAMEBUFFER, shot.blurFbo[1 - pass]);
            glBindTexture(GL_TEXTURE_2D, shot.blurTex[pass]);
            glUniform2f(glGetUniformLocation(blur, "uAxis"), pass == 0 ? 1 : 0, pass == 0 ? 0 : 1);
            quad(blur, 0, 0, shot.blurW, shot.blurH, shot.blurW, shot.blurH);
        }

        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, fw, fh);
        if (scissor) {
            glEnable(GL_SCISSOR_TEST);
            glScissor(box[0], box[1], box[2], box[3]);
        }
        gpu.resumeAfterExternalProgram();
        shot.captured = true;
    }

    // ── Bubbles and panels ────────────────────────────────────────────────

    /**
     * Draws one bubble: {@code circles} holds {@code count} (x, y, radius) triples in UI units,
     * smooth-unioned by {@code style.melt}. Call {@link #capture} first in the same frame.
     */
    void bubble(GpuContext gpu, float[] circles, int count, Style style) { bubble(gpu, circles, count, style, null); }

    /**
     * A bubble melted with a rounded box ({@code box} = x, y, w, h, corner radius in UI units, or null):
     * the bubble expanding to hold a menu.
     */
    void bubble(GpuContext gpu, float[] circles, int count, Style style, float[] box) {
        if (!ready || count <= 0) return;
        gpu.flush();
        float s = unitScale(gpu);
        int fh = gpu.frameHeight();
        if (primBuffer.capacity() < (count + 1) * 8) primBuffer = BufferUtils.createFloatBuffer((count + 1) * 8 * 2);
        primBuffer.clear();
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        int used = 0;
        for (int i = 0; i < count; i++) {
            float r = circles[i * 3 + 2] * s;
            if (r < .5f) continue;
            float dx = gpu.deviceX(circles[i * 3], circles[i * 3 + 1]), dy = gpu.deviceY(circles[i * 3], circles[i * 3 + 1]);
            // cx, cy (y up), halfW, halfH, cornerR, weight, -, -  — a circle is a fully rounded box.
            primBuffer.put(dx).put(fh - dy).put(r).put(r).put(r).put(1).put(0).put(0);
            minX = Math.min(minX, dx - r); maxX = Math.max(maxX, dx + r);
            minY = Math.min(minY, dy - r); maxY = Math.max(maxY, dy + r);
            used++;
        }
        if (used == 0) return;
        if (box != null && box[2] > 1 && box[3] > 1) {
            float x0 = gpu.deviceX(box[0], box[1]), y0 = gpu.deviceY(box[0], box[1]);
            float x1 = gpu.deviceX(box[0] + box[2], box[1] + box[3]), y1 = gpu.deviceY(box[0] + box[2], box[1] + box[3]);
            float sm = Render2D.smoothingFor(box[4], box[2], box[3]);
            float hw = Math.abs(x1 - x0) / 2, hh = Math.abs(y1 - y0) / 2;
            float corner = Math.min(Render2D.cornerRadius(box[4], sm, Math.min(box[2], box[3]) / 2) * s, Math.min(hw, hh));
            // The box keeps Render2D's squircle corners (its own superellipse exponent in the spare channel).
            primBuffer.put((x0 + x1) / 2).put(fh - (y0 + y1) / 2).put(hw).put(hh).put(corner).put(1).put(2 + sm * 3).put(0);
            minX = Math.min(minX, Math.min(x0, x1)); maxX = Math.max(maxX, Math.max(x0, x1));
            minY = Math.min(minY, Math.min(y0, y1)); maxY = Math.max(maxY, Math.max(y0, y1));
            used++;
        }
        primBuffer.flip();
        // The same lip reach as a panel: glass_rect's distort is in scene UV, so it spans that share of the framebuffer.
        float half = style.halfSize * s, distort = style.refraction * .30f * .5f;
        float lensX = style.reach > 0 ? style.reach * half : distort * gpu.frameWidth();
        float lensY = style.reach > 0 ? style.reach * half : distort * gpu.frameHeight();
        float margin = (style.ringOffset + style.ringWidth) * s + style.melt * s * .5f + 3;
        draw(gpu, canvasShot, used, 2, style, lensX, lensY, half, style.melt * s, minX - margin, minY - margin, maxX + margin, maxY + margin, GpuContext.themed(Ui.CANVAS));
    }

    /**
     * A rounded-rect glass panel (UI units, corner radius as passed to Render2D so the squircle matches):
     * snapshots what is under it, including the reach of its lip, then draws glass_rect over it.
     * Respects the context's transform and opacity.
     */
    void panel(GpuContext gpu, float x, float y, float w, float h, float radius, Style style) {
        if (!ready || w <= 0 || h <= 0) return;
        float s = unitScale(gpu);
        int fw = gpu.frameWidth(), fh = gpu.frameHeight();
        float x0 = gpu.deviceX(x, y), y0 = gpu.deviceY(x, y), x1 = gpu.deviceX(x + w, y + h), y1 = gpu.deviceY(x + w, y + h);
        // A real panel: glass_rect's distort is in scene UV, so the lip reaches that far across the framebuffer.
        float distort = style.refraction * .30f * .5f, lensX = distort * fw, lensY = distort * fh;
        capture(gpu, panelShot, x0 - lensX - 4, y0 - lensY - 4, x1 + lensX + 4, y1 + lensY + 4);

        float sm = Render2D.smoothingFor(radius, w, h);
        float corner = Render2D.cornerRadius(radius, sm, Math.min(w, h) / 2) * s;
        float hw = Math.abs(x1 - x0) / 2, hh = Math.abs(y1 - y0) / 2;
        primBuffer.clear();
        primBuffer.put((x0 + x1) / 2).put(fh - (y0 + y1) / 2).put(hw).put(hh).put(Math.min(corner, Math.min(hw, hh))).put(1).put(0).put(0);
        primBuffer.flip();
        float margin = (style.ringOffset + style.ringWidth) * s + 3;
        draw(gpu, panelShot, 1, 2 + sm * 3, style, lensX, lensY, Math.min(hw, hh), 0,
                Math.min(x0, x1) - margin, Math.min(y0, y1) - margin, Math.max(x0, x1) + margin, Math.max(y0, y1) + margin, style.tint);
    }

    private void draw(GpuContext gpu, Snapshot shot, int prims, float expo, Style style, float lensX, float lensY, float halfMin,
                      float melt, float qx0, float qy0, float qx1, float qy1, int base) {
        float s = unitScale(gpu);
        int fh = gpu.frameHeight();
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, primTex);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, 2, prims, 0, GL_RGBA, GL_FLOAT, primBuffer);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, shot.sharpTex);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, shot.blurTex[0]);

        glUseProgram(liquid);
        glBindVertexArray(vao);
        glUniform1i(glGetUniformLocation(liquid, "Sampler0"), 0);
        glUniform1i(glGetUniformLocation(liquid, "Sampler1"), 1);
        glUniform1i(glGetUniformLocation(liquid, "Sampler2"), 2);
        glUniform4f(glGetUniformLocation(liquid, "uRegion"), shot.x, shot.y, Math.max(1, shot.w), Math.max(1, shot.h));
        glUniform1f(glGetUniformLocation(liquid, "uCount"), prims);
        glUniform1f(glGetUniformLocation(liquid, "uMelt"), melt);
        glUniform1f(glGetUniformLocation(liquid, "uExpo"), expo);
        glUniform1f(glGetUniformLocation(liquid, "uAlpha"), style.alpha * gpu.opacity());
        glUniform1f(glGetUniformLocation(liquid, "uGlass"), shot.captured ? 1 : 0);
        glUniform3f(glGetUniformLocation(liquid, "uBase"), ((base >> 16) & 255) / 255f, ((base >> 8) & 255) / 255f, (base & 255) / 255f);
        int tint = style.tint;
        glUniform4f(glGetUniformLocation(liquid, "uTint"), ((tint >> 16) & 255) / 255f, ((tint >> 8) & 255) / 255f, (tint & 255) / 255f, style.blend);
        glUniform2f(glGetUniformLocation(liquid, "uLens"), lensX, lensY);
        glUniform1f(glGetUniformLocation(liquid, "uHalfMin"), halfMin);
        glUniform1f(glGetUniformLocation(liquid, "uClarity"), style.clarity);
        glUniform1f(glGetUniformLocation(liquid, "uBand"), style.band);
        glUniform1f(glGetUniformLocation(liquid, "uSaturate"), style.saturate);
        glUniform1f(glGetUniformLocation(liquid, "uVivid"), style.vivid);
        int anchor = GpuContext.themed(Ui.CANVAS);
        glUniform3f(glGetUniformLocation(liquid, "uAnchor"), ((anchor >> 16) & 255) / 255f, ((anchor >> 8) & 255) / 255f, (anchor & 255) / 255f);
        glUniform1f(glGetUniformLocation(liquid, "uRimPow"), style.rimPower);
        glUniform1f(glGetUniformLocation(liquid, "uLipLight"), style.lipLight);
        glUniform1f(glGetUniformLocation(liquid, "uFrost"), style.frost);
        colour("uRim", style.rim);
        glUniform1f(glGetUniformLocation(liquid, "uRimW"), Math.max(1, style.rimWidth * s));
        glUniform1f(glGetUniformLocation(liquid, "uSpecular"), style.specular);
        glUniform2f(glGetUniformLocation(liquid, "uLightDir"), style.lightX, style.lightY);
        colour("uRing", style.ring);
        glUniform2f(glGetUniformLocation(liquid, "uRingShape"), style.ringOffset * s, Math.max(1, style.ringWidth * s));
        quad(liquid, qx0, qy0, qx1, qy1, gpu.frameWidth(), fh);
        gpu.resumeAfterExternalProgram();
    }

    /** A colour uniform: RGB plus alpha as strength. */
    private void colour(String name, int argb) {
        glUniform4f(glGetUniformLocation(liquid, name), ((argb >> 16) & 255) / 255f, ((argb >> 8) & 255) / 255f, (argb & 255) / 255f, (argb >>> 24) / 255f);
    }

    @Override
    public void close() {
        if (!ready) return;
        glDeleteProgram(liquid);
        glDeleteProgram(blur);
        glDeleteProgram(backdrop);
        glDeleteTextures(noiseTex);
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
        glDeleteTextures(primTex);
        for (Snapshot shot : new Snapshot[]{canvasShot, panelShot}) {
            glDeleteTextures(shot.sharpTex);
            glDeleteTextures(shot.halfTex);
            glDeleteFramebuffers(shot.halfFbo);
            glDeleteTextures(shot.blurTex);
            glDeleteFramebuffers(shot.blurFbo);
        }
        glDeleteTextures(softTex);
        glDeleteFramebuffers(softFbo);
        ready = false;
    }
}
