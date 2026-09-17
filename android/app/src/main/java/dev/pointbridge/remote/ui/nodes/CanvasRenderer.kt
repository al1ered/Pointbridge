package dev.pointbridge.remote.ui.nodes

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Log
import dev.pointbridge.remote.ui.common.providerRes
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A link ribbon: screen points in dp, its width in dp and colour (ARGB, themed). [fade] is how far its ends fade in (dp,
 * 0 for none); with [dash] > 0 it is drawn as dashes that long with [gap] between them (dp, so the same at any zoom).
 */
internal class LinkDraw(val points: FloatArray, val width: Float, val argb: Int, val fade: Float, val dash: Float = 0f, val gap: Float = 0f)

/** A round mark on a link (a *Hierarchy + communication* connection's dots): centre and radius in dp. */
internal class DotDraw(val x: Float, val y: Float, val radius: Float, val argb: Int)

/** One bubble's glass: circles (x, y, r in dp), an optional card box (x, y, w, h, radius in dp) and its look. */
internal class BubbleDraw(
    val prims: FloatArray, val count: Int, val box: FloatArray?, val alpha: Float,
    val ring: Int, val ringOffset: Float, val rim: Int, val halfSize: Float, val melt: Float, val band: Float,
)

/** A provider logo: centre and size in dp, opacity, a tint (ARGB, white leaves it as is) and its selection outline. */
internal class AgentDraw(
    val icon: String, val cx: Float, val cy: Float, val size: Float, val alpha: Float, val tint: Int,
    val outline: Int, val gap: Float, val width: Float,
)

/**
 * Everything one GL frame needs, built on the main thread (dp throughout; the renderer scales to pixels). The menu
 * bubble and its agents are a separate top layer so the card covers its neighbours. The card rectangle, item
 * opacity and labels ride along so Compose overlays can follow the frame GL actually drew.
 */
internal class Frame(
    val density: Float, val originX: Float, val originY: Float, val zoom: Float, val time: Float, val mode: Int,
    val base: Int, val ink: Int, val hue: Int, val light: Boolean, val tint: Int,
    val masses: FloatArray, val massCount: Int,
    val links: List<LinkDraw>, val bubbles: List<BubbleDraw>, val agents: List<AgentDraw>,
    val topBubbles: List<BubbleDraw>, val topAgents: List<AgentDraw>,
    val card: FloatArray, val itemsT: Float, val labels: List<Label>, val labelColor: Int,
    /** Marks on links, and the questions travelling along them, drawn over the links. */
    val dots: List<DotDraw> = emptyList(), val pulses: List<LinkDraw> = emptyList(),
)

/**
 * Draws the canvas like the desktop's CanvasView + LiquidGlass: the backdrop and links into a scene texture, a
 * half-resolution Gaussian copy of it, then the scene on screen with the melted liquid glass sampling both, and the
 * provider logos (with outlines from distance fields) on top. Premultiplied alpha throughout.
 */
internal class CanvasRenderer(private val context: Context, private val frames: () -> Frame?, private val drawn: (Frame) -> Unit = {}) : GLSurfaceView.Renderer {
    private var backdrop = 0
    private var blur = 0
    private var liquid = 0
    private var copy = 0
    private var sprite = 0
    private var outline = 0
    private var color = 0
    private var vao = 0
    private var colorVao = 0
    private var colorVbo = 0
    private var noiseTex = 0
    private var primTex = 0
    private var sceneTex = 0
    private var sceneFbo = 0
    private val blurTex = IntArray(2)
    private val blurFbo = IntArray(2)
    private var fbW = 0
    private var fbH = 0
    private var blurW = 1
    private var blurH = 1
    private var ready = false
    private val locations = HashMap<Int, HashMap<String, Int>>()
    private val logos = HashMap<String, Int>()
    private val fields = HashMap<String, Int>()
    /** Bubble names rendered once to textures (id, width px, height px), drawn at float positions. */
    private val labelTextures = LinkedHashMap<String, IntArray>()
    private var primBuffer: FloatBuffer = floats(8 * 32)
    private var colorBuffer: FloatBuffer = floats(6 * 256)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        locations.clear()
        logos.clear()
        fields.clear()
        labelTextures.clear()
        try {
            backdrop = program(Shaders.VERTEX, Shaders.BACKDROP)
            blur = program(Shaders.VERTEX, Shaders.BLUR)
            liquid = program(Shaders.VERTEX, Shaders.LIQUID)
            copy = program(Shaders.VERTEX, Shaders.COPY)
            sprite = program(Shaders.VERTEX, Shaders.SPRITE)
            outline = program(Shaders.VERTEX, Shaders.OUTLINE)
            color = program(Shaders.COLOR_VERTEX, Shaders.COLOR)
            ready = true
        } catch (e: RuntimeException) {
            Log.e(TAG, "Canvas shaders failed", e)
            ready = false
        }
        val ids = IntArray(2)
        glGenVertexArrays(2, ids, 0)
        vao = ids[0]
        colorVao = ids[1]
        glGenBuffers(2, ids, 0)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, ids[0])
        val quad = floats(8).put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)).also { it.flip() }
        glBufferData(GL_ARRAY_BUFFER, 8 * 4, quad, GL_STATIC_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0)
        colorVbo = ids[1]
        glBindVertexArray(colorVao)
        glBindBuffer(GL_ARRAY_BUFFER, colorVbo)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 24, 0)
        glEnableVertexAttribArray(1)
        glVertexAttribPointer(1, 4, GL_FLOAT, false, 24, 8)
        glBindVertexArray(0)
        primTex = texture(GL_NEAREST)
        noiseTex = noiseTexture()
        sceneTex = texture(GL_LINEAR)
        blurTex[0] = texture(GL_LINEAR)
        blurTex[1] = texture(GL_LINEAR)
        glGenFramebuffers(1, ids, 0)
        sceneFbo = ids[0]
        glGenFramebuffers(2, blurFbo, 0)
        fbW = 0
        fbH = 0
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        fbW = max(1, width)
        fbH = max(1, height)
        blurW = max(1, fbW / 2)
        blurH = max(1, fbH / 2)
        glBindTexture(GL_TEXTURE_2D, sceneTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, fbW, fbH, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glBindFramebuffer(GL_FRAMEBUFFER, sceneFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, sceneTex, 0)
        for (i in 0..1) {
            glBindTexture(GL_TEXTURE_2D, blurTex[i])
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, blurW, blurH, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glBindFramebuffer(GL_FRAMEBUFFER, blurFbo[i])
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, blurTex[i], 0)
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, fbW, fbH)
    }

    override fun onDrawFrame(gl: GL10?) {
        val f = frames()
        if (f == null || fbW == 0) {
            glBindFramebuffer(GL_FRAMEBUFFER, 0)
            glClearColor(0f, 0f, 0f, 1f)
            glClear(GL_COLOR_BUFFER_BIT)
            return
        }
        val s = f.density

        // 1. The scene: backdrop, then the links (under the glass so it bends them).
        glBindFramebuffer(GL_FRAMEBUFFER, sceneFbo)
        glViewport(0, 0, fbW, fbH)
        glClearColor(r(f.base), g(f.base), b(f.base), 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        glDisable(GL_BLEND)
        if (ready && f.mode != 0) drawBackdrop(f)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        if (ready) {
            for (link in f.links) ribbon(link, s)
            for (d in f.dots) drawDot(d, s)
            for (pulse in f.pulses) ribbon(pulse, s)
        }

        // 2. The frosted copy the glass body shows.
        val glass = ready && (f.bubbles.isNotEmpty() || f.topBubbles.isNotEmpty())
        if (glass) blurScene()

        // 3. Screen: the scene, the glass, then the logos.
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, fbW, fbH)
        glDisable(GL_BLEND)
        if (ready) {
            glUseProgram(copy)
            glBindVertexArray(vao)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, sceneTex)
            glUniform1i(loc(copy, "Sampler0"), 0)
            quad(copy, 0f, 0f, fbW.toFloat(), fbH.toFloat())
        } else {
            glClearColor(r(f.base), g(f.base), b(f.base), 1f)
            glClear(GL_COLOR_BUFFER_BIT)
        }
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        layer(f, f.bubbles, f.agents, glass)
        if (ready) for (label in f.labels) drawLabel(label, f)
        layer(f, f.topBubbles, f.topAgents, glass)
        glBindVertexArray(0)
        drawn(f)
    }

    private fun layer(f: Frame, bubbles: List<BubbleDraw>, agents: List<AgentDraw>, glass: Boolean) {
        val s = f.density
        if (glass) for (bubble in bubbles) drawBubble(f, bubble)
        if (!ready) return
        for (agent in agents) if (agent.outline ushr 24 != 0) drawOutline(agent, s)
        for (agent in agents) drawLogo(agent, s)
    }

    // ── Backdrop ──────────────────────────────────────────────────────────

    private fun drawBackdrop(f: Frame) {
        val s = f.density
        glUseProgram(backdrop)
        glBindVertexArray(vao)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, noiseTex)
        glUniform1i(loc(backdrop, "uNoise"), 0)
        glUniform1i(loc(backdrop, "uMode"), f.mode)
        val count = min(64, f.massCount)
        glUniform1i(loc(backdrop, "uMassCount"), count)
        if (count > 0) glUniform3fv(loc(backdrop, "uMass"), count, f.masses, 0)
        glUniform3f(loc(backdrop, "uHue"), r(f.hue), g(f.hue), b(f.hue))
        glUniform2f(loc(backdrop, "uOrigin"), f.originX * s, f.originY * s)
        glUniform1f(loc(backdrop, "uScale"), max(1e-3f, f.zoom * s))
        glUniform1f(loc(backdrop, "uPx"), s)
        glUniform1f(loc(backdrop, "uTime"), f.time)
        glUniform3f(loc(backdrop, "uBase"), r(f.base), g(f.base), b(f.base))
        glUniform3f(loc(backdrop, "uInk"), r(f.ink), g(f.ink), b(f.ink))
        glUniform4f(loc(backdrop, "uPanel"), 0f, 0f, fbW.toFloat(), fbH.toFloat())
        glUniform1f(loc(backdrop, "uRadius"), 0f)
        glUniform1f(loc(backdrop, "uExpo"), 2f)
        glUniform1f(loc(backdrop, "uAlpha"), 1f)
        quad(backdrop, 0f, 0f, fbW.toFloat(), fbH.toFloat())
    }

    private fun blurScene() {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, sceneFbo)
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, blurFbo[0])
        glBlitFramebuffer(0, 0, fbW, fbH, 0, 0, blurW, blurH, GL_COLOR_BUFFER_BIT, GL_LINEAR)
        glViewport(0, 0, blurW, blurH)
        glDisable(GL_BLEND)
        glUseProgram(blur)
        glBindVertexArray(vao)
        glActiveTexture(GL_TEXTURE0)
        glUniform1i(loc(blur, "Sampler0"), 0)
        glUniform2f(loc(blur, "uHalfTexelSize"), .5f / blurW, .5f / blurH)
        for (pass in 0..1) {
            glBindFramebuffer(GL_FRAMEBUFFER, blurFbo[1 - pass])
            glBindTexture(GL_TEXTURE_2D, blurTex[pass])
            glUniform2f(loc(blur, "uAxis"), if (pass == 0) 1f else 0f, if (pass == 0) 0f else 1f)
            glUniform4f(loc(blur, "rect"), 0f, 0f, blurW.toFloat(), blurH.toFloat())
            glUniform2f(loc(blur, "viewport"), blurW.toFloat(), blurH.toFloat())
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }
        glEnable(GL_BLEND)
    }

    // ── Glass ─────────────────────────────────────────────────────────────

    private fun drawBubble(f: Frame, bubble: BubbleDraw) {
        val s = f.density
        val need = (bubble.count + 1) * 8
        if (primBuffer.capacity() < need) primBuffer = floats(need * 2)
        primBuffer.clear()
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var used = 0
        for (i in 0 until bubble.count) {
            val rad = bubble.prims[i * 3 + 2] * s
            if (rad < .5f) continue
            val dx = bubble.prims[i * 3] * s
            val dy = bubble.prims[i * 3 + 1] * s
            primBuffer.put(dx).put(fbH - dy).put(rad).put(rad).put(rad).put(1f).put(0f).put(0f)
            minX = min(minX, dx - rad); maxX = max(maxX, dx + rad)
            minY = min(minY, dy - rad); maxY = max(maxY, dy + rad)
            used++
        }
        if (used == 0) return
        val box = bubble.box
        if (box != null && box[2] > 1 && box[3] > 1) {
            val x0 = box[0] * s; val y0 = box[1] * s; val x1 = (box[0] + box[2]) * s; val y1 = (box[1] + box[3]) * s
            val sm = smoothingFor(box[4], box[2], box[3])
            val hw = (x1 - x0) / 2; val hh = (y1 - y0) / 2
            val corner = min(cornerRadius(box[4], sm, min(box[2], box[3]) / 2) * s, min(hw, hh))
            primBuffer.put((x0 + x1) / 2).put(fbH - (y0 + y1) / 2).put(hw).put(hh).put(corner).put(1f).put(2 + sm * 3).put(0f)
            minX = min(minX, x0); maxX = max(maxX, x1); minY = min(minY, y0); maxY = max(maxY, y1)
            used++
        }
        primBuffer.flip()
        glActiveTexture(GL_TEXTURE2)
        glBindTexture(GL_TEXTURE_2D, primTex)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, 2, used, 0, GL_RGBA, GL_FLOAT, primBuffer)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, sceneTex)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, blurTex[0])

        // glass_rect's distort is in scene UV; on a portrait phone the long side keeps the lip's reach close to the
        // desktop's in UI units, and one value for both axes keeps it round.
        val lens = LENS * max(fbW, fbH)
        val light = f.light
        val p = liquid
        glUseProgram(p)
        glBindVertexArray(vao)
        glUniform1i(loc(p, "Sampler0"), 0)
        glUniform1i(loc(p, "Sampler1"), 1)
        glUniform1i(loc(p, "Sampler2"), 2)
        glUniform4f(loc(p, "uRegion"), 0f, 0f, fbW.toFloat(), fbH.toFloat())
        glUniform1f(loc(p, "uCount"), used.toFloat())
        glUniform1f(loc(p, "uMelt"), bubble.melt * s)
        glUniform1f(loc(p, "uExpo"), 2f)
        glUniform1f(loc(p, "uAlpha"), bubble.alpha)
        glUniform1f(loc(p, "uGlass"), 1f)
        glUniform3f(loc(p, "uBase"), r(f.base), g(f.base), b(f.base))
        glUniform4f(loc(p, "uTint"), r(f.tint), g(f.tint), b(f.tint), K.GLASS_BLEND)
        glUniform2f(loc(p, "uLens"), lens, lens)
        glUniform1f(loc(p, "uHalfMin"), bubble.halfSize * s)
        glUniform1f(loc(p, "uClarity"), .15f)
        glUniform1f(loc(p, "uBand"), bubble.band)
        glUniform1f(loc(p, "uSaturate"), if (light) 1.8f else 2.6f)
        glUniform1f(loc(p, "uVivid"), if (light) 1.25f else 1.6f)
        glUniform3f(loc(p, "uAnchor"), r(f.base), g(f.base), b(f.base))
        glUniform1f(loc(p, "uRimPow"), 3f)
        glUniform1f(loc(p, "uLipLight"), .08f)
        glUniform1f(loc(p, "uFrost"), .15f)
        glUniform4f(loc(p, "uRim"), r(bubble.rim), g(bubble.rim), b(bubble.rim), a(bubble.rim))
        glUniform1f(loc(p, "uRimW"), max(1f, s))
        glUniform1f(loc(p, "uSpecular"), if (light) 0f else .35f)
        glUniform2f(loc(p, "uLightDir"), .4f, .9f)
        glUniform4f(loc(p, "uRing"), r(bubble.ring), g(bubble.ring), b(bubble.ring), a(bubble.ring))
        glUniform2f(loc(p, "uRingShape"), bubble.ringOffset * s, max(1f, s))
        val margin = (bubble.ringOffset + 1) * s + bubble.melt * s * .5f + 3
        quad(p, minX - margin, minY - margin, maxX + margin, maxY + margin)
    }

    // ── Links ─────────────────────────────────────────────────────────────

    private var ribbonX = FloatArray(128)
    private var ribbonY = FloatArray(128)
    private var ribbonNx = FloatArray(128)
    private var ribbonNy = FloatArray(128)
    private var ribbonA = FloatArray(128)

    /**
     * CanvasView.ribbon: one feathered strip whose ends fade in over the stretch under the glass and a little beyond. A
     * dashed link is its dashes in the same strip: each dash's ends are repeated with alpha 0, so the stretch across a gap
     * is transparent, and a dash's own vertices keep the line's alpha (fading only near the link's ends).
     */
    private fun ribbon(link: LinkDraw, s: Float) {
        val src = link.points
        if (src.size < 4) return
        val pieces = if (link.dash > 0f) dashes(src, link.dash, link.gap) else listOf(src)
        if (pieces.isEmpty()) return
        val period = (link.dash + link.gap) * s
        val half = max(link.width * s, 1f) / 2
        val feather = 1f
        val length = polylineLength(src) * s
        val fade = if (link.fade <= 0f) 0f else min(.35f * length, link.fade * s)
        val ca = a(link.argb)
        var count = (pieces.size - 1) * 2
        for (p in pieces) count += p.size / 2
        if (ribbonX.size < count) {
            val size = count * 2
            ribbonX = FloatArray(size); ribbonY = FloatArray(size); ribbonNx = FloatArray(size); ribbonNy = FloatArray(size); ribbonA = FloatArray(size)
        }
        var v = 0
        fun put(x: Float, y: Float, nx: Float, ny: Float, alpha: Float) {
            ribbonX[v] = x; ribbonY[v] = y; ribbonNx[v] = nx; ribbonNy[v] = ny; ribbonA[v] = alpha
            v++
        }
        for ((index, pts) in pieces.withIndex()) {
            val n = pts.size / 2
            var along = if (link.dash > 0f) index * period else 0f
            for (k in 0 until n) {
                val ia = max(0, k - 1); val ib = min(n - 1, k + 1)
                var tx = (pts[ib * 2] - pts[ia * 2]) * s
                var ty = (pts[ib * 2 + 1] - pts[ia * 2 + 1]) * s
                var len = hypot(tx, ty)
                if (len < 1e-4f) { tx = 1f; ty = 0f; len = 1f }
                val nx = -ty / len; val ny = tx / len
                if (k > 0) along += hypot((pts[k * 2] - pts[k * 2 - 2]) * s, (pts[k * 2 + 1] - pts[k * 2 - 1]) * s)
                val px = pts[k * 2] * s; val py = pts[k * 2 + 1] * s
                val fa = if (fade <= 0f) ca else ramp(fade, along) * ramp(fade, length - along) * ca
                if (k == 0 && index > 0) put(px, py, nx, ny, 0f)
                put(px, py, nx, ny, fa)
                if (k == n - 1 && index < pieces.size - 1) put(px, py, nx, ny, 0f)
            }
        }
        val need = v * 2 * 6
        if (colorBuffer.capacity() < need) colorBuffer = floats(need * 2)
        glUseProgram(color)
        glUniform2f(loc(color, "viewport"), fbW.toFloat(), fbH.toFloat())
        glBindVertexArray(colorVao)
        glBindBuffer(GL_ARRAY_BUFFER, colorVbo)
        val cr = r(link.argb); val cg = g(link.argb); val cb = b(link.argb)
        // core, left feather, right feather
        for (strip in 0..2) {
            colorBuffer.clear()
            for (k in 0 until v) {
                val px = ribbonX[k]; val py = ribbonY[k]; val nx = ribbonNx[k]; val ny = ribbonNy[k]; val fa = ribbonA[k]
                when (strip) {
                    0 -> {
                        vertex(px + nx * half, py + ny * half, cr, cg, cb, fa)
                        vertex(px - nx * half, py - ny * half, cr, cg, cb, fa)
                    }
                    1 -> {
                        vertex(px + nx * half, py + ny * half, cr, cg, cb, fa)
                        vertex(px + nx * (half + feather), py + ny * (half + feather), cr, cg, cb, 0f)
                    }
                    else -> {
                        vertex(px - nx * half, py - ny * half, cr, cg, cb, fa)
                        vertex(px - nx * (half + feather), py - ny * (half + feather), cr, cg, cb, 0f)
                    }
                }
            }
            colorBuffer.flip()
            glBufferData(GL_ARRAY_BUFFER, colorBuffer.remaining() * 4, colorBuffer, GL_STREAM_DRAW)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, v * 2)
        }
    }

    /** A small filled disc with a one-pixel feathered rim. */
    private fun drawDot(dot: DotDraw, s: Float) {
        val steps = 16
        val cx = dot.x * s; val cy = dot.y * s
        val rad = max(dot.radius * s, .75f)
        val need = (steps + 1) * 2 * 6
        if (colorBuffer.capacity() < need) colorBuffer = floats(need * 2)
        glUseProgram(color)
        glUniform2f(loc(color, "viewport"), fbW.toFloat(), fbH.toFloat())
        glBindVertexArray(colorVao)
        glBindBuffer(GL_ARRAY_BUFFER, colorVbo)
        val cr = r(dot.argb); val cg = g(dot.argb); val cb = b(dot.argb); val ca = a(dot.argb)
        for (ring in 0..1) {
            colorBuffer.clear()
            for (i in 0..steps) {
                val angle = (i * 2 * Math.PI / steps).toFloat()
                val ux = kotlin.math.cos(angle); val uy = kotlin.math.sin(angle)
                if (ring == 0) {
                    vertex(cx, cy, cr, cg, cb, ca)
                    vertex(cx + ux * rad, cy + uy * rad, cr, cg, cb, ca)
                } else {
                    vertex(cx + ux * rad, cy + uy * rad, cr, cg, cb, ca)
                    vertex(cx + ux * (rad + 1f), cy + uy * (rad + 1f), cr, cg, cb, 0f)
                }
            }
            colorBuffer.flip()
            glBufferData(GL_ARRAY_BUFFER, colorBuffer.remaining() * 4, colorBuffer, GL_STREAM_DRAW)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, (steps + 1) * 2)
        }
    }

    /** Premultiplied vertex. */
    private fun vertex(x: Float, y: Float, r: Float, g: Float, b: Float, a: Float) {
        colorBuffer.put(x).put(y).put(r * a).put(g * a).put(b * a).put(a)
    }

    // ── Logos ─────────────────────────────────────────────────────────────

    private fun drawLogo(agent: AgentDraw, s: Float) {
        val tex = logo(agent.icon)
        if (tex == 0) return
        val size = agent.size * s
        val x0 = agent.cx * s - size / 2
        val y0 = agent.cy * s - size / 2
        glUseProgram(sprite)
        glBindVertexArray(vao)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(loc(sprite, "Sampler0"), 0)
        val a = agent.alpha * a(agent.tint)
        glUniform4f(loc(sprite, "uTint"), r(agent.tint) * a, g(agent.tint) * a, b(agent.tint) * a, a)
        quad(sprite, x0, y0, x0 + size, y0 + size)
    }

    private fun drawOutline(agent: AgentDraw, s: Float) {
        val tex = field(agent.icon)
        if (tex == 0) return
        val size = agent.size * s
        val pxPerTexel = size / FIELD_LOGO
        val pad = FIELD_PAD * pxPerTexel
        val x0 = agent.cx * s - size / 2 - pad
        val y0 = agent.cy * s - size / 2 - pad
        glUseProgram(outline)
        glBindVertexArray(vao)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(loc(outline, "Sampler0"), 0)
        glUniform1f(loc(outline, "uRange"), FIELD_RANGE)
        glUniform1f(loc(outline, "uPxPerTexel"), pxPerTexel)
        glUniform1f(loc(outline, "uGap"), agent.gap * s)
        glUniform1f(loc(outline, "uWidth"), agent.width * s)
        val c = agent.outline
        val a = a(c) * agent.alpha
        glUniform4f(loc(outline, "uTint"), r(c) * a, g(c) * a, b(c) * a, a)
        quad(outline, x0, y0, x0 + size + pad * 2, y0 + size + pad * 2)
    }

    /**
     * A bubble name: Inter Medium at the UI's small size, white (tinted by the theme colour), drawn with linear filtering
     * at an unrounded position so it moves with its bubble by fractions of a pixel instead of stepping.
     */
    private fun drawLabel(label: Label, f: Frame) {
        val tex = labelTexture(label.text)
        val s = f.density
        val x0 = label.x * s - tex[1] / 2f
        val y0 = label.y * s
        glUseProgram(sprite)
        glBindVertexArray(vao)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex[0])
        glUniform1i(loc(sprite, "Sampler0"), 0)
        val c = f.labelColor
        val a = a(c) * label.alpha
        glUniform4f(loc(sprite, "uTint"), r(c) * a, g(c) * a, b(c) * a, a)
        quad(sprite, x0, y0, x0 + tex[1], y0 + tex[2])
    }

    private fun labelTexture(text: String): IntArray {
        labelTextures[text]?.let { return it }
        val metrics = context.resources.displayMetrics
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, dev.pointbridge.remote.R.font.inter_medium) }.getOrNull()
            textSize = 12f * metrics.density * context.resources.configuration.fontScale
            color = android.graphics.Color.WHITE
        }
        val fm = paint.fontMetrics
        val w = kotlin.math.ceil(paint.measureText(text).toDouble()).toInt() + 4
        val h = kotlin.math.ceil((fm.descent - fm.ascent).toDouble()).toInt() + 4
        val bmp = Bitmap.createBitmap(max(1, w), max(1, h), Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bmp).drawText(text, 2f, 2f - fm.ascent, paint)
        val id = IntArray(1)
        glGenTextures(1, id, 0)
        glBindTexture(GL_TEXTURE_2D, id[0])
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        bmp.recycle()
        val entry = intArrayOf(id[0], w, h)
        labelTextures[text] = entry
        if (labelTextures.size > 64) {
            val oldest = labelTextures.keys.first()
            labelTextures.remove(oldest)?.let { glDeleteTextures(1, intArrayOf(it[0]), 0) }
        }
        return entry
    }

    private fun bitmap(icon: String): Bitmap? {
        val res = providerRes(icon)
        if (res == 0) return null
        val options = BitmapFactory.Options().apply { inScaled = false; inPremultiplied = true }
        return runCatching { BitmapFactory.decodeResource(context.resources, res, options) }.getOrNull()
    }

    private fun logo(icon: String): Int = logos.getOrPut(icon) {
        val bmp = bitmap(icon) ?: return@getOrPut 0
        val id = IntArray(1)
        glGenTextures(1, id, 0)
        glBindTexture(GL_TEXTURE_2D, id[0])
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        glGenerateMipmap(GL_TEXTURE_2D)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        bmp.recycle()
        id[0]
    }

    /**
     * The logo's silhouette (alpha >= 50% at [FIELD_LOGO] px) as a distance field: texels past its edge, measured
     * like Icons.outlineImage (to the nearest edge pixel, less half a pixel), padded by [FIELD_PAD] on every side.
     */
    private fun field(icon: String): Int = fields.getOrPut(icon) {
        val src = bitmap(icon) ?: return@getOrPut 0
        val logoPx = FIELD_LOGO.toInt()
        val scaled = Bitmap.createScaledBitmap(src, logoPx, logoPx, true)
        src.recycle()
        val w = logoPx
        val argb = IntArray(w * w)
        scaled.getPixels(argb, 0, w, 0, 0, w, w)
        scaled.recycle()
        val inside = BooleanArray(w * w) { (argb[it] ushr 24) >= 128 }
        val edges = ArrayList<Int>()
        for (y in 0 until w) for (x in 0 until w) {
            val i = y * w + x
            if (!inside[i]) continue
            val border = x == 0 || y == 0 || x == w - 1 || y == w - 1 || !inside[i - 1] || !inside[i + 1] || !inside[i - w] || !inside[i + w]
            if (border) edges += i
        }
        val pad = FIELD_PAD.toInt()
        val ow = w + pad * 2
        val bytes = ByteBuffer.allocateDirect(ow * ow)
        val limit = (FIELD_RANGE + 1) * (FIELD_RANGE + 1)
        val ex = IntArray(edges.size) { edges[it] % w }
        val ey = IntArray(edges.size) { edges[it] / w }
        for (y in 0 until ow) for (x in 0 until ow) {
            val lx = x - pad; val ly = y - pad
            val d: Float = if (lx in 0 until w && ly in 0 until w && inside[ly * w + lx]) {
                -1f
            } else {
                var best = limit
                for (k in ex.indices) {
                    val dx = (lx - ex[k]).toFloat(); val dy = (ly - ey[k]).toFloat()
                    val d2 = dx * dx + dy * dy
                    if (d2 < best) best = d2
                }
                min(FIELD_RANGE, sqrt(best) - .5f)
            }
            bytes.put((clamp(.5f + d / (2 * FIELD_RANGE), 0f, 1f) * 255 + .5f).toInt().toByte())
        }
        bytes.flip()
        val id = IntArray(1)
        glGenTextures(1, id, 0)
        glBindTexture(GL_TEXTURE_2D, id[0])
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, ow, ow, 0, GL_RED, GL_UNSIGNED_BYTE, bytes)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        id[0]
    }

    // ── GL helpers ────────────────────────────────────────────────────────

    private fun quad(program: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        glUniform4f(loc(program, "rect"), x0, y0, x1, y1)
        glUniform2f(loc(program, "viewport"), fbW.toFloat(), fbH.toFloat())
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun loc(program: Int, name: String): Int = locations.getOrPut(program) { HashMap() }.getOrPut(name) { glGetUniformLocation(program, name) }

    private fun program(vertexSource: String, fragmentSource: String): Int {
        val vertex = shader(GL_VERTEX_SHADER, vertexSource)
        val fragment = shader(GL_FRAGMENT_SHADER, fragmentSource)
        val program = glCreateProgram()
        glAttachShader(program, vertex)
        glAttachShader(program, fragment)
        glBindAttribLocation(program, 0, "corner")
        glLinkProgram(program)
        glDeleteShader(vertex)
        glDeleteShader(fragment)
        val status = IntArray(1)
        glGetProgramiv(program, GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = glGetProgramInfoLog(program)
            glDeleteProgram(program)
            throw IllegalStateException(log)
        }
        return program
    }

    private fun shader(type: Int, source: String): Int {
        val s = glCreateShader(type)
        glShaderSource(s, source)
        glCompileShader(s)
        val status = IntArray(1)
        glGetShaderiv(s, GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = glGetShaderInfoLog(s)
            glDeleteShader(s)
            throw IllegalStateException(log + "\n" + source.lines().take(12).joinToString("\n"))
        }
        return s
    }

    private fun texture(filter: Int): Int {
        val id = IntArray(1)
        glGenTextures(1, id, 0)
        glBindTexture(GL_TEXTURE_2D, id[0])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        return id[0]
    }

    /** 256×256 random bytes with the desktop's seed, so the clouds have the same shapes. */
    private fun noiseTexture(): Int {
        val bytes = ByteBuffer.allocateDirect(256 * 256)
        val random = java.util.SplittableRandom(0x5eed)
        repeat(256 * 256) { bytes.put(random.nextInt(256).toByte()) }
        bytes.flip()
        val id = texture(GL_NEAREST)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, 256, 256, 0, GL_RED, GL_UNSIGNED_BYTE, bytes)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4)
        return id
    }

    companion object {
        private const val TAG = "PointbridgeCanvas"
        /** glass_rect's uLens: Glass Refraction 0.6 × 0.30, halved. */
        private const val LENS = .6f * .30f * .5f
        private const val FIELD_LOGO = 128f
        private const val FIELD_PAD = 24f
        private const val FIELD_RANGE = 24f

        private fun floats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        private fun r(c: Int) = ((c shr 16) and 255) / 255f
        private fun g(c: Int) = ((c shr 8) and 255) / 255f
        private fun b(c: Int) = (c and 255) / 255f
        private fun a(c: Int) = ((c ushr 24) and 255) / 255f
    }
}
