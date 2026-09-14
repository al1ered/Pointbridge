// Adapted from the user's nilmod Render2D.java. Geometry, gradients, DBAA
// and squircle math retained; Minecraft submissions replaced by GpuContext.
// Coordinates are float UI units so animated shapes move smoothly between
// device pixels instead of snapping a whole unit at a time.

import org.joml.Matrix4f;

/**
 * 2D rendering utilities using batched vertex submission with
 * Distance-Based Anti-Aliasing (DBAA).
 *
 * Each shape is emitted as a single solid mesh (TRIANGLE_FAN for fills,
 * TRIANGLE_STRIP for outlines and arcs) followed by a feather skirt: a
 * TRIANGLE_STRIP that pairs each perimeter vertex with an outward-displaced
 * sibling whose alpha is zero. The fragment interpolator then linearly fades
 * alpha across the skirt, giving sub-pixel coverage at the edge regardless of
 * shape size or matrix scale. Rounded fills and outlines (what the UI draws)
 * use a centred one-pixel ramp (see {@link #coverageRamp}) so a moving edge's
 * coverage follows its sub-pixel position; gradient fills and arcs keep
 * nilmod's 0.6 px outer skirt.
 *
 * The skirt width is computed from the current matrix scale so the feather
 * is always ~1 framebuffer pixel wide — consistent AA whether the caller
 * supersamples (e.g. matrix scale 1/8) or draws at native resolution.
 */
public final class Render2D {

    private Render2D() {}

    /** Freeform convex bubble with the same fan + DBAA skirt used by rounded fills. */
    static void fillBubble(GpuContext ctx, java.util.List<java.awt.geom.Point2D.Float> points, int top, int bottom) {
        int n = points.size();
        if (n < 3) return;
        float cx = 0, cy = 0, minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (var p : points) { cx += p.x; cy += p.y; minY = Math.min(minY, p.y); maxY = Math.max(maxY, p.y); }
        cx /= n; cy /= n;
        beginVertex(ctx);
        var fan = ctx.begin(GpuContext.TRIANGLE_FAN);
        fan.vertex(ctx.matrix, cx, cy, 0).color(lerp(top, bottom, .5f));
        for (int i = 0; i <= n; i++) {
            var p = points.get(i % n);
            fan.vertex(ctx.matrix, p.x, p.y, 0).color(lerp(top, bottom, (p.y - minY) / Math.max(1, maxY - minY)));
        }
        ctx.submit(fan);
        float feather = featherWidth(ctx.matrix);
        var strip = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= n; i++) {
            var p = points.get(i % n);
            var previous = points.get((i + n - 1) % n);
            var next = points.get((i + 1) % n);
            float dx = next.x - previous.x, dy = next.y - previous.y, len = (float) Math.hypot(dx, dy);
            int colour = lerp(top, bottom, (p.y - minY) / Math.max(1, maxY - minY));
            strip.vertex(ctx.matrix, p.x, p.y, 0).color(colour);
            strip.vertex(ctx.matrix, p.x + dy / len * feather, p.y - dx / len * feather, 0).color(colour & 0xffffff);
        }
        ctx.submit(strip);
        endVertex();
    }

    // ── Public API ────────────────────────────────────────────────────────

    public static void fillRound(GpuContext ctx, float x, float y, float w, float h, float r, int argb) {
        emitFan(ctx, x, y, w, h, r, r, r, r, argb, argb, false, -1);
    }

    /** A true circle (never squircled). */
    public static void fillCircle(GpuContext ctx, float cx, float cy, float r, int argb) {
        emitFan(ctx, cx - r, cy - r, r * 2, r * 2, r, r, r, r, argb, argb, false, -1);
    }

    /** A true circle outline of the given thickness, drawn inside the radius. */
    public static void strokeCircle(GpuContext ctx, float cx, float cy, float r, float thickness, int argb) {
        strokeRound(ctx, cx - r, cy - r, r * 2, r * 2, r, thickness, argb);
    }

    public static void fillRoundTop(GpuContext ctx, float x, float y, float w, float h, float r, int argb) {
        emitFan(ctx, x, y, w, h, r, r, 0, 0, argb, argb, false, -1);
    }

    public static void fillRoundBottomLeft(GpuContext ctx, float x, float y, float w, float h, float r, int argb) {
        emitFan(ctx, x, y, w, h, 0, 0, r, 0, argb, argb, false, -1);
    }

    public static void fillGradientRound(GpuContext ctx, float x, float y, float w, float h, float r, int cTop, int cBot) {
        emitFan(ctx, x, y, w, h, r, r, r, r, cTop, cBot, false, -1);
    }

    public static void fillGradientRoundH(GpuContext ctx, float x, float y, float w, float h, float r, int cL, int cR) {
        emitFan(ctx, x, y, w, h, r, r, r, r, cL, cR, true, -1);
    }

    public static void fillGradientRoundTop(GpuContext ctx, float x, float y, float w, float h, float r, int cTop, int cBot) {
        emitFan(ctx, x, y, w, h, r, r, 0, 0, cTop, cBot, false, -1);
    }

    public static void fillGradientRoundBottomOnly(GpuContext ctx, float x, float y, float w, float h, float r, int cTop, int cBot) {
        emitFan(ctx, x, y, w, h, 0, 0, r, r, cTop, cBot, false, -1);
    }

    public static void fillGradientRoundBottomLeft(GpuContext ctx, float x, float y, float w, float h, float r, int cTop, int cBot) {
        emitFan(ctx, x, y, w, h, 0, 0, r, 0, cTop, cBot, false, -1);
    }

    /** Rounded fill with INDEPENDENT per-corner radii (order: TL, TR, BL, BR), solid colour.
     *  For seamless tiling shapes (e.g. the Arraylist one-panel background) where each
     *  cell rounds only its outer convex corners and leaves shared edges square. */
    public static void fillRoundEach(GpuContext ctx, float x, float y, float w, float h,
                                     float rTL, float rTR, float rBL, float rBR, int argb) {
        emitFan(ctx, x, y, w, h, rTL, rTR, rBL, rBR, argb, argb, false, -1);
    }

    /** Per-corner rounded fill (order: TL, TR, BL, BR) with a vertical top→bottom gradient. */
    public static void fillGradientRoundEach(GpuContext ctx, float x, float y, float w, float h,
                                             float rTL, float rTR, float rBL, float rBR, int cTop, int cBot) {
        emitFan(ctx, x, y, w, h, rTL, rTR, rBL, rBR, cTop, cBot, false, -1);
    }

    /**
     * Rounded fill whose skirt is {@code feather} UI units wide instead of one
     * device pixel. The body keeps full colour and the skirt fades to zero, which
     * gives cheap soft shadows and glows that follow the rounded shape exactly.
     */
    public static void fillRoundSoft(GpuContext ctx, float x, float y, float w, float h, float r, float feather, int argb) {
        emitFan(ctx, x, y, w, h, r, r, r, r, argb, argb, false, feather);
    }

    /**
     * Donut sector centered at (cx, cy). startDeg=0 maps to the top of the
     * circle; angles increase clockwise. Vertex colour interpolates from
     * {@code c1} (start) to {@code c2} (end). Outer and inner edges receive
     * a DBAA feather (sides do not — typically internal seams).
     */
    public static void fillArc(GpuContext ctx, float cx, float cy,
                                float outerR, float innerR,
                                float startDeg, float endDeg,
                                int c1, int c2) {
        if (endDeg <= startDeg || outerR <= innerR) return;
        float span = endDeg - startDeg;
        int segments = Math.max(1, (int)(span / 360f * 64));

        float startRad = (float)Math.toRadians(startDeg - 90f);
        float endRad   = (float)Math.toRadians(endDeg   - 90f);

        beginVertex(ctx);
        Matrix4f m = ctx.matrix;

        GpuContext.Mesh buf = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= segments; i++) {
            float t   = (float)i / segments;
            float ang = startRad + (endRad - startRad) * t;
            float cos = (float)Math.cos(ang);
            float sin = (float)Math.sin(ang);
            int   col = lerp(c1, c2, t);
            buf.vertex(m, cx + cos * outerR, cy + sin * outerR, 0).color(col);
            buf.vertex(m, cx + cos * innerR, cy + sin * innerR, 0).color(col);
        }
        { var nb = buf.endNullable(); if (nb != null) ctx.submit(nb); }

        // DBAA feather on the outer rim
        float feather = featherWidth(m);
        GpuContext.Mesh out = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= segments; i++) {
            float t   = (float)i / segments;
            float ang = startRad + (endRad - startRad) * t;
            float cos = (float)Math.cos(ang);
            float sin = (float)Math.sin(ang);
            int   col = lerp(c1, c2, t);
            int   alpha0 = col & 0x00FFFFFF;
            out.vertex(m, cx + cos * outerR,                cy + sin * outerR,                0).color(col);
            out.vertex(m, cx + cos * (outerR + feather),    cy + sin * (outerR + feather),    0).color(alpha0);
        }
        { var nb = out.endNullable(); if (nb != null) ctx.submit(nb); }

        // DBAA feather on the inner rim (only if there is a hole)
        if (innerR > 0.001f) {
            float fIn = Math.min(feather, innerR);
            GpuContext.Mesh in = ctx.begin(GpuContext.TRIANGLE_STRIP);
            for (int i = 0; i <= segments; i++) {
                float t   = (float)i / segments;
                float ang = startRad + (endRad - startRad) * t;
                float cos = (float)Math.cos(ang);
                float sin = (float)Math.sin(ang);
                int   col = lerp(c1, c2, t);
                int   alpha0 = col & 0x00FFFFFF;
                in.vertex(m, cx + cos * innerR,             cy + sin * innerR,             0).color(col);
                in.vertex(m, cx + cos * (innerR - fIn),     cy + sin * (innerR - fIn),     0).color(alpha0);
            }
            { var nb = in.endNullable(); if (nb != null) ctx.submit(nb); }
        }

        endVertex();
    }

    /**
     * Rounded-rect outline of the given border {@code thickness}. Drawn as
     * a single TRIANGLE_STRIP pairing the outer and inner perimeters, with
     * DBAA feathers on both outer and inner rims.
     */
    public static void strokeRound(GpuContext ctx, float x, float y, float w, float h, float r, float thickness, int argb) {
        if (w <= 0 || h <= 0 || thickness <= 0) return;
        float sm = smoothingFor(r, w, h);
        r = cornerRadius(r, sm, Math.min(w / 2, h / 2));

        float t   = thickness;
        float ix  = x + t, iy = y + t;
        float iw  = w - 2 * t, ih = h - 2 * t;

        if (iw <= 0 || ih <= 0) {
            emitFan(ctx, x, y, w, h, r, r, r, r, argb, argb, false, -1);
            return;
        }

        float ir  = Math.max(0, r - t);
        int segs  = cornerSegments(r);

        int cap = (segs + 1) * 4;
        float[] oxs = new float[cap], oys = new float[cap];
        float[] onx = new float[cap], ony = new float[cap];
        float[] ixs = new float[cap], iys = new float[cap];
        float[] inx = new float[cap], iny = new float[cap];

        int on = buildPerimeter(oxs, oys, onx, ony, x,  y,  w,  h,  r,  r,  r,  r,  segs, sm);
        int nn = buildPerimeter(ixs, iys, inx, iny, ix, iy, iw, ih, ir, ir, ir, ir, segs, sm);
        int count = Math.min(on, nn);
        if (count <= 0) return;

        beginVertex(ctx);
        Matrix4f m = ctx.matrix;

        // Solid ring between the two edges, each moved the coverage inset into the ring (meeting in the middle when thin)
        float inset = Math.min(coverageInset(m), t / 2), ramp = coverageRamp(m) - inset;
        GpuContext.Mesh ring = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= count; i++) {
            int idx = i % count;
            ring.vertex(m, oxs[idx] - onx[idx] * inset, oys[idx] - ony[idx] * inset, 0).color(argb);
            ring.vertex(m, ixs[idx] + inx[idx] * inset, iys[idx] + iny[idx] * inset, 0).color(argb);
        }
        { var nb = ring.endNullable(); if (nb != null) ctx.submit(nb); }

        // Coverage ramps: outward from the outer edge, inward from the inner edge
        int alpha0 = argb & 0x00FFFFFF;

        GpuContext.Mesh fOut = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= count; i++) {
            int idx = i % count;
            fOut.vertex(m, oxs[idx] - onx[idx] * inset,   oys[idx] - ony[idx] * inset,   0).color(argb);
            fOut.vertex(m, oxs[idx] + onx[idx] * ramp,    oys[idx] + ony[idx] * ramp,    0).color(alpha0);
        }
        { var nb = fOut.endNullable(); if (nb != null) ctx.submit(nb); }

        GpuContext.Mesh fIn = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= count; i++) {
            int idx = i % count;
            fIn.vertex(m, ixs[idx] + inx[idx] * inset,   iys[idx] + iny[idx] * inset,   0).color(argb);
            fIn.vertex(m, ixs[idx] - inx[idx] * ramp,    iys[idx] - iny[idx] * ramp,    0).color(alpha0);
        }
        { var nb = fIn.endNullable(); if (nb != null) ctx.submit(nb); }

        endVertex();
    }

    /**
     * Rounded-rect outline like {@link #strokeRound}, but each perimeter vertex is
     * coloured by a 4-corner bilinear gradient (cTL/cTR/cBR/cBL), mapped to the rect
     * bounds. Used by the HUD outline's "separate gradient" mode so the border flows
     * A→B around the panel instead of being one flat colour. Both rims get a DBAA
     * feather whose colour matches the local gradient sample (alpha→0).
     */
    public static void strokeGradientRound(GpuContext ctx, float x, float y, float w, float h, float r, float thickness,
                                           int cTL, int cTR, int cBR, int cBL) {
        if (w <= 0 || h <= 0 || thickness <= 0) return;
        float sm = smoothingFor(r, w, h);
        r = cornerRadius(r, sm, Math.min(w / 2, h / 2));

        float t   = thickness;
        float ix  = x + t, iy = y + t;
        float iw  = w - 2 * t, ih = h - 2 * t;

        if (iw <= 0 || ih <= 0) {
            fillGradientRound4(ctx, x, y, w, h, r, cTL, cTR, cBR, cBL);
            return;
        }

        float ir  = Math.max(0, r - t);
        int segs  = cornerSegments(r);

        int cap = (segs + 1) * 4;
        float[] oxs = new float[cap], oys = new float[cap];
        float[] onx = new float[cap], ony = new float[cap];
        float[] ixs = new float[cap], iys = new float[cap];
        float[] inx = new float[cap], iny = new float[cap];

        int on = buildPerimeter(oxs, oys, onx, ony, x,  y,  w,  h,  r,  r,  r,  r,  segs, sm);
        int nn = buildPerimeter(ixs, iys, inx, iny, ix, iy, iw, ih, ir, ir, ir, ir, segs, sm);
        int count = Math.min(on, nn);
        if (count <= 0) return;

        beginVertex(ctx);
        Matrix4f m = ctx.matrix;

        // Solid ring — colour each pair by the gradient sampled at the outer vertex,
        // so a strip column shares one colour across the border thickness.
        GpuContext.Mesh ring = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= count; i++) {
            int idx = i % count;
            int col = bilerp4(oxs[idx], oys[idx], x, y, w, h, cTL, cTR, cBR, cBL);
            ring.vertex(m, oxs[idx], oys[idx], 0).color(col);
            ring.vertex(m, ixs[idx], iys[idx], 0).color(col);
        }
        { var nb = ring.endNullable(); if (nb != null) ctx.submit(nb); }

        float feather = featherWidth(m);

        GpuContext.Mesh fOut = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= count; i++) {
            int idx = i % count;
            int col = bilerp4(oxs[idx], oys[idx], x, y, w, h, cTL, cTR, cBR, cBL);
            fOut.vertex(m, oxs[idx],                       oys[idx],                       0).color(col);
            fOut.vertex(m, oxs[idx] + onx[idx] * feather,  oys[idx] + ony[idx] * feather,  0).color(col & 0x00FFFFFF);
        }
        { var nb = fOut.endNullable(); if (nb != null) ctx.submit(nb); }

        GpuContext.Mesh fIn = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= count; i++) {
            int idx = i % count;
            int col = bilerp4(oxs[idx], oys[idx], x, y, w, h, cTL, cTR, cBR, cBL);
            fIn.vertex(m, ixs[idx],                       iys[idx],                       0).color(col);
            fIn.vertex(m, ixs[idx] - inx[idx] * feather,  iys[idx] - iny[idx] * feather,  0).color(col & 0x00FFFFFF);
        }
        { var nb = fIn.endNullable(); if (nb != null) ctx.submit(nb); }

        endVertex();
    }

    // ── Drop shadow ───────────────────────────────────────────────────────

    public static void drawShadow(GpuContext ctx, int x, int y, int w, int h, int spread, int shadowColor) {
        int a   = (shadowColor >>> 24) & 0xFF;
        int rgb = shadowColor & 0xFFFFFF;
        for (int i = 0; i < spread; i++) {
            float t     = 1f - (float) i / spread;
            int   alpha = (int)(a * t * t);
            int   c     = (alpha << 24) | rgb;
            int   px = x-i-1, py = y-i-1, pw = w+(i+1)*2, ph = h+(i+1)*2;
            fill(ctx, px,      py,      pw, 1,    c);
            fill(ctx, px,      py+ph-1, pw, 1,    c);
            fill(ctx, px,      py+1,    1,  ph-2, c);
            fill(ctx, px+pw-1, py+1,    1,  ph-2, c);
        }
    }

    public static int lerpColor(int a, int b, float t) { return lerp(a, b, t); }

    /**
     * Four corner colours (TL, TR, BR, BL — y-down) for an A→B linear gradient at
     * {@code angleDeg}, projecting each unit-square corner onto the gradient axis and
     * smoothstepping. Feeds the 4-corner overloads of glow/fill draws so a gradient
     * "flows" across the rect instead of reading as one flat colour. (Same math the
     * HUD glow uses — promoted here so the ClickGui can share it.)
     */
    public static int[] gradientCorners(int a, int b, float angleDeg) {
        double ang = Math.toRadians(angleDeg);
        float ax = (float) Math.cos(ang), ay = (float) Math.sin(ang);
        float[][] off = { {-1f, -1f}, {1f, -1f}, {1f, 1f}, {-1f, 1f} };   // TL, TR, BR, BL (y-down)
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            float proj = (off[i][0] * ax + off[i][1] * ay) / 1.41421356f;  // -1..1
            float t = Math.max(0f, Math.min(1f, 0.5f + 0.5f * proj));
            t = t * t * (3f - 2f * t);                                     // smoothstep
            out[i] = lerpColor(a, b, t);
        }
        return out;
    }

    /** Tinted texture blit through the GpuContext batch. */
    public static void drawTinted(GpuContext ctx, int texture,
                                  float x, float y, float w, float h, int argb) {
        ctx.image(texture,x,y,w,h,argb);
    }

    // ── Vertex-batched core ───────────────────────────────────────────────

    /**
     * Rounded-rect fill with a 4-CORNER bilinear gradient: cTL/cTR/cBR/cBL at the four
     * corners, blended across the rect. The gradient is mapped to THIS rect's bounds, so
     * it always spans the element exactly — corners stay distinct at any panel size
     * (no muddy centre-average mush on small elements).
     */
    public static void fillGradientRound4(GpuContext ctx, float x, float y, float w, float h, float r,
                                          int cTL, int cTR, int cBR, int cBL) {
        if (w <= 0 || h <= 0) return;
        float sm = smoothingFor(r, w, h);
        float rr = cornerRadius(r, sm, Math.min(w / 2, h / 2));
        int segs = cornerSegments(rr);
        int cap  = (segs + 1) * 4;
        float[] xs = new float[cap], ys = new float[cap];
        float[] nx = new float[cap], ny = new float[cap];
        int n = buildPerimeter(xs, ys, nx, ny, x, y, w, h, rr, rr, rr, rr, segs, sm);
        if (n < 3) return;

        beginVertex(ctx);
        Matrix4f m = ctx.matrix;
        float cx = x + w * 0.5f, cy = y + h * 0.5f;

        GpuContext.Mesh fan = ctx.begin(GpuContext.TRIANGLE_FAN);
        fan.vertex(m, cx, cy, 0).color(bilerp4(cx, cy, x, y, w, h, cTL, cTR, cBR, cBL));
        for (int i = 0; i < n; i++)
            fan.vertex(m, xs[i], ys[i], 0).color(bilerp4(xs[i], ys[i], x, y, w, h, cTL, cTR, cBR, cBL));
        fan.vertex(m, xs[0], ys[0], 0).color(bilerp4(xs[0], ys[0], x, y, w, h, cTL, cTR, cBR, cBL));
        { var nb = fan.endNullable(); if (nb != null) ctx.submit(nb); }

        float feather = featherWidth(m);
        GpuContext.Mesh skirt = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= n; i++) {
            int idx = i % n;
            float px = xs[idx], py = ys[idx];
            int inner = bilerp4(px, py, x, y, w, h, cTL, cTR, cBR, cBL);
            int outer = inner & 0x00FFFFFF;
            skirt.vertex(m, px,                     py,                     0).color(inner);
            skirt.vertex(m, px + nx[idx] * feather, py + ny[idx] * feather, 0).color(outer);
        }
        { var nb = skirt.endNullable(); if (nb != null) ctx.submit(nb); }
        endVertex();
    }

    /** Bilinear blend of the 4 corner colours at a point, normalised to the rect bounds. */
    static int bilerp4(float px, float py, float x, float y, float w, float h,
                               int cTL, int cTR, int cBR, int cBL) {
        float u = Math.max(0f, Math.min(1f, (px - x) / w));
        float v = Math.max(0f, Math.min(1f, (py - y) / h));
        int top = lerp(cTL, cTR, u);
        int bot = lerp(cBL, cBR, u);
        return lerp(top, bot, v);
    }

    public static void fillGradientRoundAngled(GpuContext ctx, float x, float y, float w, float h, float r,
                                               int c1, int c2, float angleDeg) {
        if (w <= 0 || h <= 0) return;
        float sm = smoothingFor(r, w, h);
        float rr = cornerRadius(r, sm, Math.min(w / 2, h / 2));
        int segs = cornerSegments(rr);
        int cap  = (segs + 1) * 4;
        float[] xs = new float[cap], ys = new float[cap];
        float[] nx = new float[cap], ny = new float[cap];
        int n = buildPerimeter(xs, ys, nx, ny, x, y, w, h, rr, rr, rr, rr, segs, sm);
        if (n < 3) return;

        beginVertex(ctx);
        Matrix4f m  = ctx.matrix;
        float cx    = x + w * 0.5f, cy = y + h * 0.5f;
        double ang  = Math.toRadians(angleDeg);
        float ax    = (float) Math.cos(ang), ay = (float) Math.sin(ang);
        float diag  = (float) Math.sqrt((double) w * w + (double) h * h);

        GpuContext.Mesh fan = ctx.begin(GpuContext.TRIANGLE_FAN);
        fan.vertex(m, cx, cy, 0).color(angGrad(cx, cy, cx, cy, ax, ay, diag, c1, c2));
        for (int i = 0; i < n; i++)
            fan.vertex(m, xs[i], ys[i], 0).color(angGrad(xs[i], ys[i], cx, cy, ax, ay, diag, c1, c2));
        fan.vertex(m, xs[0], ys[0], 0).color(angGrad(xs[0], ys[0], cx, cy, ax, ay, diag, c1, c2));
        { var nb = fan.endNullable(); if (nb != null) ctx.submit(nb); }

        float feather = featherWidth(m);
        GpuContext.Mesh skirt = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= n; i++) {
            int idx = i % n;
            float px = xs[idx], py = ys[idx];
            int inner = angGrad(px, py, cx, cy, ax, ay, diag, c1, c2);
            int outer = inner & 0x00FFFFFF;
            skirt.vertex(m, px,                     py,                     0).color(inner);
            skirt.vertex(m, px + nx[idx] * feather, py + ny[idx] * feather, 0).color(outer);
        }
        { var nb = skirt.endNullable(); if (nb != null) ctx.submit(nb); }
        endVertex();
    }

    /** Single 2-stop linear gradient along the axis with a smoothstep transition. */
    private static int angGrad(float px, float py, float cx, float cy,
                               float ax, float ay, float diag, int c1, int c2) {
        float proj = ((px - cx) * ax + (py - cy) * ay) / diag + 0.5f;   // 0..1 across the axis
        proj = Math.max(0f, Math.min(1f, proj));
        float t = proj * proj * (3f - 2f * proj);                        // smoothstep
        return lerp(c1, c2, t);
    }

    /**
     * Rounded-rect fill with a CONIC (angular) two-colour gradient — colour cycles
     * c1→c2→c1 around the centre, so it reads as a 2-tone wheel. Advancing
     * {@code rotTurns} over time spins it clockwise (or counter-clockwise with a
     * negative value). This is the real "2D spin" gradient.
     */
    public static void fillGradientRoundConic(GpuContext ctx, float x, float y, float w, float h, float r,
                                              int c1, int c2, float rotTurns) {
        if (w <= 0 || h <= 0) return;
        float sm = smoothingFor(r, w, h);
        float rr = cornerRadius(r, sm, Math.min(w / 2, h / 2));
        int segs = cornerSegments(rr);
        int cap  = (segs + 1) * 4;
        float[] xs = new float[cap], ys = new float[cap];
        float[] nx = new float[cap], ny = new float[cap];
        int n = buildPerimeter(xs, ys, nx, ny, x, y, w, h, rr, rr, rr, rr, segs, sm);
        if (n < 3) return;

        beginVertex(ctx);
        Matrix4f m = ctx.matrix;
        float cx = x + w * 0.5f, cy = y + h * 0.5f;

        GpuContext.Mesh fan = ctx.begin(GpuContext.TRIANGLE_FAN);
        // Centre uses the average of the two colours so the hub isn't a hard seam.
        fan.vertex(m, cx, cy, 0).color(lerp(c1, c2, 0.5f));
        for (int i = 0; i < n; i++)
            fan.vertex(m, xs[i], ys[i], 0).color(conicGrad(xs[i], ys[i], cx, cy, rotTurns, c1, c2));
        fan.vertex(m, xs[0], ys[0], 0).color(conicGrad(xs[0], ys[0], cx, cy, rotTurns, c1, c2));
        { var nb = fan.endNullable(); if (nb != null) ctx.submit(nb); }

        float feather = featherWidth(m);
        GpuContext.Mesh skirt = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= n; i++) {
            int idx = i % n;
            float px = xs[idx], py = ys[idx];
            int inner = conicGrad(px, py, cx, cy, rotTurns, c1, c2);
            int outer = inner & 0x00FFFFFF;
            skirt.vertex(m, px,                     py,                     0).color(inner);
            skirt.vertex(m, px + nx[idx] * feather, py + ny[idx] * feather, 0).color(outer);
        }
        { var nb = skirt.endNullable(); if (nb != null) ctx.submit(nb); }
        endVertex();
    }

    /** Conic gradient colour: cosine blend of the angle around the centre + rotation. */
    private static int conicGrad(float px, float py, float cx, float cy, float rotTurns, int c1, int c2) {
        float ang = (float) (Math.atan2(py - cy, px - cx) / (2.0 * Math.PI));   // -0.5..0.5 turns
        float t   = (float) (0.5 - 0.5 * Math.cos((ang + rotTurns) * 2.0 * Math.PI));
        return lerp(c1, c2, t);
    }

    /**
     * Emits a rounded rect as a TRIANGLE_FAN, then surrounds it with a
     * DBAA feather strip whose outer vertices have alpha=0. A positive
     * {@code softFeather} widens the skirt to that many UI units.
     */
    private static void emitFan(GpuContext ctx, float x, float y, float w, float h,
                                 float rTL, float rTR, float rBL, float rBR,
                                 int c1, int c2, boolean horizontal, float softFeather) {
        if (w <= 0 || h <= 0) return;
        float maxR = Math.min(w / 2, h / 2);
        float sm = smoothingFor(Math.max(Math.max(rTL, rTR), Math.max(rBL, rBR)), w, h);
        rTL = cornerRadius(rTL, sm, maxR);
        rTR = cornerRadius(rTR, sm, maxR);
        rBL = cornerRadius(rBL, sm, maxR);
        rBR = cornerRadius(rBR, sm, maxR);

        float rMax = Math.max(Math.max(rTL, rTR), Math.max(rBL, rBR));
        int segs = cornerSegments(rMax + Math.max(0, softFeather));

        int cap = (segs + 1) * 4;
        float[] xs = new float[cap], ys = new float[cap];
        float[] nx = new float[cap], ny = new float[cap];
        int n = buildPerimeter(xs, ys, nx, ny, x, y, w, h, rTL, rTR, rBL, rBR, segs, sm);
        if (n < 3) return;

        beginVertex(ctx);
        Matrix4f m = ctx.matrix;

        // Solid fan, stopping the coverage inset inside the edge (a soft skirt starts right on it)
        float inset = softFeather > 0 ? 0 : coverageInset(m);
        GpuContext.Mesh fan = ctx.begin(GpuContext.TRIANGLE_FAN);
        float cx = x + w * 0.5f;
        float cy = y + h * 0.5f;
        fan.vertex(m, cx, cy, 0).color(gradientAt(x, y, w, h, cx, cy, c1, c2, horizontal));
        for (int i = 0; i < n; i++) {
            fan.vertex(m, xs[i] - nx[i] * inset, ys[i] - ny[i] * inset, 0)
               .color(gradientAt(x, y, w, h, xs[i], ys[i], c1, c2, horizontal));
        }
        fan.vertex(m, xs[0] - nx[0] * inset, ys[0] - ny[0] * inset, 0)
           .color(gradientAt(x, y, w, h, xs[0], ys[0], c1, c2, horizontal));
        { var nb = fan.endNullable(); if (nb != null) ctx.submit(nb); }

        // Coverage ramp (or a wide soft skirt for shadows/glows)
        float feather = softFeather > 0 ? softFeather : coverageRamp(m) - inset;
        GpuContext.Mesh skirt = ctx.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= n; i++) {
            int idx = i % n;
            float px = xs[idx], py = ys[idx];
            int innerCol = gradientAt(x, y, w, h, px, py, c1, c2, horizontal);
            int outerCol = innerCol & 0x00FFFFFF;
            skirt.vertex(m, px - nx[idx] * inset,   py - ny[idx] * inset,   0).color(innerCol);
            skirt.vertex(m, px + nx[idx] * feather, py + ny[idx] * feather, 0).color(outerCol);
        }
        { var nb = skirt.endNullable(); if (nb != null) ctx.submit(nb); }

        endVertex();
    }

    /**
     * Walks the rounded-rect perimeter clockwise (in screen y-down coords)
     * starting at the TL corner. Writes positions and outward unit normals.
     * Returns vertex count.
     */
    private static int buildPerimeter(float[] xs, float[] ys, float[] nx, float[] ny,
                                       float x, float y, float w, float h,
                                       float rTL, float rTR, float rBL, float rBR, int segs, float sm) {
        int n = 0;
        n = addArc(xs, ys, nx, ny, n, x + rTL,         y + rTL,         rTL, 180f, 270f, segs, -0.7071f, -0.7071f, sm);
        n = addArc(xs, ys, nx, ny, n, x + w - rTR,     y + rTR,         rTR, 270f, 360f, segs,  0.7071f, -0.7071f, sm);
        n = addArc(xs, ys, nx, ny, n, x + w - rBR,     y + h - rBR,     rBR,   0f,  90f, segs,  0.7071f,  0.7071f, sm);
        n = addArc(xs, ys, nx, ny, n, x + rBL,         y + h - rBL,     rBL,  90f, 180f, segs, -0.7071f,  0.7071f, sm);
        return n;
    }

    /**
     * Emits arc samples; for a non-zero radius the normal at each vertex
     * is the radial outward direction. For r=0 the corner collapses to a
     * single vertex with the supplied bisector normal.
     */
    private static int addArc(float[] xs, float[] ys, float[] nx, float[] ny, int n,
                               float ccx, float ccy, float r,
                               float startDeg, float endDeg, int segs,
                               float bisX, float bisY, float sm) {
        if (r <= 0) {
            // Emit (segs+1) coincident vertices so outer / inner perimeters
            // produced with the same `segs` count always line up — required
            // by strokeRound's TRIANGLE_STRIP pairing when the inner radius
            // collapses to 0 (e.g. thickness ≥ outer radius).
            for (int i = 0; i <= segs; i++) {
                xs[n] = ccx; ys[n] = ccy;
                nx[n] = bisX; ny[n] = bisY;
                n++;
            }
            return n;
        }
        double startR = Math.toRadians(startDeg), endR = Math.toRadians(endDeg);

        if (sm <= 0.0001f) {
            // Plain circular arc.
            for (int i = 0; i <= segs; i++) {
                float t = (float) i / segs;
                float a = (float) (startR + (endR - startR) * t);
                float c = (float) Math.cos(a), s = (float) Math.sin(a);
                xs[n] = ccx + c * r; ys[n] = ccy + s * r;
                nx[n] = c; ny[n] = s; n++;
            }
            return n;
        }

        // Superellipse (squircle) corner — the SAME curve the SDF shaders use
        // (ralphaSq / sdBoxSq), so the backdrop, fill, border and glow corners
        // ALL align (no half-transparent seam) and it stays INSIDE the r-box (no
        // "flow out" that pushed the fill past the bounds).
        float expo = 2.0f + sm * 3.0f;                         // 2 = circle → ~5
        for (int i = 0; i <= segs; i++) {
            float t = (float) i / segs;
            float a = (float) (startR + (endR - startR) * t);
            float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
            float denom = (float) Math.pow(
                    Math.pow(Math.abs(ca), expo) + Math.pow(Math.abs(sa), expo), 1.0 / expo);
            float rho = r / Math.max(denom, 1e-5f);
            float px = ca * rho, py = sa * rho;
            xs[n] = ccx + px; ys[n] = ccy + py;
            // Outward normal = gradient of the superellipse at this point.
            float gx = (float) (Math.pow(Math.abs(px), expo - 1.0) * Math.signum(px));
            float gy = (float) (Math.pow(Math.abs(py), expo - 1.0) * Math.signum(py));
            float gl = (float) Math.sqrt(gx * gx + gy * gy);
            if (gl > 1e-5f) { gx /= gl; gy /= gl; }
            nx[n] = gx; ny[n] = gy; n++;
        }
        return n;
    }

    /** Corner smoothing for every rounded rect in Pointbridge: squircle (continuous) corners. */
    static final float SMOOTHING = 0.6f;

    /** Scoped squircle override: when >= 0 it replaces {@link #SMOOTHING}; reset to -1 after. */
    public static float squircleOverride = -1f;

    /** Corner smoothing 0..1: 0 = circular, higher = iOS continuous corner. */
    static float cornerSmoothing() {
        return squircleOverride >= 0f ? squircleOverride : SMOOTHING;
    }

    /** Smoothing for one shape: squircle corners on rounded rects, true arcs on circles and pills. */
    static float smoothingFor(float r, float w, float h) {
        return r >= Math.min(w, h) / 2 - .01f ? 0 : cornerSmoothing();
    }

    /**
     * A squircle corner of radius r looks tighter than a circular one, so it reaches further along
     * the edges (as Figma's corner smoothing does), capped at half the shorter side.
     */
    static float cornerRadius(float r, float sm, float maxR) {
        return Math.min(Math.max(0, r) * (1 + .45f * sm), maxR);
    }

    /** Per-radius segment count: smooth at all sizes without overshooting. */
    static int cornerSegments(float r) {
        if (r <= 0) return 1;
        int s = (int) Math.ceil(Math.PI * Math.sqrt(Math.max(1, r)));
        return Math.max(10, Math.min(48, s));
    }

    private static int gradientAt(float x, float y, float w, float h, float px, float py,
                                   int c1, int c2, boolean horizontal) {
        if (c1 == c2) return c1;
        float t;
        if (horizontal) t = (w > 1) ? (px - x) / (w - 1) : 0f;
        else            t = (h > 1) ? (py - y) / (h - 1) : 0f;
        if (t < 0f) t = 0f; else if (t > 1f) t = 1f;
        return lerp(c1, c2, t);
    }

    /**
     * Returns a feather width in user-space units that maps to ~1
     * framebuffer pixel after the current matrix scale. When the caller
     * supersamples (matrix scale 1/SS), this naturally narrows so the
     * AA band stays a single pixel wide on screen.
     */
    /**
     * Edge anti-aliasing for moving shapes. nilmod's DBAA put the solid body exactly on the edge (rasterized by pixel
     * centres, so it stepped a whole pixel at a time) and faded a 0.6 px skirt outside it. Here the body stops
     * {@link #COVERAGE_INSET} px inside the edge and alpha falls to zero over {@link #COVERAGE_RAMP} px from there: a
     * one-pixel ramp gives coverage proportional to the edge's sub-pixel position, so edges glide, and the same total
     * coverage as the old skirt (0.3 px beyond the edge), so shapes and borders keep their weight.
     */
    static final float COVERAGE_RAMP = 1f, COVERAGE_INSET = .2f;

    /** {@link #COVERAGE_RAMP} in UI units under the matrix. */
    static float coverageRamp(Matrix4f m) { return featherWidth(m) / .6f * COVERAGE_RAMP; }

    /** {@link #COVERAGE_INSET} in UI units under the matrix. */
    static float coverageInset(Matrix4f m) { return featherWidth(m) / .6f * COVERAGE_INSET; }

    static float featherWidth(Matrix4f m) {
        float sx = (float) Math.sqrt(m.m00() * m.m00() + m.m01() * m.m01());
        float sy = (float) Math.sqrt(m.m10() * m.m10() + m.m11() * m.m11());
        float s  = (sx + sy) * 0.5f;
        if (s < 1e-4f) return 0.6f;
        return 0.6f / s;
    }

    /** Prepares GL state for direct vertex submission (flushes textured batches). */
    static void beginVertex(GpuContext ctx) { ctx.colourMode(); }
    static void endVertex() { /* GL state belongs to the standalone context. */ }

    static int lerp(int a, int b, float t) {
        int aa=(a>>>24)&0xFF, ar=(a>>>16)&0xFF, ag=(a>>>8)&0xFF, ab=a&0xFF;
        int ba=(b>>>24)&0xFF, br=(b>>>16)&0xFF, bg=(b>>>8)&0xFF, bb=b&0xFF;
        return ((int)(aa+(ba-aa)*t)<<24)|((int)(ar+(br-ar)*t)<<16)
              |((int)(ag+(bg-ag)*t)<<8) | (int)(ab+(bb-ab)*t);
    }

    private static void fill(GpuContext ctx, int x, int y, int w, int h, int argb) {
        if (w <= 0 || h <= 0) return;
        ctx.fill(x, y, x + w, y + h, argb);
    }
}
