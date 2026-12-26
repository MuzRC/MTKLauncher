package com.muzrc.mtklauncher.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.muzrc.mtklauncher.MainActivity
import com.muzrc.mtklauncher.R
import com.muzrc.mtklauncher.data.LauncherPrefs
import kotlin.math.abs

object FloatingHomeOverlay {

    private data class FloatingSizeSpec(
        val heightDp: Int,
        val iconDp: Int,
        val textSp: Float,
        val padStartDp: Int,
        val padEndDp: Int,
        val gapDp: Int,
        val estWidthDp: Int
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
                heightDp = 52,
                iconDp = 24,
                textSp = 15f,
                padStartDp = 14,
                padEndDp = 18,
                gapDp = 8,
                estWidthDp = 128
            )

            LauncherPrefs.FLOATING_SIZE_XLARGE -> FloatingSizeSpec(
                heightDp = 76,
                iconDp = 36,
                textSp = 21f,
                padStartDp = 22,
                padEndDp = 26,
                gapDp = 12,
                estWidthDp = 192
            )

            else -> FloatingSizeSpec(
                heightDp = 64,
                iconDp = 30,
                textSp = 18f,
                padStartDp = 18,
                padEndDp = 22,
                gapDp = 10,
                estWidthDp = 160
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

        val existing = overlayView
        if (existing != null) {
            applyThemeToView(appCtx, existing, isDarkTheme)
            applySizeToView(appCtx, existing, spec)
            val currentParams = layoutParams
            if (currentParams != null) {
                currentParams.height = dpToPx(appCtx, spec.heightDp)
                try {
                    wm.updateViewLayout(existing, currentParams)
                } catch (_: Exception) {
                }
                scheduleEdgeClamp(appCtx, existing, prefs)
            }
            return
        }

        val view = LayoutInflater.from(appCtx).inflate(R.layout.view_floating_home, null)
        applyThemeToView(appCtx, view, isDarkTheme)
        applySizeToView(appCtx, view, spec)
        view.alpha = IDLE_ALPHA

        val metrics = appCtx.resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels
        val marginPx = dpToPx(appCtx, EDGE_MARGIN_DP)
        val estimatedWidthPx = dpToPx(appCtx, spec.estWidthDp)
        val heightPx = dpToPx(appCtx, spec.heightDp)

        val initialX = if (prefs.floatingHomeSideRight) {
            (screenWidth - estimatedWidthPx - marginPx).coerceAtLeast(marginPx)
        } else {
            marginPx
        }
        val minY = dpToPx(appCtx, TOP_MARGIN_DP)
        val initialY = (screenHeight * prefs.floatingHomeYRatio).toInt()
            .coerceIn(minY, (screenHeight - heightPx - marginPx).coerceAtLeast(minY))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            heightPx,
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
            val viewW = if (v.width > 0) v.width else dpToPx(appCtx, curSpec.estWidthDp)
            val viewH = if (v.height > 0) v.height else dpToPx(appCtx, curSpec.heightDp)
            val curMinY = dpToPx(appCtx, TOP_MARGIN_DP)
            val maxX = (curW - viewW - marginPx).coerceAtLeast(marginPx)
            val maxY = (curH - viewH - marginPx).coerceAtLeast(curMinY)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = currentParams.x
                    downY = currentParams.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    isDragging = false
                    v.alpha = 1.0f
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        currentParams.x = (downX + dx).coerceIn(marginPx, maxX)
                        currentParams.y = (downY + dy).coerceIn(curMinY, maxY)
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
                    if (!isDragging && event.actionMasked == MotionEvent.ACTION_UP) {
                        returnToLauncherHome(appCtx)
                    } else if (isDragging) {
                        val snapRight = (currentParams.x + viewW / 2) >= (curW / 2)
                        currentParams.x = if (snapRight) maxX else marginPx
                        try {
                            currentWm.updateViewLayout(v, currentParams)
                        } catch (_: Exception) {
                        }
                        prefs.floatingHomeSideRight = snapRight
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
            scheduleEdgeClamp(appCtx, view, prefs)
        } catch (_: Exception) {
            overlayView = null
            layoutParams = null
        }
    }

    private fun scheduleEdgeClamp(appCtx: Context, view: View, prefs: LauncherPrefs) {
        view.post {
            val currentView = overlayView ?: return@post
            if (currentView !== view) return@post
            val currentParams = layoutParams ?: return@post
            val currentWm = windowManager ?: return@post

            val curMetrics = appCtx.resources.displayMetrics
            val curW = curMetrics.widthPixels
            val curH = curMetrics.heightPixels
            val marginPx = dpToPx(appCtx, EDGE_MARGIN_DP)
            val minY = dpToPx(appCtx, TOP_MARGIN_DP)
            val viewW = view.width
            val viewH = view.height
            if (viewW <= 0 || viewH <= 0) return@post

            val maxX = (curW - viewW - marginPx).coerceAtLeast(marginPx)
            val maxY = (curH - viewH - marginPx).coerceAtLeast(minY)
            val targetX = if (prefs.floatingHomeSideRight) maxX else marginPx
            val targetY = currentParams.y.coerceIn(minY, maxY)

            if (currentParams.x != targetX || currentParams.y != targetY) {
                currentParams.x = targetX
                currentParams.y = targetY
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
        val root = view.findViewById<LinearLayout>(R.id.floatingHomeRoot)
        val icon = view.findViewById<ImageView>(R.id.ivFloatingHomeIcon)
        val text = view.findViewById<TextView>(R.id.tvFloatingHomeText)

        root?.minimumHeight = dpToPx(context, spec.heightDp)
        root?.setPadding(
            dpToPx(context, spec.padStartDp),
            0,
            dpToPx(context, spec.padEndDp),
            0
        )

        val iconPx = dpToPx(context, spec.iconDp)
        val iconLp = (icon?.layoutParams as? LinearLayout.LayoutParams)
            ?: LinearLayout.LayoutParams(iconPx, iconPx)
        iconLp.width = iconPx
        iconLp.height = iconPx
        icon?.layoutParams = iconLp

        val textLp = (text?.layoutParams as? LinearLayout.LayoutParams)
            ?: LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        textLp.marginStart = dpToPx(context, spec.gapDp)
        text?.layoutParams = textLp
        text?.setTextSize(TypedValue.COMPLEX_UNIT_SP, spec.textSp)
    }

    private fun applyThemeToView(context: Context, view: View, isDarkTheme: Boolean) {
        val root = view.findViewById<LinearLayout>(R.id.floatingHomeRoot)
        val icon = view.findViewById<ImageView>(R.id.ivFloatingHomeIcon)
        val text = view.findViewById<TextView>(R.id.tvFloatingHomeText)

        if (isDarkTheme) {
            root?.setBackgroundResource(R.drawable.bg_floating_home_dark)
            val accent = ContextCompat.getColor(context, R.color.dark_accent)
            val textColor = ContextCompat.getColor(context, R.color.dark_text_primary)
            icon?.setColorFilter(accent)
            text?.setTextColor(textColor)
        } else {
            root?.setBackgroundResource(R.drawable.bg_floating_home_light)
            val accent = ContextCompat.getColor(context, R.color.light_accent)
            val textColor = ContextCompat.getColor(context, R.color.light_text_primary)
            icon?.setColorFilter(accent)
            text?.setTextColor(textColor)
        }
    }

    private fun dpToPx(context: Context, dp: Int): Int {
        return (dp * context.resources.displayMetrics.density).toInt()
    }

    private const val IDLE_ALPHA = 0.88f
    private const val EDGE_MARGIN_DP = 14
    private const val TOP_MARGIN_DP = 24
}
