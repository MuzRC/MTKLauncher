package com.muzrc.mtklauncher.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import com.muzrc.mtklauncher.MainActivity
import com.muzrc.mtklauncher.R
import com.muzrc.mtklauncher.data.LauncherPrefs
import kotlin.math.abs

object FloatingHomeOverlay {

    private data class FloatingSizeSpec(
        val boxDp: Int,
        val iconDp: Int
    )

    private var overlayView: View? = null
    private var windowManager: WindowManager? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var activeSizeSpec: FloatingSizeSpec = resolveSizeSpec(LauncherPrefs.FLOATING_SIZE_LARGE)

    fun canDrawOverlays(context: Context): Boolean {
        return try {
            Settings.canDrawOverlays(context.applicationContext)
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveSizeSpec(sizeMode: Int): FloatingSizeSpec {
        return when (sizeMode) {
            LauncherPrefs.FLOATING_SIZE_MEDIUM -> FloatingSizeSpec(
                boxDp = 52,
                iconDp = 34
            )

            LauncherPrefs.FLOATING_SIZE_XLARGE -> FloatingSizeSpec(
                boxDp = 76,
                iconDp = 50
            )

            else -> FloatingSizeSpec(
                boxDp = 64,
                iconDp = 42
            )
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Synchronized
    fun show(context: Context, isDarkTheme: Boolean) {
        val appCtx = context.applicationContext
        if (!canDrawOverlays(appCtx)) return

        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val prefs = LauncherPrefs(appCtx)
        val spec = resolveSizeSpec(prefs.floatingHomeSizeMode)
        activeSizeSpec = spec

        val boxPx = dpToPx(appCtx, spec.boxDp)
        val existing = overlayView
        if (existing != null) {
            applyThemeToView(existing, isDarkTheme)
            applySizeToView(appCtx, existing, spec)
            val currentParams = layoutParams
            if (currentParams != null) {
                currentParams.width = boxPx
                currentParams.height = boxPx
                clampParamsToScreen(appCtx, currentParams, boxPx, boxPx)
                try {
                    wm.updateViewLayout(existing, currentParams)
                } catch (_: Exception) {
                }
                schedulePositionClamp(appCtx, existing)
            }
            return
        }

        val view = LayoutInflater.from(appCtx).inflate(R.layout.view_floating_home, null)
        applyThemeToView(view, isDarkTheme)
        applySizeToView(appCtx, view, spec)
        view.alpha = IDLE_ALPHA

        val metrics = appCtx.resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels
        val marginPx = dpToPx(appCtx, EDGE_MARGIN_DP)
        val minY = dpToPx(appCtx, TOP_MARGIN_DP)
        val maxX = (screenWidth - boxPx - marginPx).coerceAtLeast(marginPx)
        val maxY = (screenHeight - boxPx - marginPx).coerceAtLeast(minY)
        val spanX = (maxX - marginPx).coerceAtLeast(0)

        val initialX = (marginPx + (spanX * prefs.floatingHomeXRatio).toInt())
            .coerceIn(marginPx, maxX)
        val initialY = (screenHeight * prefs.floatingHomeYRatio).toInt()
            .coerceIn(minY, maxY)

        val params = WindowManager.LayoutParams(
            boxPx,
            boxPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
        }

        val touchSlop = ViewConfiguration.get(appCtx).scaledTouchSlop
        var downX = 0
        var downY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var isDragging = false

        view.setOnTouchListener { v, event ->
            val currentParams = layoutParams ?: return@setOnTouchListener false
            val currentWm = windowManager ?: return@setOnTouchListener false
            val curSpec = activeSizeSpec
            val curMetrics = appCtx.resources.displayMetrics
            val curW = curMetrics.widthPixels
            val curH = curMetrics.heightPixels
            val curBoxPx = dpToPx(appCtx, curSpec.boxDp)
            val viewW = if (v.width > 0) v.width else curBoxPx
            val viewH = if (v.height > 0) v.height else curBoxPx
            val curMinY = dpToPx(appCtx, TOP_MARGIN_DP)
            val curMaxX = (curW - viewW - marginPx).coerceAtLeast(marginPx)
            val curMaxY = (curH - viewH - marginPx).coerceAtLeast(curMinY)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = currentParams.x
                    downY = currentParams.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    isDragging = false
                    v.alpha = 1.0f
                    v.scaleX = 1.08f
                    v.scaleY = 1.08f
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        currentParams.x = (downX + dx).coerceIn(marginPx, curMaxX)
                        currentParams.y = (downY + dy).coerceIn(curMinY, curMaxY)
                        try {
                            currentWm.updateViewLayout(v, currentParams)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    v.alpha = IDLE_ALPHA
                    v.scaleX = 1.0f
                    v.scaleY = 1.0f
                    if (!isDragging && event.actionMasked == MotionEvent.ACTION_UP) {
                        returnToLauncherHome(appCtx)
                    } else if (isDragging) {
                        // Kekal bebas di posisi jari dilepaskan (termasuk kawasan tengah skrin)
                        currentParams.x = currentParams.x.coerceIn(marginPx, curMaxX)
                        currentParams.y = currentParams.y.coerceIn(curMinY, curMaxY)
                        try {
                            currentWm.updateViewLayout(v, currentParams)
                        } catch (_: Exception) {
                        }
                        val curSpanX = (curMaxX - marginPx).coerceAtLeast(1)
                        prefs.floatingHomeXRatio =
                            ((currentParams.x - marginPx).toFloat() / curSpanX.toFloat())
                                .coerceIn(0f, 1f)
                        prefs.floatingHomeSideRight = (currentParams.x + viewW / 2) >= (curW / 2)
                        if (curH > 0) {
                            prefs.floatingHomeYRatio = currentParams.y.toFloat() / curH.toFloat()
                        }
                    }
                    true
                }

                else -> false
            }
        }

        try {
            wm.addView(view, params)
            windowManager = wm
            overlayView = view
            layoutParams = params
            schedulePositionClamp(appCtx, view)
        } catch (_: Exception) {
            overlayView = null
            layoutParams = null
        }
    }

    private fun clampParamsToScreen(
        appCtx: Context,
        params: WindowManager.LayoutParams,
        viewW: Int,
        viewH: Int
    ) {
        val curMetrics = appCtx.resources.displayMetrics
        val curW = curMetrics.widthPixels
        val curH = curMetrics.heightPixels
        val marginPx = dpToPx(appCtx, EDGE_MARGIN_DP)
        val minY = dpToPx(appCtx, TOP_MARGIN_DP)
        val maxX = (curW - viewW - marginPx).coerceAtLeast(marginPx)
        val maxY = (curH - viewH - marginPx).coerceAtLeast(minY)
        params.x = params.x.coerceIn(marginPx, maxX)
        params.y = params.y.coerceIn(minY, maxY)
    }

    private fun schedulePositionClamp(appCtx: Context, view: View) {
        view.post {
            val currentView = overlayView ?: return@post
            if (currentView !== view) return@post
            val currentParams = layoutParams ?: return@post
            val currentWm = windowManager ?: return@post

            val viewW = view.width
            val viewH = view.height
            if (viewW <= 0 || viewH <= 0) return@post

            val oldX = currentParams.x
            val oldY = currentParams.y
            clampParamsToScreen(appCtx, currentParams, viewW, viewH)

            if (currentParams.x != oldX || currentParams.y != oldY) {
                try {
                    currentWm.updateViewLayout(view, currentParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    @Synchronized
    fun hide(context: Context? = null) {
        val view = overlayView ?: return
        val wm = windowManager
            ?: (context?.applicationContext?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
        try {
            wm?.removeViewImmediate(view)
        } catch (_: Exception) {
            try {
                wm?.removeView(view)
            } catch (_: Exception) {
            }
        } finally {
            overlayView = null
            layoutParams = null
            windowManager = null
        }
    }

    private fun returnToLauncherHome(appCtx: Context) {
        hide(appCtx)
        val homeIntent = Intent(appCtx, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        try {
            appCtx.startActivity(homeIntent)
        } catch (_: Exception) {
        }
    }

    private fun applySizeToView(context: Context, view: View, spec: FloatingSizeSpec) {
        val icon = view.findViewById<ImageView>(R.id.ivFloatingHomeIcon) ?: return
        val iconPx = dpToPx(context, spec.iconDp)
        val iconLp = (icon.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER)
        iconLp.width = iconPx
        iconLp.height = iconPx
        iconLp.gravity = Gravity.CENTER
        icon.layoutParams = iconLp
    }

    private fun applyThemeToView(view: View, isDarkTheme: Boolean) {
        val icon = view.findViewById<ImageView>(R.id.ivFloatingHomeIcon) ?: return
        icon.clearColorFilter()
        icon.setImageResource(
            if (isDarkTheme) R.drawable.ic_home_floating_dark else R.drawable.ic_home_floating_light
        )
    }

    private fun dpToPx(context: Context, dp: Int): Int {
        return (dp * context.resources.displayMetrics.density).toInt()
    }

    private const val IDLE_ALPHA = 0.85f
    private const val EDGE_MARGIN_DP = 10
    private const val TOP_MARGIN_DP = 16
}
