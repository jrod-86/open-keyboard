// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.content.edit
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.createPrefKeyForBooleanSettings
import helium314.keyboard.latin.settings.findIndexOfDefaultSetting
import helium314.keyboard.latin.utils.FoldableUtils
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SettingsDestination
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Gboard-style menu opened by the grid button at the top left: a grid of rounded buttons
 * (Theme, Resize, One-handed, ...) shown over the keys, and the drag-to-resize mode.
 */
object KeyboardMenu {
    const val OVERLAY_TAG = "open_keyboard_menu_overlay"
    private var menuView: View? = null
    private var resizeView: View? = null

    val isShowing get() = menuView?.parent != null || resizeView?.parent != null

    fun toggle(context: Context, onCode: (Int) -> Unit) {
        if (isShowing) hide() else showMenu(context, onCode)
    }

    fun hide() {
        val wasResizing = resizeView?.parent != null
        listOf(menuView, resizeView).forEach { v -> (v?.parent as? ViewGroup)?.removeView(v) }
        if (wasResizing) KeyboardSwitcher.getInstance().wrapperView?.rootView?.requestLayout()
        menuView = null
        resizeView = null
        keepToolbar = true
        onHidden?.invoke()
    }

    /** True after a panel closes until the next key press, so late word predictions don't replace the buttons. */
    var keepToolbar = false

    /** Lets the top bar tidy itself when a panel closes, so it is never left empty. */
    var onHidden: (() -> Unit)? = null

    /** Shows another full-keyboard panel (stickers, GIFs) in the menu's place. */
    fun showOverlay(view: View) {
        val wrapper = KeyboardSwitcher.getInstance().wrapperView ?: return
        hide()
        view.tag = OVERLAY_TAG
        view.clearSystemButtons()
        wrapper.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        menuView = view
    }

    val currentOverlay: View? get() = menuView?.takeIf { it.parent != null }

    private fun dp(ctx: Context, v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    private class Item(val label: String, val icon: () -> android.graphics.drawable.Drawable?, val key: ToolbarKey? = null, val plugin: String? = null, val tint: Boolean = true, idOverride: String? = null, val bigIcon: Boolean = false, val action: () -> Unit) {
        /** Stays the same when the label changes (e.g. "Voice → Khmer"), so the saved order holds. */
        val id: String = idOverride ?: englishOf[label] ?: label
    }

    // ---- moving buttons between the menu and the top bar ----

    /** Tells the top bar to rebuild its buttons after one was dragged. */
    var onBarChanged: (() -> Unit)? = null
    private var lastOnCode: ((Int) -> Unit)? = null
    private const val MAX_ON_BAR = 6 // not counting the menu button; the mic counts like any other

    fun startDrag(view: View, from: String, key: ToolbarKey) {
        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        val state = "$from:${key.name}"
        view.startDragAndDrop(android.content.ClipData.newPlainText("open-keyboard-button", state), LiftedShadow(view), state, 0)
    }

    /** Buttons that can't go on the top bar (Translate, app actions…) can still be moved around the menu. */
    private fun startItemDrag(view: View, id: String) {
        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        val state = "item:$id"
        view.startDragAndDrop(android.content.ClipData.newPlainText("open-keyboard-button", state), LiftedShadow(view), state, 0)
    }

    // ---- holding a tile still: "Add to home screen" (test 230) ----
    private var holdCheck: Runnable? = null
    private var holdMoved = false
    private var holdX = 0f
    private var holdY = 0f

    private fun watchHold(tile: View, id: String, label: String, icon: () -> android.graphics.drawable.Drawable?) {
        holdCheck?.let { tile.removeCallbacks(it) }
        holdMoved = false
        val r = Runnable {
            holdCheck = null
            if (holdMoved) return@Runnable
            tile.cancelDragAndDrop()
            showHoldOption(tile, id, label, icon)
        }
        holdCheck = r
        tile.postDelayed(r, 900) // after the 0.5 s long press: about a second and a half in all
    }

    private fun trackHold(event: android.view.DragEvent) {
        when (event.action) {
            android.view.DragEvent.ACTION_DRAG_STARTED -> { holdX = event.x; holdY = event.y }
            android.view.DragEvent.ACTION_DRAG_LOCATION ->
                if (Math.hypot((event.x - holdX).toDouble(), (event.y - holdY).toDouble()) > 40) holdMoved = true
            android.view.DragEvent.ACTION_DRAG_EXITED, android.view.DragEvent.ACTION_DROP -> holdMoved = true
        }
    }

    private fun showHoldOption(tile: View, id: String, label: String, icon: () -> android.graphics.drawable.Drawable?) {
        val ctx = tile.context
        tile.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        val colors = Settings.getValues().mColors
        val text = TextView(ctx).apply {
            this.text = "📌  Add to home screen"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(colors.get(ColorType.KEY_TEXT))
            val p = dp(ctx, 14f).toInt()
            setPadding(p, dp(ctx, 10f).toInt(), p, dp(ctx, 10f).toInt())
            background = GradientDrawable().apply {
                cornerRadius = dp(ctx, 18f)
                setColor(ColorUtils.setAlphaComponent(colors.get(ColorType.MAIN_BACKGROUND), 255))
                setStroke(dp(ctx, 1f).toInt(), ColorUtils.setAlphaComponent(colors.get(ColorType.KEY_TEXT), 90))
            }
            elevation = dp(ctx, 6f)
        }
        val popup = android.widget.PopupWindow(text, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false)
        // not focusable: the keyboard must never take focus away from the app's text box
        popup.isOutsideTouchable = true
        text.setOnClickListener {
            popup.dismiss()
            hide()
            HomeShortcuts.pin(ctx, id, label, icon())
        }
        runCatching { popup.showAsDropDown(tile, 0, -tile.height - dp(ctx, 48f).toInt()) }
    }

    private fun draggedItem(event: android.view.DragEvent): String? =
        (event.localState as? String)?.takeIf { it.startsWith("item:") || it.startsWith("baritem:") }?.substringAfter(":")

    private fun draggedFromBar(event: android.view.DragEvent) = (event.localState as? String)?.startsWith("baritem:") == true

    private fun dragged(event: android.view.DragEvent): Pair<String, ToolbarKey>? {
        val state = event.localState as? String ?: return null
        if (state.startsWith("item:") || state.startsWith("baritem:")) return null
        val key = runCatching { ToolbarKey.valueOf(state.substringAfter(':')) }.getOrNull() ?: return null
        return state.substringBefore(':') to key
    }

    private const val PREF_MENU_ORDER = "open_keyboard_menu_order"
    /** Translated tile name -> English name (the tile's id). */
    private val englishOf = HashMap<String, String>()
    private var currentGrid: TilePager? = null
    /** The page the menu was on, so it reopens there after moving a tile. */
    private var lastPage = 0
    private const val COLUMNS = 4
    private const val ANIM_MS = 220L
    private const val JIGGLE = false

    private fun anim(v: View, tx: Float, ty: Float = 0f) {
        v.animate().translationX(tx).translationY(ty).setDuration(ANIM_MS).start()
    }

    /** Android-style "move mode": every button wobbles gently while one is being dragged. */
    private val jiggles = java.util.WeakHashMap<View, android.animation.Animator>()

    private fun startJiggle(group: ViewGroup?) {
        // Samsung's home screen doesn't wobble; tiles just slide out of the way
        if (!JIGGLE || group == null) return
        for (i in 0 until group.childCount) {
            val v = group.getChildAt(i)
            if (jiggles[v]?.isRunning == true) continue
            val a = android.animation.ObjectAnimator.ofFloat(v, View.ROTATION, -2.2f, 2.2f).apply {
                duration = 110L + (i % 3) * 15L
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
                startDelay = (i * 37L) % 120L
            }
            a.start()
            jiggles[v] = a
        }
    }

    private fun stopJiggle(group: ViewGroup?) {
        group ?: return
        for (i in 0 until group.childCount) {
            val v = group.getChildAt(i)
            jiggles.remove(v)?.cancel()
            v.rotation = 0f
        }
    }

    private fun resetAll(group: ViewGroup?) {
        group ?: return
        for (i in 0 until group.childCount) group.getChildAt(i).apply { animate().cancel(); translationX = 0f; translationY = 0f; alpha = 1f }
    }

    /** The tile you're holding, drawn a little bigger and fully solid, like picking up an app icon. */
    private class LiftedShadow(v: View) : View.DragShadowBuilder(v) {
        private val scale = 1.12f
        override fun onProvideShadowMetrics(size: android.graphics.Point, touch: android.graphics.Point) {
            val w = (view.width * scale).toInt(); val h = (view.height * scale).toInt()
            size.set(w, h); touch.set(w / 2, h / 2)
        }
        override fun onDrawShadow(canvas: android.graphics.Canvas) {
            canvas.scale(scale, scale)
            val r = view.rotation; view.rotation = 0f
            view.draw(canvas)
            view.rotation = r
        }
    }

    // ---- the top bar ----

    /** Menu buttons without a built-in bar key (My info, Translate, app tiles…) that were put on the bar: (position, id). */
    private const val PREF_BAR_ITEMS = "open_keyboard_bar_items"

    private fun barItems(prefs: android.content.SharedPreferences): List<Pair<Int, String>> =
        prefs.getString(PREF_BAR_ITEMS, "")!!.split("\n").filter { it.contains(':') }
            .mapNotNull { e -> e.substringBefore(':').toIntOrNull()?.let { it to e.substringAfter(':') } }.sortedBy { it.first }

    private fun setBarItems(prefs: android.content.SharedPreferences, items: List<Pair<Int, String>>) =
        prefs.edit { putString(PREF_BAR_ITEMS, items.joinToString("\n") { "${it.first}:${it.second}" }) }

    /** Buttons for the bar items, for the top bar to place at their positions: (position, id, icon, tint, action). */
    class BarButton(val position: Int, val id: String, val icon: android.graphics.drawable.Drawable?, val tint: Boolean, val action: () -> Unit)

    fun barButtons(context: Context): List<BarButton> {
        val saved = barItems(context.prefs())
        if (saved.isEmpty()) return emptyList()
        val items = buildItems(context, lastOnCode ?: {}).associateBy { it.id }
        return saved.mapNotNull { (pos, id) -> items[id]?.let { BarButton(pos, id, it.icon(), it.tint, it.action) } }
    }

    /** Whatever is on the bar now, left to right: a ToolbarKey or "item:<id>". */
    private fun barTokens(toolbar: ViewGroup): List<Any> = (0 until toolbar.childCount).mapNotNull { toolbar.getChildAt(it).tag }

    /** Saves the bar from a list of ToolbarKeys and "item:<id>" strings, keeping the mic as it was. */
    private fun saveBar(prefs: android.content.SharedPreferences, tokens: List<Any>) {
        helium314.keyboard.latin.utils.setBarKeys(prefs, tokens.filterIsInstance<ToolbarKey>())
        setBarItems(prefs, tokens.mapIndexedNotNull { i, t -> (t as? String)?.removePrefix("item:")?.let { i to it } })
    }

    /** Hold a bar button that came from the menu to move it (only while the menu is open). */
    fun startBarItemDrag(view: View, id: String) {
        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        val state = "baritem:$id"
        view.startDragAndDrop(android.content.ClipData.newPlainText("open-keyboard-button", state), LiftedShadow(view), state, 0)
    }

    /** Where along the bar a drop at [x] (in the strip) would go, among the bar buttons other than [key]. */
    private fun barIndex(strip: View, toolbar: ViewGroup, x: Float, key: Any): Int {
        val loc = IntArray(2); strip.getLocationInWindow(loc)
        val wx = x + loc[0]
        var index = 0
        // over the fixed right-hand button: the dropped one becomes the new right-hand button
        val tl = IntArray(2); toolbar.getLocationInWindow(tl)
        val shown = (0 until toolbar.childCount).map { toolbar.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
        val rightEdge = shown.lastOrNull()?.let { val l = IntArray(2); it.getLocationInWindow(l); l[0] + it.width } ?: (tl[0] + toolbar.width)
        if (fixedRight(toolbar) != null && wx > rightEdge) return barTokens(toolbar).count { it != key }
        for (i in 0 until toolbar.childCount) {
            val c = toolbar.getChildAt(i)
            if (c.tag == key || c.visibility != View.VISIBLE) continue
            val l = IntArray(2); c.getLocationInWindow(l)
            if (wx > l[0] + c.width / 2) index++
        }
        return index
    }

    /** The right-hand button kept fixed at the far right (hidden in the bar itself), if any. */
    private fun fixedRight(toolbar: ViewGroup): Any? =
        (if (toolbar.childCount > 0) toolbar.getChildAt(toolbar.childCount - 1) else null)?.takeIf { it.visibility == View.GONE }?.tag

    /** Slides the bar buttons apart to show where the dragged one would land. */
    private fun previewBar(toolbar: ViewGroup, key: Any, index: Int) {
        val all = (0 until toolbar.childCount).map { toolbar.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
        val others = all.filter { it.tag != key }.toMutableList()
        val total = toolbar.width.toFloat().takeIf { it > 0 } ?: return
        val oldSlots = all.size
        // a full bar: the last other button will go back to the menu, so show it fading out
        val pushedOut = if (others.size + 1 > MAX_ON_BAR) others.lastOrNull() else null
        pushedOut?.let { others.remove(it); it.animate().alpha(0.15f).setDuration(ANIM_MS).start() }
        all.filter { it !== pushedOut && it.tag != key }.forEach { if (it.alpha < 1f) it.animate().alpha(1f).setDuration(ANIM_MS).start() }
        val newSlots = others.size + 1
        val slotW = total / newSlots
        others.forEachIndexed { j, v ->
            val current = all.indexOf(v)
            val slot = if (j < index) j else j + 1
            val tx = (slot + 0.5f) * slotW - (current + 0.5f) * total / oldSlots
            anim(v, tx)
        }
        all.firstOrNull { it.tag == key }?.alpha = 0f
        // dashed outline where it will land, sized to the new spacing
        val d = toolbar.resources.displayMetrics.density
        if (index >= newSlots) { toolbar.overlay.clear(); return } // going to the fixed right-hand spot
        val slot = index.coerceIn(0, newSlots - 1)
        val box = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 14f * d
            setStroke((2 * d).toInt(), ColorUtils.setAlphaComponent(Settings.getValues().mColors.get(ColorType.KEY_TEXT), 150), 6f * d, 5f * d)
            val w = minOf(slotW - 6 * d, toolbar.height * 1.2f)
            val cx = (slot + 0.5f) * slotW
            setBounds((cx - w / 2).toInt(), (3 * d).toInt(), (cx + w / 2).toInt(), (toolbar.height - 3 * d).toInt())
        }
        toolbar.overlay.clear()
        toolbar.overlay.add(box)
    }

    /** A button dragged off the bar: the others spread out to fill its space, like the home screen dock. */
    private fun closeBarGap(toolbar: ViewGroup, key: Any) {
        val all = (0 until toolbar.childCount).map { toolbar.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
        val others = all.filter { it.tag != key }
        val total = toolbar.width.toFloat().takeIf { it > 0 } ?: return
        if (others.isEmpty()) return
        others.forEachIndexed { j, v ->
            val tx = (j + 0.5f) * total / others.size - (all.indexOf(v) + 0.5f) * total / all.size
            anim(v, tx)
        }
        all.firstOrNull { it.tag == key }?.alpha = 0f
    }

    /** Like the grid: the bar only makes room once you rest on a spot for a moment. */
    private var barPendingIndex = -1
    private var barPending: Runnable? = null
    private fun previewBarAfterPause(toolbar: ViewGroup, key: Any, index: Int) {
        if (index == barPendingIndex) return
        barPendingIndex = index
        barPending?.let { toolbar.removeCallbacks(it) }
        barPending = Runnable { barPending = null; previewBar(toolbar, key, index) }.also { toolbar.postDelayed(it, 150) }
    }
    private fun clearBarPreview(toolbar: ViewGroup) {
        barPending?.let { toolbar.removeCallbacks(it) }
        barPending = null; barPendingIndex = -1
        toolbar.overlay.clear()
    }

    /** Drops on the top bar: add a menu button to the bar, or move a bar button along it. */
    fun onBarDrag(strip: View, event: android.view.DragEvent, toolbar: ViewGroup): Boolean {
        val itemId = draggedItem(event)
        val from: String
        val token: Any
        if (itemId != null) { from = if (draggedFromBar(event)) "bar" else "menu"; token = "item:$itemId" }
        else { val d = dragged(event) ?: return false; from = d.first; token = d.second }
        fun self() = (0 until toolbar.childCount).map { toolbar.getChildAt(it) }.firstOrNull { it.tag == token }
        when (event.action) {
            android.view.DragEvent.ACTION_DRAG_STARTED -> {
                startJiggle(toolbar)
                if (from == "bar") self()?.alpha = 0.25f
            }
            android.view.DragEvent.ACTION_DRAG_LOCATION -> previewBarAfterPause(toolbar, token, barIndex(strip, toolbar, event.x, token))
            android.view.DragEvent.ACTION_DRAG_EXITED -> {
                clearBarPreview(toolbar)
                resetAll(toolbar)
                if (from == "bar") closeBarGap(toolbar, token)
            }
            android.view.DragEvent.ACTION_DRAG_ENDED -> { clearBarPreview(toolbar); resetAll(toolbar); stopJiggle(toolbar) }
            android.view.DragEvent.ACTION_DROP -> {
                val index = barIndex(strip, toolbar, event.x, token)
                clearBarPreview(toolbar); resetAll(toolbar); stopJiggle(toolbar)
                val prefs = strip.context.prefs()
                val fixed = fixedRight(toolbar)
                val tokens = barTokens(toolbar).filter { it != token }.toMutableList()
                tokens.add(index.coerceIn(0, tokens.size), token)
                // a full bar pushes its last other button back into the menu (never the fixed right-hand one)
                while (tokens.size > MAX_ON_BAR) {
                    val i = tokens.indexOfLast { it != token && it != fixed }.takeIf { it >= 0 } ?: tokens.indexOfLast { it != token }
                    tokens.removeAt(i)
                }
                saveBar(prefs, tokens)
                onBarChanged?.invoke()
                refreshMenu(strip.context)
            }
        }
        return true
    }

    // ---- the menu grid: pages of tiles you swipe between ----

    /** Which tile spot (counting across all pages) a drop at [x], [y] in the pager would go to. */
    private fun gridIndex(pager: TilePager, x: Float, y: Float, count: Int): Int =
        (pager.page * pager.perPage + pager.slotAt(x, y)).coerceIn(0, count)

    /** Like the home screen: the tiles only make room once you rest on a spot for a moment. */
    private var pendingIndex = -1
    private var pendingPreview: Runnable? = null
    private fun previewAfterPause(pager: TilePager, label: String?, index: Int) {
        if (index == pendingIndex) return
        pendingIndex = index
        pendingPreview?.let { pager.removeCallbacks(it) }
        pendingPreview = Runnable { pendingPreview = null; previewGrid(pager, label, index) }.also { pager.postDelayed(it, 180) }
    }
    private fun cancelPreview(pager: TilePager) {
        pendingPreview?.let { pager.removeCallbacks(it) }
        pendingPreview = null; pendingIndex = -1
        pager.placeholderSlot = -1
    }

    /** Slides the tiles along to open a gap where the dragged one would land. */
    private fun previewGrid(pager: TilePager, label: String?, index: Int) {
        pager.placeholderSlot = index
        val children = (0 until pager.childCount).map { pager.getChildAt(it) }
        val others = children.filter { it.tag != label }
        others.forEachIndexed { j, v ->
            val slot = if (j < index) j else j + 1
            val (nx, ny) = pager.slotPosition(slot)
            anim(v, nx - v.left, ny - v.top)
        }
        children.firstOrNull { it.tag == label }?.alpha = 0f
    }

    /** While dragging, hold a tile at the left or right edge to turn the page. */
    private var edgeFlip: Runnable? = null
    private fun edgeCheck(pager: TilePager, x: Float) {
        val dir = when { x < pager.width * 0.07f -> -1; x > pager.width * 0.93f -> 1; else -> 0 }
        if (dir == 0) { edgeFlip?.let { pager.removeCallbacks(it) }; edgeFlip = null; return }
        if (edgeFlip != null) return
        edgeFlip = Runnable { edgeFlip = null; pager.goTo(pager.page + dir) }.also { pager.postDelayed(it, 550) }
    }

    private fun labelOf(key: ToolbarKey) = menuLabels[key]
    private val menuLabels = mutableMapOf<ToolbarKey, String>()

    /** Drops on the menu: take a button off the bar, or move a menu button to another spot. */
    private fun onMenuDrag(menu: View, event: android.view.DragEvent): Boolean {
        trackHold(event)
        val itemId = draggedItem(event)
        val (from, key) = if (itemId != null) (if (draggedFromBar(event)) "bar" else "menu") to null else (dragged(event) ?: return false)
        val pager = currentGrid ?: return false
        val label = itemId ?: labelOf(key!!)
        val othersCount = (0 until pager.childCount).count { pager.getChildAt(it).tag != label }
        when (event.action) {
            android.view.DragEvent.ACTION_DRAG_STARTED -> {
                // a tile picked up from the grid leaves a gap where it was; one coming from the bar changes nothing yet
                val own = (0 until pager.childCount).indexOfFirst { pager.getChildAt(it).tag == label }
                if (from == "menu" && own >= 0) previewGrid(pager, label, own)
            }
            android.view.DragEvent.ACTION_DRAG_LOCATION -> {
                edgeCheck(pager, event.x)
                previewAfterPause(pager, label, gridIndex(pager, event.x, event.y, othersCount))
            }
            android.view.DragEvent.ACTION_DRAG_EXITED -> {
                cancelPreview(pager)
                edgeFlip?.let { pager.removeCallbacks(it) }; edgeFlip = null
                resetAll(pager)
                if (from == "menu") (0 until pager.childCount).map { pager.getChildAt(it) }.firstOrNull { it.tag == label }?.alpha = 0.25f
            }
            android.view.DragEvent.ACTION_DRAG_ENDED -> { cancelPreview(pager); edgeFlip?.let { pager.removeCallbacks(it) }; edgeFlip = null; resetAll(pager); stopJiggle(pager) }
            android.view.DragEvent.ACTION_DROP -> {
                val index = gridIndex(pager, event.x, event.y, othersCount)
                cancelPreview(pager)
                stopJiggle(pager)
                lastPage = pager.page
                val visible = (0 until pager.childCount).mapNotNull { pager.getChildAt(it).tag as? String }.filter { it != label }.toMutableList()
                if (label != null) visible.add(index.coerceIn(0, visible.size), label)
                val prefs = menu.context.prefs()
                val saved = prefs.getString(PREF_MENU_ORDER, "")!!.split(",").filter { it.isNotEmpty() && it !in visible }
                prefs.edit { putString(PREF_MENU_ORDER, (visible + saved).joinToString(",")) }
                if (from == "bar" && key != null) {
                    helium314.keyboard.latin.utils.setBarKeys(prefs, helium314.keyboard.latin.utils.getBarKeys(prefs) - key)
                    onBarChanged?.invoke()
                }
                if (itemId != null && draggedFromBar(event)) {
                    // positions after it move one to the left
                    val left = barItems(prefs)
                    val pos = left.firstOrNull { it.second == itemId }?.first
                    setBarItems(prefs, left.filter { it.second != itemId }.map { (p, id) -> (if (pos != null && p > pos) p - 1 else p) to id })
                    onBarChanged?.invoke()
                }
                refreshMenu(menu.context)
            }
        }
        return true
    }

    private fun refreshMenu(context: Context) {
        val onCode = lastOnCode ?: return
        if (menuView?.parent != null && menuView?.tag == OVERLAY_TAG && menuView is TilePager) {
            menuView?.post { showMenu(context, onCode) }
        }
    }

    /** Every button the menu can show (and the ones that can sit on the top bar), in default order. */
    private fun buildItems(context: Context, onCode: (Int) -> Unit): List<Item> {
        // tile names follow the phone's language; ids stay English so saved order and bar spots keep working
        fun tr(en: String, res: Int): String = context.getString(res).also { englishOf[it] = en }
        fun toolbarIcon(key: ToolbarKey) = { KeyboardIconsSet.instance.getNewDrawable(key.name, context) }
        fun ownIcon(res: Int) = { ContextCompat.getDrawable(context, res)?.mutate() }

        fun keyItem(label: String, key: ToolbarKey, action: (() -> Unit)? = null) =
            Item(label, toolbarIcon(key), key, action = action ?: { onCode(helium314.keyboard.latin.utils.getCodeForToolbarKey(key)) })
        return listOf(
            Item(tr("Theme", R.string.ok_tile_theme), ownIcon(R.drawable.ic_menu_theme)) { openSettings(context, SettingsDestination.Theme) },
            Item(tr("Resize", R.string.ok_tile_resize), ownIcon(R.drawable.ic_menu_resize)) { showResize(context) },
            keyItem(tr("Stickers", R.string.ok_tile_stickers), ToolbarKey.STICKER) { helium314.keyboard.media.MediaPanel.toggle(context, false) },
            keyItem(tr("GIFs", R.string.ok_tile_gifs), ToolbarKey.GIF) { helium314.keyboard.media.MediaPanel.toggle(context, true) },
            keyItem(tr("Voice typing", R.string.ok_tile_voice_typing), ToolbarKey.VOICE),
            Item(tr("Translate", R.string.ok_tile_translate), plugin = "translate", icon = ownIcon(R.drawable.ic_menu_translate)) { TranslatePanel.show(context) },
            Item(MadladTranslator.voiceTarget(context)?.let { "Voice → " + TranslatePanel.name(it) } ?: tr("Voice translate", R.string.ok_tile_voice_translate), plugin = "translate",
                icon = ownIcon(R.drawable.ic_menu_voice_translate), idOverride = "Voice translate") { TranslatePanel.show(context, forVoice = true) },
            Item(tr("This app", R.string.ok_tile_this_app), ownIcon(R.drawable.ic_menu_this_app)) { AppProfiles.show(context) },
            Item(tr("Language", R.string.ok_tile_language), ownIcon(R.drawable.ic_settings_languages), idOverride = "language") { LanguagePanel.show(context) },
            Item(tr("Fancy text", R.string.ok_tile_fancy_text), ownIcon(R.drawable.ic_menu_fancy_text), plugin = "app_fancy_text", idOverride = "fancy") { FancyText.show(context) },
            Item(tr("Local Image", R.string.ok_tile_image_maker), ownIcon(R.drawable.ic_menu_image_maker), plugin = "app_image", idOverride = "image maker") {
                hide()
                runCatching {
                    context.startActivity(android.content.Intent(context, helium314.keyboard.media.ImageMakerActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
            Item(tr("TTS", R.string.ok_tile_text_to_speech), ownIcon(R.drawable.ic_menu_tts), plugin = "app_tts", idOverride = "text to speech") {
                // bring along what's selected, or everything written in the box
                var c: Context? = context
                while (c is android.content.ContextWrapper && c !is LatinIME) c = c.baseContext
                val ic = (c as? LatinIME)?.currentInputConnection
                val text = runCatching {
                    ic?.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() }
                        ?: ((ic?.getTextBeforeCursor(6000, 0)?.toString().orEmpty()) + (ic?.getTextAfterCursor(6000, 0)?.toString().orEmpty()))
                }.getOrNull().orEmpty()
                hide()
                runCatching {
                    context.startActivity(android.content.Intent(context, helium314.keyboard.tts.TextToSpeechActivity::class.java)
                        .putExtra(helium314.keyboard.tts.TextToSpeechActivity.EXTRA_TEXT, text)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
            Item("Open Read", ownIcon(R.drawable.ic_menu_reader), plugin = "app_reader", idOverride = "open reader") {
                var c: Context? = context
                while (c is android.content.ContextWrapper && c !is LatinIME) c = c.baseContext
                val ic = (c as? LatinIME)?.currentInputConnection
                val text = runCatching {
                    ic?.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() }
                }.getOrNull().orEmpty()
                hide()
                runCatching {
                    context.startActivity(android.content.Intent(context, helium314.keyboard.tts.BookReaderActivity::class.java)
                        .putExtra(helium314.keyboard.tts.BookReaderActivity.EXTRA_TEXT, text)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
            Item("Open Torrent", ownIcon(R.drawable.ic_menu_torrent), plugin = "app_torrent", idOverride = "open torrent") {
                hide()
                runCatching {
                    context.startActivity(android.content.Intent(context, helium314.keyboard.torrent.OpenTorrentActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { android.widget.Toast.makeText(context, "Open Torrent couldn't open", android.widget.Toast.LENGTH_SHORT).show() }
            },
            Item("Open Search", ownIcon(R.drawable.ic_menu_search), plugin = "app_search", idOverride = "open search") {
                hide()
                runCatching {
                    context.startActivity(android.content.Intent(context, helium314.keyboard.search.OpenSearchActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { android.widget.Toast.makeText(context, "Open Search couldn't open", android.widget.Toast.LENGTH_SHORT).show() }
            },
            Item(tr("Open Chat", R.string.ok_tile_chat), ownIcon(R.drawable.ic_menu_chat), plugin = "app_chat", idOverride = "chat") {
                hide()
                runCatching {
                    context.startActivity(android.content.Intent(context, ChatActivity::class.java)
                        // its own task, so Back goes to the app you were in (like Sticker maker, test 192)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { android.widget.Toast.makeText(context, "Open Chat couldn't open", android.widget.Toast.LENGTH_SHORT).show() }
            },
            Item(tr("Open Waves", R.string.ok_tile_music), ownIcon(R.drawable.open_waves_tile), plugin = "app_music", tint = false, idOverride = "music") {
                hide()
                runCatching {
                    context.startActivity(android.content.Intent(context, helium314.keyboard.music.MusicActivity::class.java)
                        // its own task (and process), so Back goes to the app you were in
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { android.widget.Toast.makeText(context, "Music couldn't open", android.widget.Toast.LENGTH_SHORT).show() }
            },
            Item(tr("Converter", R.string.ok_tile_converter), ownIcon(R.drawable.ic_menu_converter), plugin = "app_converter", idOverride = "converter") {
                hide()
                runCatching {
                    context.startActivity(android.content.Intent(context, helium314.keyboard.convert.ConverterActivity::class.java)
                        // its own task (and process), so Back goes to the app you were in
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { android.widget.Toast.makeText(context, "Converter couldn't open", android.widget.Toast.LENGTH_SHORT).show() }
            },
            Item(tr("Sticker maker", R.string.ok_tile_sticker_maker), ownIcon(R.drawable.ic_menu_sticker_maker), plugin = "app_sticker_maker", idOverride = "sticker maker") {
                hide()
                runCatching {
                    context.startActivity(android.content.Intent(context, helium314.keyboard.media.StickerMakerActivity::class.java)
                        // its own task, so Back goes to the app you were in, not the keyboard's settings (test 192)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
                }
            },
            Item(tr("My info", R.string.ok_tile_my_info), plugin = "shortcuts", icon = ownIcon(R.drawable.ic_menu_myinfo)) { MyInfo.show(context) },
            Item(tr("Writing help", R.string.ok_tile_writing_help), plugin = "writing", icon = ownIcon(R.drawable.ic_menu_ai)) { WritingTools.show(context) },
            Item(tr("Scan text", R.string.ok_tile_scan_text), plugin = "scan", icon = ownIcon(R.drawable.ic_menu_scan)) {
                hide()
                runCatching {
                    context.startActivity(android.content.Intent(context, ScanTextActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { android.widget.Toast.makeText(context, "Scan text couldn't open", android.widget.Toast.LENGTH_SHORT).show() }
            },
            keyItem(tr("One-handed", R.string.ok_tile_one_handed), ToolbarKey.ONE_HANDED),
            keyItem(tr("Floating", R.string.ok_tile_floating), ToolbarKey.FLOATING),
            keyItem(tr("Text editing", R.string.ok_tile_text_editing), ToolbarKey.DPAD),
            keyItem(tr("Clipboard", R.string.ok_tile_clipboard), ToolbarKey.CLIPBOARD),
            keyItem(tr("Undo", R.string.ok_tile_undo), ToolbarKey.UNDO),
            keyItem(tr("Redo", R.string.ok_tile_redo), ToolbarKey.REDO),
            keyItem(tr("Numbers", R.string.ok_tile_numbers), ToolbarKey.NUMPAD),
            keyItem(tr("Split", R.string.ok_tile_split), ToolbarKey.SPLIT),
            keyItem(tr("Incognito", R.string.ok_tile_incognito), ToolbarKey.INCOGNITO),
            keyItem(tr("Settings", R.string.ok_tile_settings), ToolbarKey.SETTINGS),
            Item(tr("Bug report", R.string.ok_tile_bug_report), ownIcon(R.drawable.ic_menu_feedback)) {
                hide()
                context.startActivity(android.content.Intent(context, FeedbackActivity::class.java)
                    .putExtra(FeedbackActivity.EXTRA_BUG, true)
                    // its own task, so Back goes to the app you were in, not the keyboard's settings (test 192)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
            },
            Item(tr("Switch keyboard", R.string.ok_tile_switch_keyboard), ownIcon(R.drawable.ic_ime_switcher)) {
                (context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showInputMethodPicker()
            },
        ).filter { it.plugin == null || Plugins.isOn(context, it.plugin) } +
            Plugins.enabledAppActions(context).map { app ->
                // the app's logo as a one-colour outline, so it matches the other tiles
                val mono = appOutline(context, app.component.packageName, app.icon)
                Item(app.label, { mono?.first ?: (app.icon?.constantState?.newDrawable() ?: app.icon)?.mutate() }, tint = mono != null, bigIcon = mono?.second == true) {
                    hide()
                    var c: Context = context
                    while (c is ContextWrapper && c !is LatinIME) c = c.baseContext
                    Plugins.runAppAction(context, (c as? LatinIME)?.currentInputConnection, app)
                }
            }
    }

    private fun showMenu(context: Context, onCode: (Int) -> Unit) {
        val wrapper = KeyboardSwitcher.getInstance().wrapperView ?: return
        lastOnCode = onCode
        hide()
        val colors = Settings.getValues().mColors
        val textColor = colors.get(ColorType.KEY_TEXT)
        val tileColor = colors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND)
        val allItems = buildItems(context, onCode)
        // buttons already on the top bar aren't repeated here
        val onBar = helium314.keyboard.latin.utils.getBarKeys(context.prefs())
        allItems.forEach { if (it.key != null) menuLabels[it.key] = it.id }
        val order = context.prefs().getString(PREF_MENU_ORDER, "")!!.split(",")
        val extras = barItems(context.prefs()).map { it.second }
        val items = allItems.filter { (it.key == null || it.key !in onBar) && it.id !in extras }
            .sortedBy { order.indexOf(it.id).let { i -> if (i < 0) 1000 + allItems.indexOf(it) else i } }

        val pager = TilePager(context, dp(context, 8f).toInt(), dp(context, 4f).toInt(), dp(context, 70f).toInt())
        for (item in items) {
            val tile = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val p = dp(context, 6f).toInt()
                setPadding(p, dp(context, 6f).toInt(), p, dp(context, 5f).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 22f)
                    setColor(tileColor)
                }
                isClickable = true
                isFocusable = true
                contentDescription = item.label
                tag = item.id
                setOnClickListener {
                    it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    if (item.label != "Resize") hide()
                    item.action()
                }
                setOnLongClickListener {
                    if (item.key != null) startDrag(it, "menu", item.key) else startItemDrag(it, item.id)
                    // test 230: keep holding without moving and "Add to home screen" comes up
                    if (HomeShortcuts.canPin(item.id)) watchHold(it, item.id, item.label, item.icon)
                    true
                }
            }
            val icon = ImageView(context).apply {
                setImageDrawable(item.icon())
                if (item.tint) setColorFilter(if (item.id == AiWriter.TILE_ID && AiWriter.writerOn) AiWriter.ON_COLOR else textColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            if (item.bigIcon) {
                // an adaptive icon layer has a wide margin around the logo; show it larger so the logo matches in size
                val big = dp(context, 39f).toInt(); val m = -dp(context, 6.5f).toInt()
                tile.addView(icon, LinearLayout.LayoutParams(big, big).apply { setMargins(m, m, m, m) })
            } else {
                // the icon takes what height is left after the name, up to its normal size, so the name is never cut off
                icon.maxHeight = dp(context, 26f).toInt(); icon.adjustViewBounds = true
                tile.addView(icon, LinearLayout.LayoutParams(dp(context, 26f).toInt(), 0, 1f))
            }
            val label = TextView(context).apply {
                text = item.label
                setTextColor(textColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(context, 3f).toInt(), 0, 0)
            }
            tile.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            pager.addView(tile)
        }

        currentGrid = pager
        pager.apply {
            dotColor = textColor
            startPage = lastPage
            setOnDragListener { v, e -> onMenuDrag(v, e) }
            // a plain colour: themes with a photo/gradient background can't be drawn on a view that has no size yet
            setBackgroundColor(ColorUtils.setAlphaComponent(colors.get(ColorType.MAIN_BACKGROUND), 255))
            isClickable = true // don't let touches reach the keys underneath
            onPageChanged = { lastPage = it }
        }
        pager.tag = OVERLAY_TAG
        pager.clearSystemButtons()
        wrapper.addView(pager, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        menuView = pager
    }

    /**
     * An app's icon as a single-colour shape: its themed (monochrome) icon when it has one, otherwise
     * the logo layer of its adaptive icon. Second is true when it's a full-size adaptive layer.
     * Null when the icon has no separate logo, so the colour icon is kept.
     */
    /** Open Keyboard (test 217): app outlines worked out once per app, not every time the bar or drawer is built. */
    private val outlines = java.util.concurrent.ConcurrentHashMap<String, Pair<android.graphics.drawable.Drawable, Boolean>>()
    private val noOutline = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun appOutline(context: Context, pkg: String, icon: android.graphics.drawable.Drawable?): Pair<android.graphics.drawable.Drawable, Boolean>? {
        if (pkg in noOutline) return null
        outlines[pkg]?.let { (d, big) -> return (d.constantState?.newDrawable()?.mutate() ?: d) to big }
        val found = findAppOutline(context, pkg, icon)
        if (found == null) noOutline.add(pkg) else outlines[pkg] = found
        return found?.let { (d, big) -> (d.constantState?.newDrawable()?.mutate() ?: d) to big }
    }

    private fun findAppOutline(context: Context, pkg: String, icon: android.graphics.drawable.Drawable?): Pair<android.graphics.drawable.Drawable, Boolean>? {
        // Samsung (and some launchers' icon packs) hand out finished pictures; read the app's own icon layers instead
        val raw = runCatching {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getResourcesForApplication(info).getDrawableForDensity(info.icon, context.resources.displayMetrics.densityDpi, null)
        }.getOrNull()
        val adaptive = (raw as? android.graphics.drawable.AdaptiveIconDrawable) ?: (icon as? android.graphics.drawable.AdaptiveIconDrawable)
        if (adaptive == null) {
            helium314.keyboard.latin.utils.Log.i("KeyboardMenu", "$pkg icon isn't layered: ${raw?.javaClass?.simpleName} / ${icon?.javaClass?.simpleName}")
            return null
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) adaptive.monochrome?.let { return (it.constantState?.newDrawable()?.mutate() ?: it) to true }
        val fg = adaptive.foreground ?: return null
        return (fg.constantState?.newDrawable()?.mutate() ?: fg) to true
    }

    private fun openSettings(context: Context, destination: String) {
        var c: Context? = context
        while (c is ContextWrapper && c !is LatinIME) c = c.baseContext
        (c as? LatinIME)?.launchSettings(destination)
    }

    // ---- resize ----

    private fun heightKey(): String {
        val landscape = Settings.getValues().mDisplayOrientation == Configuration.ORIENTATION_LANDSCAPE
        return createPrefKeyForBooleanSettings(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX,
            findIndexOfDefaultSetting(landscape, FoldableUtils.isFolded), 2)
    }

    private fun bottomKey(): String {
        val landscape = Settings.getValues().mDisplayOrientation == Configuration.ORIENTATION_LANDSCAPE
        return createPrefKeyForBooleanSettings(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX,
            findIndexOfDefaultSetting(landscape, FoldableUtils.isFolded), 2)
    }

    fun openResize(context: Context) = showResize(context)

    private fun showResize(context: Context) {
        val wrapper = KeyboardSwitcher.getInstance().wrapperView ?: return
        hide()
        val view = ResizeOverlay(context)
        view.tag = OVERLAY_TAG
        view.clearSystemButtons()
        wrapper.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        resizeView = view
    }

    /** Blue outline with a top drag handle: drag up/down to grow or shrink the whole keyboard area cleanly. */
    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private class ResizeOverlay(context: Context) : FrameLayout(context) {
        // take the keyboard's size, never hold the keyboard at its old height (left an empty gap when shrinking)
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val p = parent as? ViewGroup
            var h = 0
            if (p != null) for (i in 0 until p.childCount) p.getChildAt(i).let { if (it !== this && it.visibility != GONE) h = maxOf(h, it.measuredHeight) }
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }

        private val blue = Color.rgb(66, 133, 244)
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = blue; strokeWidth = dp(context, 3f) }
        private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = blue }
        private val shade = Paint().apply { color = ColorUtils.setAlphaComponent(Color.BLACK, 70) }
        private val handleZone = dp(context, 72f)
        private val defaultHeight: Float
        private var dragging = false
        private var lastY = 0f

        init {
            setWillNotDraw(false)
            val res = context.resources
            defaultHeight = helium314.keyboard.latin.utils.ResourceUtils.getKeyboardHeight(res, Settings.getValues()) /
                Settings.getValues().mKeyboardHeightScale
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(TextView(context).apply {
                    text = "Drag top handle up or down"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(0, 0, 0, dp(context, 10f).toInt())
                })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    addView(button("Reset") { reset() })
                    addView(button("Done") { hide() })
                })
            }
            addView(col, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }

        private fun button(text: String, onClick: () -> Unit) = TextView(context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            val h = dp(context, 22f).toInt(); val v = dp(context, 10f).toInt()
            setPadding(h, v, h, v)
            background = GradientDrawable().apply { cornerRadius = dp(context, 24f); setColor(blue) }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                val m = dp(context, 8f).toInt(); setMargins(m, 0, m, 0)
            }
            setOnClickListener { onClick() }
        }

        private fun reset() {
            context.prefs().edit(commit = true) { remove(heightKey()); remove(bottomKey()) }
            KeyboardSwitcher.getInstance().reloadKeyboard()
            relayout()
        }

        private fun relayout() {
            requestLayout()
            val w = KeyboardSwitcher.getInstance().wrapperView
            w?.requestLayout()
            w?.rootView?.requestLayout()
            w?.post {
                w.requestLayout()
                w.rootView.requestLayout()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat(); val h = height.toFloat()
            canvas.drawRect(0f, 0f, w, h, shade)
            val inset = outline.strokeWidth / 2
            canvas.drawRoundRect(RectF(inset, inset, w - inset, h - inset), dp(context, 12f), dp(context, 12f), outline)
            val hw = dp(context, 64f); val hh = dp(context, 6f); val r = hh / 2
            val top = dp(context, 10f)
            canvas.drawRoundRect(RectF(w / 2 - hw / 2, top, w / 2 + hw / 2, top + hh), r, r, handle)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = event.y < handleZone
                    lastY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - lastY
                    if (!dragging || abs(dy) < dp(context, 4f)) return true
                    lastY = event.rawY
                    val prefs = context.prefs()
                    val sv = Settings.getValues()
                    // test 390 (Jarrod): dragging the top handle grows/shrinks total keyboard area cleanly
                    // and clears any oversized bottom padding that would otherwise squish keys while leaving empty blue space below.
                    val newScale = ((sv.mKeyboardHeightScale - dy / defaultHeight) * 100).roundToInt() / 100f
                    val clamped = newScale.coerceIn(0.5f, 1.5f)
                    val clearPad = sv.mBottomPaddingScale > 1.0f
                    if (clamped == sv.mKeyboardHeightScale && !clearPad) return true
                    prefs.edit(commit = true) {
                        putFloat(heightKey(), clamped)
                        if (clearPad) putFloat(bottomKey(), 1.0f)
                    }
                    KeyboardSwitcher.getInstance().reloadKeyboard()
                    relayout()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
            }
            return true
        }

    }

    /**
     * Keeps a panel's content above the phone's own buttons along the bottom (hide keyboard, switch
     * keyboard), which sit on top of the keyboard area and would otherwise take taps on the last row.
     */
    private fun View.clearSystemButtons() {
        fun apply(insets: android.view.WindowInsets?) {
            val nav = insets?.let {
                if (android.os.Build.VERSION.SDK_INT >= 30)
                    it.getInsets(android.view.WindowInsets.Type.navigationBars() or android.view.WindowInsets.Type.tappableElement()).bottom
                else @Suppress("DEPRECATION") it.systemWindowInsetBottom
            } ?: 0
            val bottom = maxOf(nav, dp(context, 48f).toInt())
            setPadding(paddingLeft, paddingTop, paddingRight, bottom)
            if (this is ViewGroup) clipToPadding = false
        }
        apply(rootWindowInsets ?: KeyboardSwitcher.getInstance().wrapperView?.rootWindowInsets)
    }

    /**
     * The grid menu: 4 columns and up to 4 rows a page (fewer if the keyboard is short), swipe left or
     * right for the next page, dots along the bottom. Pages never run under the phone's own buttons.
     */
    class TilePager(context: Context, private val pad: Int, private val gap: Int, private val minCell: Int, private val columns: Int = COLUMNS) : ViewGroup(context) {
        var dotColor = 0
        var startPage = 0
        /** Where the held tile would land: drawn as a dashed outline, like the home screen. */
        var placeholderSlot = -1
            set(value) { if (field != value) { field = value; invalidate() } }
        var onPageChanged: ((Int) -> Unit)? = null
        var perPage = 16; private set
        private var rows = 4
        private var cellW = 0f
        private var cellH = 0f
        private val dotsH get() = (resources.displayMetrics.density * 18).toInt()
        val pageCount get() = maxOf(1, (childCount + perPage - 1) / perPage)
        var page = 0; private set

        init { setWillNotDraw(false) }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            // take the keyboard's size instead of making the keyboard taller
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else 0
            setMeasuredDimension(w, h)
            if (h == 0) return
            val availH = h - paddingTop - pad - paddingBottom - dotsH
            rows = (availH / minCell).coerceIn(1, 4)
            perPage = columns * rows
            cellW = (w - 2f * pad) / columns
            cellH = availH.toFloat() / rows
            val cw = MeasureSpec.makeMeasureSpec((cellW - 2 * gap).toInt().coerceAtLeast(0), MeasureSpec.EXACTLY)
            val ch = MeasureSpec.makeMeasureSpec((cellH - 2 * gap).toInt().coerceAtLeast(0), MeasureSpec.EXACTLY)
            for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
        }

        /** Top-left corner of tile spot [slot] (counting across pages), in this view's own coordinates. */
        fun slotPosition(slot: Int): Pair<Float, Float> {
            val p = slot / perPage; val s = slot % perPage
            return (p * width + pad + (s % columns) * cellW + gap) to (paddingTop + pad + (s / columns) * cellH + gap)
        }

        /** The spot on the current page under [x], [y] (as seen on screen). */
        fun slotAt(x: Float, y: Float): Int {
            if (cellW <= 0f || cellH <= 0f) return 0
            val col = ((x - pad) / cellW).toInt().coerceIn(0, columns - 1)
            val row = ((y - paddingTop - pad) / cellH).toInt().coerceIn(0, rows - 1)
            return row * columns + col
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val (x, y) = slotPosition(i)
                c.layout(x.toInt(), y.toInt(), x.toInt() + c.measuredWidth, y.toInt() + c.measuredHeight)
            }
            if (startPage >= 0) { page = startPage.coerceIn(0, pageCount - 1); startPage = -1 }
            page = page.coerceIn(0, pageCount - 1)
            if (!scroller.isRunning) scrollTo(page * width, 0)
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            if (placeholderSlot >= 0 && cellW > 0f) {
                val d = resources.displayMetrics.density
                val (x, y) = slotPosition(placeholderSlot)
                val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style = android.graphics.Paint.Style.STROKE
                    strokeWidth = 2f * d
                    color = androidx.core.graphics.ColorUtils.setAlphaComponent(dotColor, 150)
                    pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f * d, 5f * d), 0f)
                }
                canvas.drawRoundRect(x + d, y + d, x + cellW - 2 * gap - d, y + cellH - 2 * gap - d, 22f * d, 22f * d, p)
            }
            if (pageCount < 2) return
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            val d = resources.displayMetrics.density
            val r = 3.5f * d; val space = 14f * d
            val cy = height - paddingBottom - dotsH / 2f
            val startX = scrollX + width / 2f - (pageCount - 1) * space / 2f
            for (i in 0 until pageCount) {
                paint.color = androidx.core.graphics.ColorUtils.setAlphaComponent(dotColor, if (i == page) 255 else 90)
                canvas.drawCircle(startX + i * space, cy, r, paint)
            }
        }

        // ---- swiping between pages ----
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f; private var downY = 0f; private var downScroll = 0
        private var dragging = false
        private var velocity: android.view.VelocityTracker? = null
        private var scroller = android.animation.ValueAnimator()

        override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y; downScroll = scrollX; dragging = false
                    velocity?.recycle(); velocity = android.view.VelocityTracker.obtain()
                    velocity?.addMovement(ev)
                    if (scroller.isRunning) { scroller.cancel(); downScroll = scrollX; dragging = true }
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    velocity?.addMovement(ev)
                    val dx = ev.x - downX; val dy = ev.y - downY
                    if (pageCount > 1 && kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                        dragging = true; downX = ev.x; downScroll = scrollX
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
            }
            return dragging
        }

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
            velocity?.addMovement(ev)
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; downScroll = scrollX; return true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - downX
                    if (!dragging && kotlin.math.abs(dx) > slop && pageCount > 1) { dragging = true; downX = ev.x; downScroll = scrollX }
                    if (dragging) {
                        val max = (pageCount - 1) * width
                        var target = downScroll - (ev.x - downX)
                        if (target < 0) target /= 3f else if (target > max) target = max + (target - max) / 3f // a little give at the ends
                        scrollTo(target.toInt(), 0)
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        velocity?.computeCurrentVelocity(1000)
                        val vx = velocity?.xVelocity ?: 0f
                        val moved = scrollX - page * width
                        val target = when {
                            vx < -800 -> page + 1
                            vx > 800 -> page - 1
                            moved > width / 3 -> page + 1
                            moved < -width / 3 -> page - 1
                            else -> page
                        }
                        goTo(target)
                    }
                    dragging = false
                    velocity?.recycle(); velocity = null
                }
            }
            return true
        }

        fun goTo(target: Int) {
            page = target.coerceIn(0, pageCount - 1)
            onPageChanged?.invoke(page)
            scroller.cancel()
            scroller = android.animation.ValueAnimator.ofInt(scrollX, page * width).apply {
                duration = 220
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { scrollTo(it.animatedValue as Int, 0); invalidate() }
                start()
            }
            invalidate()
        }
    }

    /** Takes the keyboard's size instead of making the keyboard taller. */
    private class FitScrollView(context: Context) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY)
                setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 0)
            else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}
