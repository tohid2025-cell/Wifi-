package com.example.usb

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

object FloatingBubblePolicy {
    fun snapTargetX(
        currentX: Int,
        bubbleWidthPx: Int,
        screenWidthPx: Int,
        edgeMarginPx: Int,
    ): Int {
        val safeMaxX = (screenWidthPx - bubbleWidthPx - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val centerX = currentX + bubbleWidthPx / 2
        return if (centerX < screenWidthPx / 2) edgeMarginPx else safeMaxX
    }

    fun formatBubbleLines(
        rssiDbm: Int?,
        state: SessionConnectionState,
        previousTier: BackgroundPersistencePolicy.SignalQualityTier? = null,
    ): Pair<String, String> {
        val tier = BackgroundPersistencePolicy.classifySignalTier(rssiDbm, state, previousTier)
        val dbmText = rssiDbm?.let { "$it dBm" } ?: "--"
        val shortTier = when (tier) {
            BackgroundPersistencePolicy.SignalQualityTier.VERY_CLOSE -> "4/4"
            BackgroundPersistencePolicy.SignalQualityTier.GOOD -> "3/4"
            BackgroundPersistencePolicy.SignalQualityTier.MEDIUM -> "2/4"
            BackgroundPersistencePolicy.SignalQualityTier.WEAK -> "1/4"
            BackgroundPersistencePolicy.SignalQualityTier.DISCONNECTED -> "OFF"
        }
        return dbmText to shortTier
    }
}

/**
 * Manages the optional draggable circular signal-strength overlay bubble displayed while connected.
 * Shows ONLY signal tier/bars/dBm and green/yellow/red ring color (never the SSID).
 * Safely catches MIUI/HyperOS overlay denial / BadTokenException / SecurityException.
 */
class FloatingSignalBubbleManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager: WindowManager? by lazy {
        runCatching { context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager }.getOrNull()
    }

    private var bubbleView: LinearLayout? = null
    private var primaryText: TextView? = null
    private var secondaryText: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lastRenderedKey: String? = null
    private var lastSignalTier: BackgroundPersistencePolicy.SignalQualityTier? = null
    private var lastRenderedDbm: Int? = null
    private var snapAnimator: ValueAnimator? = null

    fun canDrawOverlays(): Boolean = Companion.canDrawOverlays(context)

    fun update(
        enabled: Boolean,
        state: SessionConnectionState,
        rssiDbm: Int?,
    ) {
        mainHandler.post {
            if (!enabled || state != SessionConnectionState.CONNECTED || !canDrawOverlays()) {
                hideInternal()
                return@post
            }
            ensureAttachedInternal()
            applySignalVisualInternal(rssiDbm, state)
        }
    }

    fun hide() {
        mainHandler.post {
            hideInternal()
        }
    }

    private fun hideInternal() {
        snapAnimator?.cancel()
        snapAnimator = null
        val view = bubbleView
        bubbleView = null
        primaryText = null
        secondaryText = null
        layoutParams = null
        lastRenderedKey = null
        lastSignalTier = null
        lastRenderedDbm = null
        if (view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureAttachedInternal() {
        if (bubbleView != null) return
        val wm = windowManager ?: return
        val density = context.resources.displayMetrics.density
        val sizePx = (64f * density).toInt()
        val marginPx = (12f * density).toInt()
        val screenWidth = context.resources.displayMetrics.widthPixels.coerceAtLeast(sizePx * 2)
        val screenHeight = context.resources.displayMetrics.heightPixels.coerceAtLeast(sizePx * 4)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - sizePx - marginPx
            y = (screenHeight * 0.28f).toInt()
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val pad = (4f * density).toInt()
            setPadding(pad, pad, pad, pad)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                elevation = 10f * density
            }
        }

        val dbmTv = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            paint.isFakeBoldText = true
            maxLines = 1
        }
        val barsTv = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(Color.parseColor("#D8E6F8"))
            gravity = Gravity.CENTER
            maxLines = 1
        }
        container.addView(dbmTv)
        container.addView(barsTv)

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        val touchSlopPx = 8f * density

        container.setOnTouchListener { _, event ->
            val currentParams = layoutParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = currentParams.x
                    startY = currentParams.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)) {
                        dragging = true
                    }
                    if (dragging) {
                        val maxX = (context.resources.displayMetrics.widthPixels - sizePx).coerceAtLeast(0)
                        val maxY = (context.resources.displayMetrics.heightPixels - sizePx).coerceAtLeast(0)
                        currentParams.x = (startX + dx.toInt()).coerceIn(0, maxX)
                        currentParams.y = (startY + dy.toInt()).coerceIn(0, maxY)
                        runCatching { wm.updateViewLayout(container, currentParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dispWidth = context.resources.displayMetrics.widthPixels.coerceAtLeast(sizePx * 2)
                    val targetX = FloatingBubblePolicy.snapTargetX(
                        currentX = currentParams.x,
                        bubbleWidthPx = sizePx,
                        screenWidthPx = dispWidth,
                        edgeMarginPx = marginPx,
                    )
                    val fromX = currentParams.x
                    snapAnimator?.cancel()
                    snapAnimator = ValueAnimator.ofInt(fromX, targetX).apply {
                        duration = 180L
                        interpolator = DecelerateInterpolator()
                        addUpdateListener { anim ->
                            val curView = bubbleView ?: return@addUpdateListener
                            val p = layoutParams ?: return@addUpdateListener
                            p.x = anim.animatedValue as Int
                            runCatching { wm.updateViewLayout(curView, p) }
                        }
                        start()
                    }
                    true
                }
                else -> false
            }
        }

        val added = runCatching {
            wm.addView(container, params)
        }.isSuccess

        if (added) {
            bubbleView = container
            primaryText = dbmTv
            secondaryText = barsTv
            layoutParams = params
        } else {
            // Gracefully stay hidden if OEM (MIUI/HyperOS) blocks background/popup window
            lastRenderedKey = null
        }
    }

    private fun applySignalVisualInternal(rssiDbm: Int?, state: SessionConnectionState) {
        val view = bubbleView ?: return
        val dbmTv = primaryText ?: return
        val barsTv = secondaryText ?: return
        val tier = BackgroundPersistencePolicy.classifySignalTier(rssiDbm, state, lastSignalTier)
        val dbmChanged = rssiDbm != lastRenderedDbm
        val tierChanged = tier != lastSignalTier
        if (lastRenderedKey != null && !dbmChanged && !tierChanged) return
        lastSignalTier = tier
        lastRenderedDbm = rssiDbm

        val bubbleColor = BackgroundPersistencePolicy.bubbleColorForRssi(rssiDbm, state, tier)
        val (line1, line2) = FloatingBubblePolicy.formatBubbleLines(rssiDbm, state, tier)
        val renderKey = "${bubbleColor.name}:${tier.name}:$line1:$line2"
        if (renderKey == lastRenderedKey) return
        lastRenderedKey = renderKey

        val density = context.resources.displayMetrics.density
        val strokeColor = when (bubbleColor) {
            BackgroundPersistencePolicy.BubbleSignalColor.GREEN -> Color.parseColor("#34D399")
            BackgroundPersistencePolicy.BubbleSignalColor.YELLOW -> Color.parseColor("#FBBF24")
            BackgroundPersistencePolicy.BubbleSignalColor.RED -> Color.parseColor("#F87171")
        }
        val fillColor = when (bubbleColor) {
            BackgroundPersistencePolicy.BubbleSignalColor.GREEN -> Color.parseColor("#D90D231C")
            BackgroundPersistencePolicy.BubbleSignalColor.YELLOW -> Color.parseColor("#D9261E0B")
            BackgroundPersistencePolicy.BubbleSignalColor.RED -> Color.parseColor("#D9291014")
        }
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            setStroke((2.2f * density).toInt(), strokeColor)
        }
        view.background = bg
        dbmTv.text = line1
        dbmTv.setTextColor(strokeColor)
        barsTv.text = line2
    }

    companion object {
        fun canDrawOverlays(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
            } else {
                true
            }
        }

        fun buildOverlayPermissionIntent(context: Context): Intent {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }

        fun isXiaomiOrHyperOs(): Boolean {
            val mfg = Build.MANUFACTURER.orEmpty()
            val brand = Build.BRAND.orEmpty()
            return mfg.equals("Xiaomi", ignoreCase = true) ||
                brand.equals("Xiaomi", ignoreCase = true) ||
                brand.equals("Redmi", ignoreCase = true) ||
                brand.equals("POCO", ignoreCase = true)
        }

        fun buildMiuiPopupPermissionIntent(context: Context): Intent {
            return Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.PermissionsEditorActivity",
                )
                putExtra("extra_pkgname", context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}
