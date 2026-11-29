package com.music.spotui.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.music.spotui.ui.dots.drawPauseGlyph
import com.music.spotui.ui.dots.drawPlayGlyph
import com.music.spotui.ui.screens.PlayerScreen
import kotlinx.coroutines.flow.drop
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The full player, shown over the pages instead of being one of them, like the official
 * app: pulled down, it uncovers the page it was opened from, with the mini player and the
 * tabs already in place, and closing it leaves them there.
 *
 * Opening and closing is one morph (the design's "Swipe player down" prototype): the player
 * shrinks into the mini player's card and takes its colour, its content fades and sinks a little,
 * the cover and the play button fly to their places in the mini player, and the page behind comes
 * forward from a little smaller and dimmed. One value drives it all ([progress], 0 the mini
 * player, 1 the full one), and a finger moves it, on the player or on the mini player.
 */
object PlayerSheet {
    val open = mutableStateOf(false)

    fun show() { open.value = true; settleRequest++ }
    fun close() { open.value = false; settleRequest++ }

    /** 0: the mini player, 1: the full player. Where the morph is, the finger's pull aside ([drag]). */
    internal val progress = Animatable(0f)

    /**
     * How far a finger has pulled (px): down on the open player (positive), up on the mini player
     * (negative). Let go, [release] settles the player open or closed from right there.
     */
    var drag by mutableFloatStateOf(0f)
    internal var grabbed by mutableStateOf(false)

    /** Bumped by [show], [close], [grab] and [release]: the overlay settles towards [open] from where it is. */
    internal var settleRequest by mutableIntStateOf(0)

    /** The way from the full player's top to the mini player's (px): a whole pull. */
    internal var travel = 0f

    /** The mini player's top edge in the window (px), where the Immersive player rises from. */
    var miniTop by mutableFloatStateOf(0f)

    // Where the morph's pieces are, read while drawing it (as laid out, untouched by the morph's own moves).
    internal var pageCoords: LayoutCoordinates? = null
    internal var contentCoords: LayoutCoordinates? = null
    internal var miniCard: LayoutCoordinates? = null
    internal var miniCover: LayoutCoordinates? = null
    internal var miniPlay: LayoutCoordinates? = null
    internal var miniText: LayoutCoordinates? = null
    internal var miniNext: LayoutCoordinates? = null
    internal var cover: LayoutCoordinates? = null
    internal var play: LayoutCoordinates? = null

    // What the flying cover and play button look like at both ends (set by the two players).
    var coverUrl by mutableStateOf<String?>(null)
    /** The player's cover is on screen (not under the lyrics): only then do it and the play button fly. */
    var coverShown by mutableStateOf(false)
    var playing by mutableStateOf(false)
    var playerSurface by mutableStateOf(Color(0xFF2A0C06))
    var playerPrimary by mutableStateOf(Color(0xFFFF7A45))
    var playerOnPrimary by mutableStateOf(Color(0xFF3D0A00))
    var miniDeep by mutableStateOf(Color(0xFF1D0B33))
    var miniSoft by mutableStateOf(Color(0xFFCDB4FF))
    var miniOnSoft by mutableStateOf(Color(0xFF22005D))
    var miniOnDeep by mutableStateOf(Color(0xFFF7EEFF))
    var miniTitle by mutableStateOf("")
    var miniArtist by mutableStateOf("")

    /**
     * The queue page was opened from the player: leaving it (its close arrow, back) brings the
     * player back instead of the page under it. Opening the queue is a navigation, which closes
     * the player like any other.
     */
    var reopenAfterQueue = false

    /** Opens the queue page from the player. */
    fun openQueue(navController: NavController) {
        reopenAfterQueue = true
        navController.navigate(Routes.Queue.route)
    }

    /** Where the player is drawn (0 the mini player, 1 open): the finger's pull on top of [progress], springy past the ends. */
    fun shownProgress(): Float {
        val p = progress.value
        val d = drag
        if (d == 0f || travel < 1f) return p
        val raw = p - d / travel
        return when {
            raw > 1f -> 1f + (raw - 1f) * RUBBER
            raw < 0f -> raw * RUBBER
            else -> raw
        }
    }

    /** The player is over the pages, open or on its way. */
    val shown: Boolean get() = open.value || progress.value > 0f || drag != 0f

    /** On its way between the two (the cover and the play button fly): not open and at rest. */
    val moving: Boolean get() = shown && (drag != 0f || progress.isRunning || shownProgress() < 0.999f)

    /** How much of the mini player shows: it comes in where the player lands on it. */
    fun miniAlpha(): Float = if (!shown) 1f else (((1f - shownProgress()) - MINI_FROM) / (1f - MINI_FROM)).coerceIn(0f, 1f)

    /** A finger takes the player: it stops where it is, wherever it was going. */
    internal fun grab() {
        grabbed = true
        settleRequest++
    }

    /**
     * Let go with [velocityY] px/s (down positive): flicked, it goes the way of the flick; else
     * open past 60 % of the way (pulled from the player) or 25 % (from the mini player).
     */
    internal fun release(velocityY: Float, density: Float) {
        grabbed = false
        if (drag != 0f) {
            val v = velocityY / density
            val p = shownProgress()
            open.value = when {
                v > FLING_DP_S -> false
                v < -FLING_DP_S -> true
                !open.value -> p > 0.25f
                else -> p > 0.6f
            }
        }
        settleRequest++
    }
}

/** Kept for the player pages that read it: the morph fades their content itself now. */
val LocalPlayerReveal = androidx.compose.runtime.staticCompositionLocalOf<() -> Float> { { 1f } }

/** A flick faster than this (dp/s) decides the way (the prototype's 0.45 px/ms). */
private const val FLING_DP_S = 450f
/** Pulled past either end, the player follows the finger this much. */
private const val RUBBER = 0.25f
/**
 * The real mini player takes over on the last part of the way, where the card is all but on it
 * (the card fades out over it); before that the card carries the mini player's words itself.
 */
private const val MINI_FROM = 0.9f
/** The mini player's words come into the card from here on the way. */
private const val WORDS_FROM = 0.62f
/** The page behind, the player open: this much smaller, a little lower, and dimmed. */
private const val BEHIND_SCALE = 0.92f
private const val BEHIND_DIM = 0.55f
private val Dim = Color(0xFF120A1E)

/** The prototype's ease: out, with a slight overshoot (a back ease, c = 1.15). */
private val BackOut = Easing { k ->
    val c = 1.15f
    val t = k - 1f
    1f + (c + 1f) * t * t * t + c * t * t
}

/** The prototype's timing: the shorter the way left, the quicker. */
private fun settleMs(distance: Float) = (280 + 260 * distance.coerceIn(0f, 1f)).toInt()

private fun lerpRect(a: Rect, b: Rect, t: Float) = Rect(
    a.left + (b.left - a.left) * t, a.top + (b.top - a.top) * t,
    a.right + (b.right - a.right) * t, a.bottom + (b.bottom - a.bottom) * t,
)

private fun rectIn(root: LayoutCoordinates?, c: LayoutCoordinates?): Rect? =
    if (root != null && c != null && root.isAttached && c.isAttached) root.localBoundingBoxOf(c, clipBounds = false) else null

/** A rounded rectangle anywhere in the layer: the player's card on its way to the mini player's. */
private data class CardShape(val rect: Rect, val corner: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(rect, CornerRadius(corner)))
}

/** The player's card at [q] of the way to the mini player (0 open, 1 closed), in the overlay's space. */
private fun Density.cardRect(w: Float, h: Float, q: Float): Rect = lerpRect(Rect(0f, 0f, w, h), miniPlace(w, h).card, q)

/** The mini player's card, cover and play button in the overlay's space, or where they would be. */
private class MiniPlace(val card: Rect, val cover: Rect, val play: Rect)

private fun Density.miniPlace(w: Float, h: Float): MiniPlace {
    val root = PlayerSheet.pageCoords
    val card = rectIn(root, PlayerSheet.miniCard)
        ?: Rect(10.dp.toPx(), h - 170.dp.toPx(), w - 10.dp.toPx(), h - 80.dp.toPx())
    val s = 56.dp.toPx()
    val pad = 10.dp.toPx()
    val cover = rectIn(root, PlayerSheet.miniCover) ?: Rect(card.left + pad, card.top + pad, card.left + pad + s, card.top + pad + s)
    val play = rectIn(root, PlayerSheet.miniPlay)
        ?: Rect(card.right - pad - 44.dp.toPx() - s, card.top + pad, card.right - pad - 44.dp.toPx(), card.top + pad + s)
    return MiniPlace(card, cover, play)
}

/**
 * Pulling the player down to close it: the player follows the finger ([PlayerSheet.drag]) and,
 * let go, settles closed or open from where it is ([PlayerSheet.release]).
 */
fun Modifier.pullDownToClosePlayer(enabled: Boolean): Modifier = composed {
    if (!enabled) return@composed Modifier
    Modifier.pointerInput(Unit) {
        val tracker = VelocityTracker()
        detectVerticalDragGestures(
            onDragStart = { tracker.resetTracking(); PlayerSheet.grab() },
            onDragEnd = { PlayerSheet.release(tracker.calculateVelocity().y, density) },
            onDragCancel = { PlayerSheet.release(0f, density) },
        ) { change, dy ->
            tracker.addPointerInputChange(change)
            change.consume()
            PlayerSheet.drag += dy
        }
    }
}

/** Pulling the mini player up opens the player under the finger. */
fun Modifier.pullUpToOpenPlayer(): Modifier = pointerInput(Unit) {
    val tracker = VelocityTracker()
    detectVerticalDragGestures(
        onDragStart = { tracker.resetTracking(); PlayerSheet.grab() },
        onDragEnd = { PlayerSheet.release(tracker.calculateVelocity().y, density) },
        onDragCancel = { PlayerSheet.release(0f, density) },
    ) { change, dy ->
        tracker.addPointerInputChange(change)
        change.consume()
        // Up only: down from the mini player has nowhere to go.
        PlayerSheet.drag = (PlayerSheet.drag + dy).coerceAtMost(0f)
    }
}

/**
 * The pages under the player: a little smaller, lower and dimmed while it is open, coming
 * forward as it goes into the mini player. Also where the mini player is measured, unscaled.
 */
fun Modifier.behindPlayer(enabled: Boolean): Modifier = composed {
    if (!enabled) return@composed Modifier
    val corner = with(LocalDensity.current) { 28.dp.toPx() }
    val shift = with(LocalDensity.current) { 18.dp.toPx() }
    Modifier.graphicsLayer {
        if (!PlayerSheet.shown) return@graphicsLayer
        val c = (1f - PlayerSheet.shownProgress()).coerceIn(0f, 1f)
        val s = BEHIND_SCALE + (1f - BEHIND_SCALE) * c
        scaleX = s; scaleY = s
        transformOrigin = TransformOrigin(0.5f, 0f)
        translationY = shift * (1f - c)
        val r = corner * (1f - c)
        if (r > 0.5f) { shape = RoundedCornerShape(r); clip = true }
    }.onGloballyPositioned { PlayerSheet.pageCoords = it }
        .drawWithContent {
            drawContent()
            if (PlayerSheet.shown) {
                val a = PlayerSheet.shownProgress().coerceIn(0f, 1f) * BEHIND_DIM
                if (a > 0.002f) drawRect(Dim, alpha = a)
            }
        }
}

@Composable
fun PlayerOverlay(navController: NavController) {
    // Any navigation from the player (album, artist, playlist…) lands on that page.
    // Back from the queue opened in the player: the player again.
    LaunchedEffect(navController) {
        navController.currentBackStackEntryFlow.drop(1).collect { entry ->
            val route = entry.destination.route
            if (route == Routes.Queue.route) PlayerSheet.close()
            else if (PlayerSheet.reopenAfterQueue) { PlayerSheet.reopenAfterQueue = false; PlayerSheet.show() }
            else PlayerSheet.close()
        }
    }
    val settled = remember { mutableStateOf(false) }
    // "Remove animations": the player is there, or gone, at once.
    val reduce = com.music.spotui.ui.look.rememberReduceMotion()
    val progress = PlayerSheet.progress
    LaunchedEffect(PlayerSheet.settleRequest) {
        settled.value = false
        // Held by a finger: it moves the player until it lets go (the last settle stops where it was).
        if (PlayerSheet.grabbed) { progress.stop(); return@LaunchedEffect }
        val target = if (PlayerSheet.open.value) 1f else 0f
        // The pull becomes the place the player settles from.
        if (PlayerSheet.drag != 0f) { progress.snapTo(PlayerSheet.shownProgress()); PlayerSheet.drag = 0f }
        // Opened from nothing: two frames for the player's first composition and layout before the clock runs.
        if (target == 1f && progress.value == 0f) { withFrameNanos { }; withFrameNanos { } }
        if (reduce) progress.snapTo(target)
        else progress.animateTo(target, tween(settleMs(abs(target - progress.value)), easing = BackOut))
        settled.value = target == 1f
    }
    val shown by remember { derivedStateOf { PlayerSheet.shown } }
    if (!shown) return
    val moving by remember { derivedStateOf { PlayerSheet.moving } }
    BackHandler(enabled = PlayerSheet.open.value) { PlayerSheet.close() }
    val density = LocalDensity.current
    val sink = with(density) { 80.dp.toPx() }
    val miniCorner = with(density) { 28.dp.toPx() }
    Box(Modifier.fillMaxSize()) {
        // The player's card: the whole screen open, the mini player's card closed, in between on the way.
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val q = 1f - PlayerSheet.shownProgress()
                val mini = density.miniPlace(size.width, size.height)
                PlayerSheet.travel = mini.card.top
                if (q > 0.001f) {
                    shape = CardShape(density.cardRect(size.width, size.height, q), miniCorner * (q * 6f).coerceIn(0f, 1f))
                    clip = true
                }
                alpha = 1f - PlayerSheet.miniAlpha()
            }.drawBehind {
                val q = 1f - PlayerSheet.shownProgress()
                drawRect(lerp(PlayerSheet.playerSurface, PlayerSheet.miniDeep, ((q - 0.3f) / 0.6f).coerceIn(0f, 1f)))
            },
        ) {
            // The content fades out over the first part of the way and sinks a little.
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    val q = 1f - PlayerSheet.shownProgress()
                    alpha = (1f - q * 2.4f).coerceIn(0f, 1f)
                    translationY = q * sink
                }.onGloballyPositioned { PlayerSheet.contentCoords = it },
            ) {
                CompositionLocalProvider(LocalPageSettled provides settled) {
                    // A podcast episode gets the podcast player (±15 s, speed, sleep timer, no shuffle);
                    // everything else keeps the music player.
                    // The player's bare texts use the body style as it is (no app-wide letter spacing).
                    androidx.compose.material3.ProvideTextStyle(com.music.spotui.ui.theme.Typography.bodyLarge) {
                        if (com.music.spotui.di.SongPlayer.isEpisode) {
                            com.music.spotui.ui.screens.PodcastPlayerScreen(navController)
                        } else {
                            PlayerScreen(navController)
                        }
                    }
                }
            }
            // The mini player's words, riding in the card as it lands (and leaving it as it rises).
            if (moving) MiniWordsInCard()
        }
        if (moving && PlayerSheet.coverShown) {
            FlyingCover()
            FlyingPlayButton()
        }
    }
}

/** Where a piece of the mini player is, carried along with the card on its way (overlay space). */
private fun Density.riding(w: Float, h: Float, piece: LayoutCoordinates?): Rect? {
    val at = rectIn(PlayerSheet.pageCoords, piece) ?: return null
    val mini = miniPlace(w, h).card
    val card = cardRect(w, h, 1f - PlayerSheet.shownProgress())
    return at.translate(card.left - mini.left, card.top - mini.top)
}

/** The mini player's title, artist and next button, in the card from [WORDS_FROM] of the way. */
@Composable
private fun MiniWordsInCard() {
    val density = LocalDensity.current
    val words: GraphicsLayerScope.(Float) -> Unit = { q -> alpha = ((q - WORDS_FROM) / (MINI_FROM - WORDS_FROM)).coerceIn(0f, 1f) }
    Box(Modifier.fillMaxSize().flyTo(at = { w, h -> density.riding(w, h, PlayerSheet.miniText) }, layer = words)) {
        androidx.compose.foundation.layout.Column {
            androidx.compose.material3.Text(
                PlayerSheet.miniTitle, color = PlayerSheet.miniOnDeep, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
            )
            androidx.compose.material3.Text(
                PlayerSheet.miniArtist, color = PlayerSheet.miniOnDeep.copy(alpha = 0.75f), maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp),
                lineHeight = androidx.compose.ui.unit.TextUnit(17f, androidx.compose.ui.unit.TextUnitType.Sp),
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            )
        }
    }
    Box(Modifier.fillMaxSize().flyTo(at = { w, h -> density.riding(w, h, PlayerSheet.miniNext) }, layer = words)) {
        androidx.compose.material3.Icon(com.music.spotui.ui.dots.DesignIcons.Next, null, tint = PlayerSheet.miniOnDeep, modifier = Modifier.fillMaxSize())
    }
}

/** The cover's and the play button's ring in the player's colour, going with the card's. */
private fun ringColor(q: Float) = lerp(PlayerSheet.playerSurface, PlayerSheet.miniDeep, ((q - 0.3f) / 0.6f).coerceIn(0f, 1f))

/** Lays its content out at the rect [at] gives (overlay space), [layer] on top; nothing drawn without a rect. */
private fun Modifier.flyTo(at: (Float, Float) -> Rect?, layer: GraphicsLayerScope.(Float) -> Unit): Modifier =
    layout { measurable, constraints ->
        val r = at(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val placeable = measurable.measure(
            Constraints.fixed((r?.width ?: 1f).roundToInt().coerceAtLeast(1), (r?.height ?: 1f).roundToInt().coerceAtLeast(1)),
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.placeWithLayer((r?.left ?: 0f).roundToInt(), (r?.top ?: 0f).roundToInt()) {
                if (r == null) alpha = 0f else layer(1f - PlayerSheet.shownProgress())
            }
        }
    }

/** The player's tilted cover on its way into the mini player's round one (and back). */
@Composable
private fun FlyingCover() {
    val density = LocalDensity.current
    val ring = with(density) { 7.dp.toPx() }
    val inset = with(density) { 3.dp.toPx() }
    Box(
        Modifier.fillMaxSize().flyTo(
            at = { w, h ->
                rectIn(PlayerSheet.contentCoords, PlayerSheet.cover)?.let { from ->
                    lerpRect(from, density.miniPlace(w, h).cover, 1f - PlayerSheet.shownProgress())
                }
            },
        ) { q ->
            rotationZ = -14f * (1f - q)
            alpha = 1f - PlayerSheet.miniAlpha()
        },
    ) {
        Box(
            Modifier.fillMaxSize().layout { m, c ->
                val i = (inset * (1f - (1f - PlayerSheet.shownProgress()).coerceIn(0f, 1f))).roundToInt()
                val p = m.measure(Constraints.fixed((c.maxWidth - 2 * i).coerceAtLeast(1), (c.maxHeight - 2 * i).coerceAtLeast(1)))
                layout(c.maxWidth, c.maxHeight) { p.place(i, i) }
            },
        ) {
            com.music.spotui.ui.dots.HalftoneCover(
                PlayerSheet.coverUrl, Modifier.fillMaxSize(), RoundedCornerShape(50),
                cells = 26f, animate = true, placeholder = PlayerSheet.playerSurface,
            )
        }
        // The ring that cuts the cover out of the page, thinning to nothing in the mini player.
        Box(Modifier.fillMaxSize().drawBehind {
            val q = 1f - PlayerSheet.shownProgress()
            val w = ring * (1f - q).coerceIn(0f, 1f)
            if (w > 0.3f) {
                val r = minOf(size.width, size.height) / 2f
                drawRoundRect(ringColor(q), Offset(w / 2, w / 2), Size(size.width - w, size.height - w),
                    CornerRadius((r - w / 2).coerceAtLeast(0f)), style = Stroke(w))
            }
        })
    }
}

/** The player's play button on its way into the mini player's (and back). */
@Composable
private fun FlyingPlayButton() {
    val density = LocalDensity.current
    val ringPx = with(density) { 7.dp.toPx() }
    val iconBig = with(density) { 42.dp.toPx() }
    val iconSmall = with(density) { 26.dp.toPx() }
    Box(
        Modifier.fillMaxSize().flyTo(
            at = { w, h ->
                rectIn(PlayerSheet.contentCoords, PlayerSheet.play)?.let { from ->
                    lerpRect(from, density.miniPlace(w, h).play, 1f - PlayerSheet.shownProgress())
                }
            },
        ) { alpha = 1f - PlayerSheet.miniAlpha() }
            .drawBehind {
                val q = 1f - PlayerSheet.shownProgress()
                val c = q.coerceIn(0f, 1f)
                val playing = PlayerSheet.playing
                // Each button's corners as it has them: round while playing, a softer square paused
                // (the player's 58 or 36 dp on 116, the mini player's 18 or 28 on 56).
                val big = (if (playing) 58f else 36f) / 116f
                val small = (if (playing) 18f else 28f) / 56f
                val radius = size.width * (big + (small - big) * c)
                drawRoundRect(lerp(PlayerSheet.playerPrimary, PlayerSheet.miniSoft, c), cornerRadius = CornerRadius(radius))
                val ring = ringPx * (1f - c)
                if (ring > 0.3f) drawRoundRect(ringColor(q), Offset(ring / 2, ring / 2), Size(size.width - ring, size.height - ring),
                    CornerRadius((radius - ring / 2).coerceAtLeast(0f)), style = Stroke(ring))
                val icon = (iconBig + (iconSmall - iconBig) * c).coerceAtMost(size.minDimension)
                val dx = (size.width - icon) / 2; val dy = (size.height - icon) / 2
                val glyph = lerp(PlayerSheet.playerOnPrimary, PlayerSheet.miniOnSoft, c)
                inset(dx, dy, dx, dy) { if (playing) drawPauseGlyph(glyph) else drawPlayGlyph(glyph) }
            },
    )
}
