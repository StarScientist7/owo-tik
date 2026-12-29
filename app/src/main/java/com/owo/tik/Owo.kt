package com.owo.tik

// OWO, TIK's little mascot. His face is his name: two round "O" eyes and a "w" mouth.
// Drawn in code, no images. Two ways to use him:
//   • stage: a see-through layer over the whole header. scene() tells him where the floors are
//     (the gap after "OWO TIK", and the free space right of the tagline / Wi-Fi pill) and where
//     the (i) button is: he's hidden inside it, so he truly walks out from BEHIND it.
//   • portrait = true: a still OWO inside a card (welcome, tour, tips) who waves hello.
//   • film = true: never on screen; frame() draws him into a picture or a video (song card, brag cards).
// Life: breathe, blink, glance, stroll, hop between floors; every 8-15 s an act (hum, memories
// hologram, photo snap, DJ scratch, late-night nap); reactions to paste / download / saved / failed.
// Animates only while visible; still and smiling when "Remove animations" is on. Never makes a sound.

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class Owo(c: Context, private val portrait: Boolean = false, private val film: Boolean = false) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rr = RectF()
    private val moving = film || ValueAnimator.areAnimatorsEnabled()

    // ---- the scene (stage mode) ----
    private var floorsOf: (() -> List<RectF>)? = null      // left..right = where he may stand, bottom = the floor
    private var hideOf: (() -> RectF?)? = null              // (i) button: he's invisible inside it
    private var memoriesOf: (() -> List<Bitmap>)? = null    // shelf thumbnails for the hologram
    private var avoidOf: (() -> List<RectF>)? = null        // things his speech bubble shouldn't cover (title, (i))
    fun scene(floors: () -> List<RectF>, hide: () -> RectF?, memories: () -> List<Bitmap>, avoid: () -> List<RectF> = { emptyList() }) {
        floorsOf = floors; hideOf = hide; memoriesOf = memories; avoidOf = avoid
    }

    // ---- speech ----
    private var speech = ""; private var speechT = -1f; private var speechDur = 0f
    private var speechLayout: android.text.StaticLayout? = null
    private val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
    /** a little speech bubble for a few seconds (longer lines stay a bit longer) */
    private var held = ""
    private fun sayHeld() { if (held.isNotEmpty()) { val h = held; held = ""; postDelayed({ say(h) }, 900) } }
    fun say(text: String) {
        if (!portrait && !onStage && text.isNotBlank()) { held = text; return }   // not out yet: say it when he walks on
        if (portrait || !onStage || text.isBlank()) return
        speech = text; speechT = 0f; speechLayout = null
        speechDur = (2.4f + text.length * 0.055f).coerceIn(2.8f, 6.5f)
        if (!moving) postDelayed({ speech = ""; speechT = -1f; invalidate() }, (speechDur * 1000).toLong())
        kick(); invalidate()
    }
    /** OWO says something himself (tap, drop, wake) - TIK decides how often via this hook */
    var talk: ((String) -> Unit)? = null
    private fun floors() = floorsOf?.invoke()?.filter { it.width() >= body * 3.2f }.orEmpty()

    // ---- where he is ----
    private var x = -1f; private var gy = -1f               // centre x, floor y (px)
    private var target = -1f
    private var floor = 0
    private var face = -1f                                  // -1 looks left, 1 looks right
    private var onStage = !moving || portrait || film
    private var last = 0L
    private var clock = 0f
    // hop between floors
    private var hopT = -1f; private var hx0 = 0f; private var hy0 = 0f; private var hx1 = 0f; private var hy1 = 0f; private var hopTo = 0

    // ---- little timers ----
    private var nextBlink = 2f; private var blinkT = -1f
    private var nextGlance = 3f; private var look = 0f; private var lookTo = 0f; private var lookDown = 0f
    private var nextStroll = 6f
    private var jumpT = -1f; private var waveT = -1f
    // ---- picked up by a finger ----
    private var pressed = false; private var dragging = false
    private var downX = 0f; private var downY = 0f
    private var dragX = 0f; private var dragG = 0f; private var swing = 0f; private var lastDragX = 0f
    private var fallT = -1f; private var fx0 = 0f; private var fg0 = 0f; private var fx1 = 0f; private var fg1 = 0f
    private var fallFloor = 0; private var fallDur = 0.4f; private var landT = -1f
    private val slop = android.view.ViewConfiguration.get(c).scaledTouchSlop

    // ---- acts + reactions ----
    private var act = ""; private var actT = 0f; private var actReady = false; private var nextAct = 9f
    private var busy = false                                // a download is running
    private class Bit(val x: Float, val glyph: String, val color: Int, val life: Float, val rise: Float, var t: Float = 0f)
    private val bits = ArrayList<Bit>(); private var bitEvery = 0f
    private var holo: List<Bitmap> = emptyList()

    // ---- the preview's dance floor: while the music plays he dances, and now and then somersaults over the record ----
    var party = false
        set(v) { if (field == v) return; field = v; if (act.isNotEmpty()) endAct(); crossIn = if (calm) 11f else 3f; kick() }
    /** what the music is doing right now; null or false = no idea, so he just sways */
    var song: ((Groove.Now) -> Boolean)? = null
    /** over a video: he only sways, in a corner, and never somersaults or plays DJ in front of the picture */
    var calm = false
    private val ear = Groove.Now()
    private var crossIn = 3f
    private var mood = 0                                                      // 0 a sad song: he sways. 1 a groove: steps. 2 a party: jumps and somersaults
    private var moodFor = 99f; private var lost = 0f
    private var pep = 0f                                                      // [mood], eased, so he never snaps from one dance to another
    private var step = 0.0                                                    // where in the dance he is; whole numbers = on the beat
    private var heardAt = -1.0; private var slow = 2; private var thump = 0f
    private val move get() = (step / 8).toInt() % (if (mood == 2) 3 else 2)   // 0 two-step, 1 arms in the air, 2 jumping
    private val beat get() = (PI * (step % 48.0)).toFloat()

    private fun d(v: Float) = context.dp(v)
    private val body get() = d(13f)
    private val k get() = if (portrait) height / context.dp(56f) else 1f
    private val wide get() = width / k
    private fun cur() = floors().getOrNull(floor) ?: floors().firstOrNull()
    private val room get() = if (song != null) 2.15f else 1.5f               // a dancer needs space for his arms
    private fun lo() = (cur()?.left ?: 0f) + body * room
    private fun hi() = (cur()?.right ?: wide) - body * room

    init {
        contentDescription = "OWO, TIK's little mascot"
        if (portrait) nextAct = 1e9f
    }

    override fun onMeasure(w: Int, h: Int) =
        if (portrait) setMeasuredDimension(resolveSize(context.dpi(56), w), resolveSize(context.dpi(56), h))
        else setMeasuredDimension(MeasureSpec.getSize(w),        // stage: take the header's height, never ask for more
            if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else 0)

    fun wave() { if (moving) { waveT = 0f; kick() } }

    /** after the opening REC→flash: he walks out from behind the (i) */
    fun enter(from: Float? = null) {
        if (!moving || portrait) { onStage = true; place(); invalidate(); sayHeld(); return }
        if (onStage) return
        val f = floors().firstOrNull() ?: return
        val h = hideOf?.invoke()
        onStage = true; floor = 0; gy = f.bottom; face = -1f; sayHeld()
        x = from ?: h?.centerX() ?: (f.right + body * 2)
        target = lo() + (hi() - lo()) * (0.5f + Random.nextFloat() * 0.4f)
        kick()
    }
    private fun place() {
        if (portrait) return
        val f = floors().firstOrNull() ?: return
        floor = 0; gy = f.bottom; x = (lo() + hi()) / 2; target = x
    }

    // ---------------------------------------------------------------- reactions (called by TIK)
    fun react(what: String) {
        if (!onStage || portrait || !moving) return
        when (what) {
            "paste" -> { endAct(); lookTo = -0.8f; lookDown = 1f; nextGlance = 1.5f; bits += Bit(x + body * 0.6f, "!", Pal.red, 1.0f, d(10f)) }
            "saved" -> { endAct(); jumpT = 0f; startAct("cheer") }
            "failed" -> { endAct(); startAct("facepalm") }
        }
        kick()
    }
    fun busy(on: Boolean) {
        if (portrait || busy == on) return
        busy = on; if (on) { endAct(); target = x } else lookDown = 0f
        kick()
    }

    // ---------------------------------------------------------------- touch: only OWO himself is tappable
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (portrait || !onStage || !moving) return false
        val r = body
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val near = hopT < 0 && fallT < 0 && abs(e.x - x) < r * 2.2f && abs(e.y - (gy - r * 1.3f)) < r * 2.2f
                if (!near) return false
                pressed = true; downX = e.x; downY = e.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pressed) return false
                if (!dragging && kotlin.math.hypot(e.x - downX, e.y - downY) > slop) {
                    dragging = true; parent?.requestDisallowInterceptTouchEvent(true)   // the page mustn't scroll away with him
                    endAct(); jumpT = -1f; waveT = -1f; busyLook(false)
                    lastDragX = x
                }
                if (dragging) { holdAt(e.x, e.y); kick() }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) drop()
                else if (pressed) {
                    val wasNapping = act == "nap"
                    endAct(); jumpT = 0f; waveT = if (wasNapping) -1f else 0f
                    if (wasNapping) bits += Bit(x, "!", Pal.red, 0.9f, d(12f))
                    face = if (Random.nextBoolean()) -1f else 1f; kick(); performClick()
                    talk?.invoke(if (wasNapping) OwoLines.wake() else if (Random.nextInt(3) == 0) OwoLines.tap() else "")
                }
                pressed = false
            }
            MotionEvent.ACTION_CANCEL -> { if (dragging) drop(); pressed = false }
        }
        return true
    }
    private fun busyLook(on: Boolean) { if (!on) lookDown = 0f }

    /** the finger holds him by the head; he stays inside the header */
    private fun holdAt(fx: Float, fy: Float) {
        val r = body
        dragX = fx.coerceIn(r * 1.3f, width - r * 1.3f)
        dragG = (fy + r * 2.2f).coerceIn(r * 2.4f, height.toFloat() + r * 0.5f)
    }

    /** let go: he falls onto the nearest floor and lands with a little squash */
    private fun drop() {
        dragging = false; pressed = false
        val fl = floors()
        if (fl.isEmpty()) { x = dragX; gy = dragG; target = x; return }
        val r = body
        fun cost(f: RectF): Float {
            val out = when { dragX < f.left -> f.left - dragX; dragX > f.right -> dragX - f.right; else -> 0f }
            val below = f.bottom - dragG                          // floors under him are where he'd naturally fall
            return out + (if (below >= -r) below * 0.6f else -below * 2f)
        }
        val i = fl.indices.minBy { cost(fl[it]) }
        val f = fl[i]
        fx0 = dragX; fg0 = dragG
        fx1 = dragX.coerceIn(f.left + r * 1.5f, f.right - r * 1.5f); fg1 = f.bottom
        fallFloor = i
        fallDur = (0.18f + kotlin.math.sqrt(abs(fg1 - fg0) / d(300f))).coerceIn(0.18f, 0.6f)
        fallT = 0f; kick()
        if (Random.nextInt(3) == 0) talk?.invoke(OwoLines.drop())
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (portrait) { x = wide / 2; target = x; return }
        if (onStage && gy < 0) post { place(); invalidate() }
    }

    // ---- runs only while visible ----
    private val seen = Rect()
    private fun visible() = isAttachedToWindow && windowVisibility == VISIBLE && isShown && getGlobalVisibleRect(seen)
    private var ticking = false
    /** film: where he stands now */
    val spot get() = x
    /** film: the next moment, [dt] seconds later, drawn on [c] */
    fun frame(c: Canvas, dt: Float) { if (x < 0) place(); step(dt); onDraw(c) }
    private fun kick() { if (film) return; if (moving && !ticking) { ticking = true; last = 0L; postInvalidateOnAnimation() } }
    private val retry = Runnable { if (visible()) kick() else recheck() }
    private fun recheck() { removeCallbacks(retry); postDelayed(retry, 600) }
    override fun onWindowVisibilityChanged(v: Int) { super.onWindowVisibilityChanged(v); if (v == VISIBLE) kick() }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        kick(); if (portrait) postDelayed({ wave() }, 250)
    }
    override fun onDetachedFromWindow() { removeCallbacks(retry); ticking = false; super.onDetachedFromWindow() }

    // ---------------------------------------------------------------- life
    private fun step(dt: Float) {
        clock += dt
        val napping = act == "nap"
        nextBlink -= dt
        if (nextBlink <= 0 && !napping) { blinkT = 0f; nextBlink = 2.5f + Random.nextFloat() * 2.5f; if (Random.nextInt(5) == 0) nextBlink = 0.35f }
        if (blinkT >= 0) { blinkT += dt; if (blinkT > 0.16f) blinkT = -1f }
        nextGlance -= dt
        if (nextGlance <= 0 && act.isEmpty() && !busy) {
            lookTo = listOf(-1f, -0.5f, 0f, 0f, 0.5f, 1f).random(); lookDown = 0f
            nextGlance = 1.5f + Random.nextFloat() * 3f
        }
        look += (lookTo - look) * (dt * 6f).coerceAtMost(1f)
        bits.forEach { it.t += dt }; bits.removeAll { it.t > it.life }
        if (jumpT >= 0) { jumpT += dt; if (jumpT > 0.45f) jumpT = -1f }
        if (waveT >= 0) { waveT += dt; if (waveT > 1.1f) waveT = -1f }
        if (speechT >= 0) { speechT += dt; if (speechT > speechDur) { speechT = -1f; speech = "" } }
        if (portrait || !onStage) return

        if (landT >= 0) { landT += dt; if (landT > 0.3f) landT = -1f }
        if (dragging) {                                      // dangling from the finger, swinging with its moves
            swing += ((lastDragX - dragX) * 0.9f - swing) * (dt * 8f).coerceAtMost(1f)
            lastDragX = dragX; lookTo = 0f
            return
        }
        if (fallT >= 0) {
            fallT += dt / fallDur
            if (fallT >= 1f) { fallT = -1f; x = fx1; gy = fg1; floor = fallFloor; target = x; landT = 0f; swing = 0f; nextStroll = 3f }
            return
        }
        // hopping between floors
        if (hopT >= 0) {
            hopT += dt / (if (party) 0.9f else 0.6f)
            if (hopT >= 1f) { hopT = -1f; x = hx1; gy = hy1; floor = hopTo; target = x }
            return
        }
        // the floor he's on vanished (e.g. a longer Wi-Fi pill): hop back up
        val fl = floors()
        if (fl.isEmpty()) return
        if (floor >= fl.size) { hopTo(0); return }
        gy = fl[floor].bottom
        if (target > hi() + 1 && x <= hi() + 1) target = hi()      // floor got shorter
        if (target < lo() - 1 && x >= lo() - 1) target = lo()

        if (party && abs(target - x) < 1f) { groove(dt, fl.size); return }
        if (busy) {                                       // watching the download, tapping a foot
            lookTo = -0.6f; lookDown = 1f
        } else if (!calm && act.isEmpty() && abs(target - x) < 1f && jumpT < 0) {
            nextAct -= dt
            if (nextAct <= 0) {
                val night = java.time.LocalTime.now().hour.let { it >= 22 || it < 5 }
                val pool = mutableListOf("hum", "snap", "dj")
                if (memoriesOf?.invoke()?.isNotEmpty() == true) pool += "memories"
                if (night) { pool += "nap"; pool += "nap" }
                startAct(pool.random())
            }
        }
        if (act.isNotEmpty()) runAct(dt)

        // stroll, sometimes hop to the other floor
        if (!calm && act.isEmpty() && !busy && abs(target - x) < 1f) {
            nextStroll -= dt
            if (nextStroll <= 0) {
                nextStroll = 6f + Random.nextFloat() * 8f
                if (fl.size > 1 && Random.nextFloat() < 0.4f) hopTo((floor + 1) % fl.size)
                else target = lo() + Random.nextFloat() * (hi() - lo()).coerceAtLeast(0f)
            }
        }
        val dx = target - x
        if (abs(dx) >= 1f) {
            face = if (dx < 0) -1f else 1f; if (act.isEmpty()) lookTo = face
            x += dx.coerceIn(-d(34f) * dt, d(34f) * dt)
        }
    }

    private fun groove(dt: Float, sides: Int) {
        listen(dt)
        crossIn -= dt; bitEvery -= dt; lookDown = if (mood == 0) 0.5f else 0f
        face = if ((step / 4).toInt() % 2 == 0) 1f else -1f; lookTo = face * (if (mood == 0) 0.25f else 0.6f)
        if (bitEvery <= 0) {
            bitEvery = (0.7f + Random.nextFloat() * 0.4f) * (if (mood == 0) 2.6f else 1f)
            bits += Bit(x + (Random.nextFloat() - 0.5f) * body * 2f, listOf("♪", "♫", "♬").random(), listOf(Pal.red, Pal.gold, Pal.blue).random(), 1.6f, d(44f))
        }
        // no somersaults at a heartbreak
        if (calm) { if (crossIn <= 0) { crossIn = 11f + Random.nextFloat() * 6f; if (sides > 1) hopTo((floor + 1) % sides) } }      // the other corner, now and then
        else if (mood == 0) crossIn = maxOf(crossIn, 2.5f)
        else if (crossIn <= 0) { crossIn = (if (mood == 2) 4f else 8f) + Random.nextFloat() * 3f; if (sides > 1) hopTo((floor + 1) % sides) }
    }

    /** his steps follow the song's own beat; how he moves follows how it feels */
    private fun listen(dt: Float) {
        val on = song?.invoke(ear) == true
        lost = if (on && ear.sure > 0.35f) 0f else lost + dt
        moodFor += dt
        val want = when {
            calm && !film -> 0                                                // in a clip for Status he does dance, still in his corner
            lost > 4f -> 0                                                    // no clear beat: sway rather than guess
            lost > 0f -> mood
            ear.mood > (if (mood == 2) 0.54f else 0.66f) -> 2
            ear.mood > (if (mood >= 1) 0.32f else 0.42f) -> 1
            else -> 0
        }
        if (want != mood && moodFor > 4f) {
            mood = want; moodFor = 0f
            if (BuildConfig.DEBUG) android.util.Log.i("OwoTik", "owo feels $mood: mood %.2f, %.0f bpm, sure %.2f".format(ear.mood, ear.bpm, ear.sure))
        }
        if (BuildConfig.DEBUG && (moodFor / 3f).toInt() != ((moodFor - dt) / 3f).toInt()) android.util.Log.i("OwoTik", "owo hears $on: mood %.2f, %.0f bpm, sure %.2f, dances $mood".format(ear.mood, ear.bpm, ear.sure))
        pep += (mood - pep).coerceIn(-dt * 1.3f, dt * 1.3f)
        thump = maxOf(thump - dt * 6f, if (on) ear.hit * ear.mood else 0f)
        val bpm = if (on && ear.bpm > 0f) ear.bpm else 60f
        if (mood == 0) {                                                      // one slow lean every second or two, however fast the song counts
            if (bpm / slow > 56f) slow *= 2 else if (slow > 1 && bpm / slow < 26f) slow /= 2
            step += bpm / 60.0 / slow * dt; heardAt = -1.0
            return
        }
        val half = if (bpm > 150f) 0.5 else 1.0
        val b = ear.beats * half
        val d = if (!on || heardAt < 0 || abs(b - heardAt) > 0.5) bpm / 60.0 * half * dt else (b - heardAt).coerceAtLeast(0.0)
        step += d; heardAt = if (on) b else -1.0
        if (on) { var off = (b - kotlin.math.floor(b)) - (step - kotlin.math.floor(step)); off -= Math.rint(off); step += off * (dt * 2.5).coerceAtMost(1.0) }        // land on the beat
    }

    private fun hopTo(n: Int) {
        val f = floors().getOrNull(n) ?: return
        hx0 = x; hy0 = gy; hopTo = n
        hx1 = (f.left + body * room + Random.nextFloat() * (f.width() - body * room * 2f).coerceAtLeast(0f))
        hy1 = f.bottom; hopT = 0f
        face = if (hx1 < x) -1f else 1f; lookTo = face
    }

    // ---------------------------------------------------------------- acts
    /** for testing: make him do an act right now */
    fun doAct(a: String) {
        if (!onStage || portrait || !moving) return
        endAct(); if (a == "hop") { if (hopT < 0) hopTo((floor + 1) % floors().size.coerceAtLeast(1)) } else startAct(a); kick()
    }

    private fun startAct(a: String) {
        act = a; actT = 0f; bitEvery = 0.2f; actReady = true
        if (a == "memories") {                               // step aside so the hologram has room on his left
            holo = memoriesOf?.invoke().orEmpty().shuffled().take(3)
            if (holo.isEmpty()) { endAct(); return }
            val room = d(46f)
            target = if (x - lo() >= room) x else (lo() + room).coerceAtMost(hi())
            actReady = false
        }
    }
    private fun endAct() { act = ""; actReady = false; nextAct = 8f + Random.nextFloat() * 7f; lookDown = 0f }
    private fun runAct(dt: Float) {
        if (!actReady) {                                     // walking into place first
            if (abs(target - x) < 1f) { actReady = true; face = -1f } else return
        }
        actT += dt
        bitEvery -= dt
        when (act) {
            "hum" -> {
                if (bitEvery <= 0 && actT < 4f) {
                    bitEvery = 0.55f + Random.nextFloat() * 0.25f
                    bits += Bit(x + (Random.nextFloat() - 0.5f) * body, listOf("♪", "♫", "♪", "♬").random(),
                        if (Random.nextBoolean()) Pal.red else Pal.gold, 1.8f, d(40f))
                }
                if (actT > 4.6f) endAct()
            }
            "memories" -> { lookTo = -1f; if (actT > 5f) endAct() }
            "snap" -> { lookTo = 0f; if (actT > 2.6f) endAct() }
            "dj" -> {
                if (bitEvery <= 0 && actT in 0.6f..3.2f) {
                    bitEvery = 0.7f
                    bits += Bit(x + face * body * 1.4f, listOf("♪", "♫").random(), Pal.blue, 1.4f, d(30f))
                }
                if (actT > 3.8f) endAct()
            }
            "nap" -> {
                if (bitEvery <= 0) { bitEvery = 0.9f; bits += Bit(x + body * 0.7f, listOf("z", "Z", "z").random(), Pal.muted, 2.2f, d(30f)) }
                if (actT > 9f) endAct()
            }
            "cheer" -> {
                if (bitEvery <= 0 && actT < 0.8f) {
                    bitEvery = 0.12f
                    bits += Bit(x + (Random.nextFloat() - 0.5f) * body * 3f, "✦", listOf(Pal.gold, Pal.red, Pal.blue).random(), 0.9f, d(22f))
                }
                if (actT > 1.4f) endAct()
            }
            "facepalm" -> { if (actT > 1.8f) endAct() }
        }
    }

    // ---------------------------------------------------------------- drawing
    override fun onDraw(c: Canvas) {
        if (moving && ticking) {
            if (!visible()) { ticking = false; recheck(); return }
            val now = SystemClock.uptimeMillis()
            val dt = if (last == 0L) 0f else ((now - last) / 1000f).coerceAtMost(0.05f)
            last = now; step(dt)
            postInvalidateOnAnimation()
        }
        if (!onStage) return
        if (!portrait && gy < 0) return
        c.save(); c.scale(k, k)
        if (!dragging && fallT < 0) hideOf?.invoke()?.let { h ->   // invisible inside the (i): he's behind it (not while held: then he's in front)
            path.reset(); path.addCircle(h.centerX(), h.centerY(), h.width() / 2 + d(1.5f), Path.Direction.CW)
            c.clipOutPath(path)
        }
        val r = body
        val hopping = hopT >= 0
        val walking = !hopping && abs(target - x) >= 1f
        var cxBase = x; var ground = if (portrait) height / k - d(5f) else gy
        var lift = 0f
        val held = dragging
        if (held) { cxBase = dragX; ground = dragG }
        if (fallT >= 0) { val t = fallT * fallT; cxBase = fx0 + (fx1 - fx0) * fallT; ground = fg0 + (fg1 - fg0) * t }
        if (hopping) {
            val t = hopT
            cxBase = hx0 + (hx1 - hx0) * t
            ground = hy0 + (hy1 - hy0) * t
            lift = sin(PI * t).toFloat() * d(if (party && !calm) 62f else 16f)
        }
        val dancing = party && moving && !hopping && !walking && !held && fallT < 0
        val hop = if (jumpT >= 0) sin(PI * jumpT / 0.45f).toFloat() * d(12f) else if (dancing && move == 2) abs(sin(beat)) * d(11f) * (pep - 1f).coerceIn(0f, 1f) else 0f
        val bob = if (walking) abs(sin(clock * 9f)) * d(1.8f) else 0f
        val napping = act == "nap" && actReady
        val breathe = when { !moving || walking -> 0f; napping -> sin(clock * 1.3f) * 0.06f; else -> sin(clock * 2.4f) * 0.035f }
        val tapFoot = busy && !walking
        val djBob = if (dancing && move != 2) abs(sin(beat)) * d(2.6f) * pep.coerceAtMost(1.3f) else if (act == "dj" && actReady && actT in 0.4f..3.4f) abs(sin(actT * 9f)) * d(1.6f) else 0f
        val cx = cxBase
        val cy = ground - d(4f) - r - hop - bob - lift - djBob
        val airborne = held || fallT >= 0

        // floating bits (notes, z's, sparkles, !) behind him
        if (bits.isNotEmpty()) {
            p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.typeface = Fonts.bold
            for (b in bits) {
                val f = b.t / b.life
                val zz = b.glyph == "z" || b.glyph == "Z"
                p.textSize = d(if (zz) 11f + 5f * f else 12f + 4f * f)
                p.color = alpha(b.color, (if (f < 0.15f) f / 0.15f else 1f - (f - 0.15f) / 0.85f).coerceIn(0f, 1f))
                val drift = if (zz) f * d(14f) else sin(b.t * 5f) * d(4f)
                c.drawText(b.glyph, b.x + drift, cy - r * 0.7f - f * b.rise, p)
            }
        }

        // the memories hologram: a soft blue screen beside him, flicking through his favourite downloads
        if (act == "memories" && actReady && holo.isNotEmpty()) drawHolo(c, cx, cy, r)

        // shadow
        if (!airborne) {
            p.style = Paint.Style.FILL; p.color = alpha(0xFF000000.toInt(), if (Pal.dark) 0.45f else 0.12f)
            val sw = r * (0.95f - (hop + lift) / d(40f)).coerceAtLeast(0.4f)
            rr.set(cx - sw, ground - d(2.2f), cx + sw, ground + d(1.8f)); c.drawOval(rr, p)
        }

        // feet
        val step = if (walking) sin(clock * 9f) * d(2.5f) else 0f
        val tap = if (tapFoot) abs(sin(clock * 10f)) * d(2.2f) else 0f
        p.color = if (film) 0xFF6E6860.toInt() else if (Pal.dark) 0xFF5A5650.toInt() else Pal.vinyl
        for ((i, side) in listOf(-1f, 1f).withIndex()) {
            val fx = cx + side * r * 0.45f + (if (i == 0) step else -step)
            val up = when {
                airborne -> -d(1.5f) + (if (held) sin(clock * 8f + i * 2f) * d(1.6f) else 0f)   // dangling
                hop > 0 || lift > 0 -> (hop + lift) * 0.7f
                walking && (i == 0) == (step > 0) -> abs(step) * 0.6f
                tapFoot && i == 1 -> tap
                dancing -> (sin(beat) * side).coerceAtLeast(0f) * d(3.6f) * pep.coerceAtMost(1f)          // left, right, left, right
                else -> 0f
            }
            val fy = ground - d(3.2f) - up
            rr.set(fx - d(4f), fy - d(2.6f), fx + d(4f), fy + d(2.6f)); c.drawOval(rr, p)
        }

        c.save()
        val humming = act == "hum" && actT < 4.2f
        if (dancing) {
            c.rotate(sin(beat) * (if (move == 1 && mood > 0) 13f else 8f), cx, ground)
            if (thump > 0f) c.scale(1f + thump * 0.07f, 1f - thump * 0.09f, cx, ground)          // his knees feel every drum
        }
        if (hopping && party && !calm) c.rotate((if (hx1 < hx0) -360f else 360f) * hopT, cx, cy)      // somersault
        if (humming) c.rotate(sin(actT * 4.4f) * 7f, cx, ground)
        if (act == "facepalm") c.rotate(-6f * face, cx, ground)
        if (held) c.rotate((swing * 0.6f).coerceIn(-28f, 28f) + sin(clock * 5f) * 3f, cx, cy - r)   // hangs from the finger
        if (landT >= 0) { val q = sin(PI * landT / 0.3f).toFloat() * 0.16f; c.scale(1f + q, 1f - q, cx, ground) }
        c.scale(1f - breathe * 0.6f, 1f + breathe, cx, cy + r)

        // body
        p.style = Paint.Style.FILL; p.color = cream()
        rr.set(cx - r * 1.08f, cy - r, cx + r * 1.08f, cy + r); c.drawOval(rr, p)
        if (!Pal.dark || calm || (party && hopping)) { p.style = Paint.Style.STROKE; p.strokeWidth = d(1.2f); p.color = alpha(0xFF000000.toInt(), if (Pal.dark) 0.45f else 0.22f); c.drawOval(rr, p) }

        // headphones
        p.style = Paint.Style.STROKE; p.strokeWidth = d(2.2f); p.strokeCap = Paint.Cap.ROUND
        p.color = if (Perk.on) 0xFFB8860B.toInt() else if (film) 0xFF8A847B.toInt() else if (Pal.dark) 0xFF6B665F.toInt() else 0xFF2B2B2B.toInt()
        rr.set(cx - r * 1.12f, cy - r * 1.22f, cx + r * 1.12f, cy + r * 0.9f); c.drawArc(rr, 200f, 140f, false, p)
        p.style = Paint.Style.FILL; p.color = if (Perk.on) 0xFFF2C14E.toInt() else Pal.red   // Studio Pass: golden headphones
        for (side in listOf(-1f, 1f)) {
            val hx = cx + side * r * 1.02f
            rr.set(hx - d(3.6f), cy - r * 0.38f, hx + d(3.6f), cy + r * 0.28f); c.drawRoundRect(rr, d(3f), d(3f), p)
        }

        // face
        val fx = cx + look * r * 0.22f + face * r * 0.06f
        val ey = cy - r * 0.12f + lookDown * r * 0.08f
        val eo = r * 0.36f; val er = r * 0.24f
        val ink = 0xFF1A1A1A.toInt()
        val dreamy = dancing && mood == 0
        val happy = (dancing && !dreamy) || (hopping && party) || humming || (act == "memories" && actReady) || act == "cheer" || (act == "dj" && actT > 0.3f)
        val shut = (napping || act == "facepalm") && !airborne
        p.strokeCap = Paint.Cap.ROUND
        for (side in listOf(-1f, 1f)) {
            val ex = fx + side * eo
            p.style = Paint.Style.STROKE; p.strokeWidth = d(1.8f); p.color = ink
            when {
                airborne -> {                                                                  // "whoa!" wide eyes
                    c.drawCircle(ex, ey, er * 1.15f, p); p.style = Paint.Style.FILL; c.drawCircle(ex, ey, er * 0.3f, p)
                }
                happy -> { rr.set(ex - er, ey - er * 0.6f, ex + er, ey + er * 1.2f); c.drawArc(rr, 200f, 140f, false, p) }   // ^ ^
                dreamy -> { rr.set(ex - er, ey - er * 0.9f, ex + er, ey + er * 0.7f); c.drawArc(rr, 25f, 130f, false, p) }     // eyes closed, lost in it
                shut -> c.drawLine(ex - er, ey + er * 0.2f, ex + er, ey + er * 0.2f, p)                                       // – –
                blinkT >= 0 -> c.drawLine(ex - er, ey, ex + er, ey, p)
                else -> {
                    c.drawCircle(ex, ey, er, p)
                    p.style = Paint.Style.FILL
                    c.drawCircle(ex + look * er * 0.35f, ey + er * (0.1f + 0.3f * lookDown), er * 0.42f, p)
                }
            }
        }
        // blush (rosier when he's happy)
        p.style = Paint.Style.FILL; p.color = alpha(Pal.red, if (happy) 0.55f else 0.35f)
        for (side in listOf(-1f, 1f)) { rr.set(fx + side * r * 0.72f - d(3f), ey + r * 0.22f, fx + side * r * 0.72f + d(3f), ey + r * 0.42f); c.drawOval(rr, p) }
        // mouth: "w" (bigger mid-jump / cheering, a small "o" while napping)
        p.style = Paint.Style.STROKE; p.strokeWidth = d(1.6f); p.strokeJoin = Paint.Join.ROUND; p.color = ink
        val my = cy + r * 0.32f
        val talking = speechT in 0f..(0.35f + speech.length * 0.045f).coerceAtMost(3f) && ((speechT * 8f).toInt() % 2 == 0)
        if (airborne) c.drawCircle(fx, my + r * 0.1f, r * 0.13f, p)
        else if (talking && !napping) { p.style = Paint.Style.FILL; rr.set(fx - r * 0.16f, my - r * 0.02f, fx + r * 0.16f, my + r * 0.26f); c.drawOval(rr, p) }
        else if (napping) c.drawCircle(fx, my + r * 0.08f, r * 0.08f, p)
        else {
            val mw = r * 0.26f; val mh = r * (if (hop > d(4f) || act == "cheer") 0.26f else 0.16f)
            path.reset()
            path.moveTo(fx - mw, my); path.lineTo(fx - mw / 2, my + mh); path.lineTo(fx, my)
            path.lineTo(fx + mw / 2, my + mh); path.lineTo(fx + mw, my)
            c.drawPath(path, p)
        }

        // arms and props, drawn over the body
        when {
            airborne -> { arm(c, cx, cy, r, -1f, 0.9f + sin(clock * 9f) * 0.3f); arm(c, cx, cy, r, 1f, 0.9f + sin(clock * 9f + 2f) * 0.3f) }   // flailing
            waveT >= 0 -> arm(c, cx, cy, r, face, Math.toRadians(45.0 + 28.0 * sin(waveT * 14f)).toFloat())
            hopping && party -> { arm(c, cx, cy, r, -1f, 1.1f); arm(c, cx, cy, r, 1f, 1.1f) }
            dreamy -> { arm(c, cx, cy, r, -1f, 0.05f + 0.12f * sin(beat)); arm(c, cx, cy, r, 1f, 0.05f - 0.12f * sin(beat)) }
            dancing -> when (move) {
                0 -> { arm(c, cx, cy, r, -1f, 0.3f + 0.8f * sin(beat)); arm(c, cx, cy, r, 1f, 0.3f - 0.8f * sin(beat)) }
                1 -> { arm(c, cx, cy, r, -1f, 1.25f + 0.3f * sin(beat)); arm(c, cx, cy, r, 1f, 1.25f - 0.3f * sin(beat)) }
                else -> { val up = 0.2f + abs(sin(beat)); arm(c, cx, cy, r, -1f, up); arm(c, cx, cy, r, 1f, up) }
            }
            act == "cheer" -> { arm(c, cx, cy, r, -1f, 1.2f + 0.2f * sin(actT * 16f)); arm(c, cx, cy, r, 1f, 1.2f + 0.2f * sin(actT * 16f + 1f)) }
            act == "facepalm" -> drawPalm(c, fx, ey, r, er)
            act == "snap" -> drawCamera(c, cx, cy, r)
            act == "dj" && actReady -> drawDeck(c, cx, cy, r)
        }
        c.restore()
        c.restore()
        if (speechT >= 0 && speech.isNotEmpty() && !portrait) drawSpeech(c, cx, cy, r)
    }

    /** handwritten speech bubble with a little tail pointing at his head; avoids the title and (i) */
    private fun drawSpeech(c: Canvas, cx: Float, cy: Float, r: Float) {
        tp.typeface = Fonts.hand; tp.textSize = d(17f); tp.color = Pal.ink
        val maxW = (width * 0.62f).toInt().coerceAtLeast(d(120f).toInt())
        val lay = speechLayout ?: android.text.StaticLayout.Builder.obtain(speech, 0, speech.length, tp, maxW)
            .setLineSpacing(0f, 0.95f).setIncludePad(false).build().also { speechLayout = it }
        var tw = 0f; for (i in 0 until lay.lineCount) tw = maxOf(tw, lay.getLineWidth(i))
        val padX = d(10f); val padY = d(6f); val tail = d(7f)
        val bw = tw + padX * 2; val bh = lay.height + padY * 2
        val headY = cy - r * 0.4f
        // candidate spots: left of him, above him, right of him, below-left; pick the one that covers least
        val cands = listOf(
            RectF(cx - r * 1.5f - tail - bw, headY - bh / 2, cx - r * 1.5f - tail, headY + bh / 2),
            RectF(cx - bw / 2, cy - r * 1.35f - tail - bh, cx + bw / 2, cy - r * 1.35f - tail),
            RectF(cx + r * 1.5f + tail, headY - bh / 2, cx + r * 1.5f + tail + bw, headY + bh / 2),
            RectF(cx - bw + r, cy + r + tail + d(4f), cx + r, cy + r + tail + d(4f) + bh))
        val avoid = avoidOf?.invoke().orEmpty() + listOfNotNull(hideOf?.invoke())
        fun cost(b: RectF): Float {
            var k = 0f
            if (b.left < 0) k += -b.left * 40; if (b.right > width) k += (b.right - width) * 40
            if (b.top < -d(26f)) k += (-d(26f) - b.top) * 40; if (b.bottom > height + d(10f)) k += (b.bottom - height - d(10f)) * 20
            for (a in avoid) { val o = RectF(); if (o.setIntersect(a, b)) k += o.width() * o.height() / d(1f) }
            return k
        }
        val (bi, best) = cands.withIndex().minBy { cost(it.value) }
        val b = RectF(best); if (b.left < d(2f)) b.offset(d(2f) - b.left, 0f); if (b.right > width - d(2f)) b.offset(width - d(2f) - b.right, 0f)
        // fade in / out
        val a = (minOf(speechT / 0.18f, (speechDur - speechT) / 0.3f)).coerceIn(0f, 1f)
        val pop = 0.85f + 0.15f * (speechT / 0.18f).coerceAtMost(1f)
        c.save(); c.scale(pop, pop, b.centerX(), b.centerY())
        path.reset()
        val tx: Float; val ty: Float
        when (bi) {                                                // the tail, pointing at OWO
            0 -> { tx = b.right; ty = (headY).coerceIn(b.top + d(8f), b.bottom - d(8f)); path.moveTo(tx - d(1f), ty - d(5f)); path.lineTo(tx + tail, ty + d(1f)); path.lineTo(tx - d(1f), ty + d(5f)) }
            1 -> { tx = cx.coerceIn(b.left + d(12f), b.right - d(12f)); ty = b.bottom; path.moveTo(tx - d(5f), ty - d(1f)); path.lineTo(tx, ty + tail); path.lineTo(tx + d(5f), ty - d(1f)) }
            2 -> { tx = b.left; ty = (headY).coerceIn(b.top + d(8f), b.bottom - d(8f)); path.moveTo(tx + d(1f), ty - d(5f)); path.lineTo(tx - tail, ty + d(1f)); path.lineTo(tx + d(1f), ty + d(5f)) }
            else -> { tx = (cx - r * 0.3f).coerceIn(b.left + d(12f), b.right - d(12f)); ty = b.top; path.moveTo(tx - d(5f), ty + d(1f)); path.lineTo(tx + d(2f), ty - tail); path.lineTo(tx + d(5f), ty + d(1f)) }
        }
        path.close()
        val bubble = Path().apply { addRoundRect(b, d(12f), d(12f), Path.Direction.CW) }
        bubble.op(path, Path.Op.UNION); path.set(bubble)                 // one outline: bubble + tail
        p.style = Paint.Style.FILL; p.color = alpha(Pal.card, a)
        p.setShadowLayer(d(6f), 0f, d(2f), alpha(0xFF000000.toInt(), 0.35f * a)); c.drawPath(path, p); p.clearShadowLayer()
        p.style = Paint.Style.STROKE; p.strokeWidth = d(1.2f); p.color = alpha(Pal.red, 0.55f * a); c.drawPath(path, p)
        c.save(); c.translate(b.left + padX, b.top + padY); tp.alpha = (255 * a).toInt(); lay.draw(c); c.restore()
        c.restore()
    }

    private fun arm(c: Canvas, cx: Float, cy: Float, r: Float, side: Float, a: Float) {
        val len = r * 0.85f
        val sx = cx + side * r * 0.92f; val sy = cy + r * 0.38f
        val ex = sx + side * cos(a) * len; val ey = sy - sin(a) * len
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = d(3.4f); p.color = cream()
        c.drawLine(sx, sy, ex, ey, p)
        p.style = Paint.Style.FILL; c.drawCircle(ex, ey, d(2.8f), p)
        if (!Pal.dark) { p.style = Paint.Style.STROKE; p.strokeWidth = d(1f); p.color = alpha(0xFF000000.toInt(), 0.22f); c.drawCircle(ex, ey, d(2.8f), p) }
    }

    /** a hand over his eyes */
    private fun drawPalm(c: Canvas, fx: Float, ey: Float, r: Float, er: Float) {
        val t = (actT / 0.25f).coerceAtMost(1f)
        p.style = Paint.Style.FILL; p.color = cream()
        rr.set(fx - r * 0.62f, ey - er * 1.4f + (1 - t) * r, fx + r * 0.2f, ey + er * 1.2f + (1 - t) * r)
        c.drawRoundRect(rr, d(4f), d(4f), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = d(1f); p.color = alpha(0xFF000000.toInt(), 0.3f)
        c.drawRoundRect(rr, d(4f), d(4f), p)
        for (i in 1..2) c.drawLine(rr.left + rr.width() * i / 3f, rr.top + d(1.5f), rr.left + rr.width() * i / 3f, rr.top + rr.height() * 0.45f, p)
    }

    /** a tiny camera up to his face, then a flash and a little photo floats away */
    private fun drawCamera(c: Canvas, cx: Float, cy: Float, r: Float) {
        val up = (actT / 0.35f).coerceAtMost(1f) * (if (actT > 1.9f) (1f - (actT - 1.9f) / 0.3f).coerceAtLeast(0f) else 1f)
        if (up > 0f) {
            val camY = cy + r * 0.9f - up * r * 0.95f
            p.style = Paint.Style.FILL; p.color = 0xFF2A2A2A.toInt()
            rr.set(cx - r * 0.75f, camY - r * 0.42f, cx + r * 0.75f, camY + r * 0.42f); c.drawRoundRect(rr, d(3f), d(3f), p)
            rr.set(cx + r * 0.25f, camY - r * 0.58f, cx + r * 0.6f, camY - r * 0.38f); c.drawRect(rr, p)
            p.color = 0xFF555555.toInt(); c.drawCircle(cx, camY, r * 0.3f, p)
            p.color = Pal.blue; c.drawCircle(cx, camY, r * 0.17f, p)
            p.color = Pal.red; c.drawCircle(cx - r * 0.55f, camY - r * 0.24f, r * 0.07f, p)
        }
        val ft = actT - 1.0f                                   // the flash
        if (ft in 0f..0.35f) {
            val f = ft / 0.35f
            p.style = Paint.Style.FILL; p.color = alpha(Color.WHITE, 0.85f * (1f - f))
            c.drawCircle(cx, cy - r * 0.1f, r * (0.6f + 1.8f * f), p)
        }
        val pt = actT - 1.25f                                  // the photo pops out and drifts up
        if (pt in 0f..1.35f) {
            val f = pt / 1.35f
            val px = cx + face * r * (1.1f + 0.6f * f); val py = cy - r * 0.4f - f * d(18f)
            c.save(); c.rotate(face * (8f + 14f * f), px, py)
            p.style = Paint.Style.FILL; p.color = alpha(Color.WHITE, 1f - f * f)
            rr.set(px - r * 0.45f, py - r * 0.55f, px + r * 0.45f, py + r * 0.55f); c.drawRect(rr, p)
            p.color = alpha(Pal.blue, 0.8f * (1f - f * f))
            rr.set(px - r * 0.36f, py - r * 0.46f, px + r * 0.36f, py + r * 0.22f); c.drawRect(rr, p)
            c.restore()
        }
    }

    /** a mini turntable in front of him; one hand scratches the record */
    private fun drawDeck(c: Canvas, cx: Float, cy: Float, r: Float) {
        val dx = cx + face * r * 0.15f; val dy = cy + r * 0.78f
        p.style = Paint.Style.FILL; p.color = 0xFF2A2A2A.toInt()
        rr.set(dx - r * 1.05f, dy - r * 0.28f, dx + r * 1.05f, dy + r * 0.32f); c.drawRoundRect(rr, d(3f), d(3f), p)
        p.color = 0xFF0E0E0E.toInt(); rr.set(dx - r * 0.78f, dy - r * 0.26f, dx + r * 0.5f, dy + r * 0.2f); c.drawOval(rr, p)
        p.color = Pal.red; c.drawCircle(dx - r * 0.14f, dy - r * 0.03f, r * 0.12f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = d(0.8f); p.color = alpha(Color.WHITE, 0.25f)
        val a = Math.toRadians(actT * 900.0)
        c.drawLine(dx - r * 0.14f, dy - r * 0.03f, dx - r * 0.14f + (cos(a) * r * 0.55f).toFloat(), dy - r * 0.03f + (sin(a) * r * 0.2f).toFloat(), p)
        val hx = dx - r * 0.14f + sin(actT * 11f) * r * 0.32f  // scratching hand
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = d(3.2f); p.color = cream()
        c.drawLine(cx - face * r * 0.8f, cy + r * 0.3f, hx, dy - r * 0.12f, p)
        p.style = Paint.Style.FILL; c.drawCircle(hx, dy - r * 0.12f, d(2.6f), p)
    }

    /** soft blue hologram to his left: flickers on, shows each memory ~1.4 s, flickers off */
    private fun drawHolo(c: Canvas, cx: Float, cy: Float, r: Float) {
        val t = actT
        val on = when { t < 0.35f -> if ((t * 30).toInt() % 2 == 0) t / 0.35f else 0.2f; t > 4.6f -> ((5f - t) / 0.4f).coerceIn(0f, 1f); else -> 1f }
        if (on <= 0f) return
        val w = d(38f); val h = d(27f)
        val right = cx - r * 1.35f; val top = cy - r * 1.05f - h * 0.35f
        val blue = Pal.blue
        p.style = Paint.Style.FILL; p.color = alpha(blue, 0.16f * on)           // the beam from his hand
        path.reset(); path.moveTo(cx - r * 0.9f, cy + r * 0.25f); path.lineTo(right, top); path.lineTo(right, top + h); path.close()
        c.drawPath(path, p)
        rr.set(right - w, top, right, top + h)
        val img = holo[((t / 1.4f).toInt()).coerceAtMost(holo.size - 1)]
        c.save(); path.reset(); path.addRoundRect(rr, d(4f), d(4f), Path.Direction.CW); c.clipPath(path)
        p.color = Color.WHITE; p.alpha = (200 * on).toInt()
        val sa = img.width.toFloat() / img.height; val da = rr.width() / rr.height()
        val src = if (sa > da) { val ww = (img.height * da).toInt(); Rect((img.width - ww) / 2, 0, (img.width + ww) / 2, img.height) }
                  else { val hh = (img.width / da).toInt(); Rect(0, (img.height - hh) / 2, img.width, (img.height + hh) / 2) }
        c.drawBitmap(img, src, rr, p); p.alpha = 255
        p.color = alpha(blue, 0.35f * on); c.drawRect(rr, p)                              // blue tint
        p.color = alpha(Color.WHITE, 0.12f * on)                                           // scanlines
        var sy = rr.top + ((t * d(10f)) % d(3f)); while (sy < rr.bottom) { c.drawRect(rr.left, sy, rr.right, sy + d(0.8f), p); sy += d(3f) }
        c.restore()
        p.style = Paint.Style.STROKE; p.strokeWidth = d(1.2f); p.color = alpha(blue, 0.9f * on)
        c.drawRoundRect(rr, d(4f), d(4f), p)
        if (t in 1f..2.4f) {                                                               // a tiny heart floats up
            val f = (t - 1f) / 1.4f
            p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.textSize = d(10f); p.color = alpha(Pal.red, (1f - f) * on)
            c.drawText("♥", rr.centerX() + d(6f), rr.top - f * d(12f), p)
        }
        arm(c, cx, cy, r, -1f, 0.35f)                                                      // his hand holds the projector
    }

    private fun cream() = if (Pal.dark) 0xFFF2EEE6.toInt() else 0xFFFFFBF3.toInt()
}
