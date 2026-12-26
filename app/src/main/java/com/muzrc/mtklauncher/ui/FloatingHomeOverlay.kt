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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.muzrc.mtklauncher.MainActivity
import com.muzrc.mtklauncher.R
import com.muzrc.mtklauncher.data.LauncherPrefs
import kotlin.math.abs

object FloatingHomeOverlay {

    private var overlayView: View? = null
    private var windowManager: WindowManager? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    fun canDrawOverlays(context: Context): Boolean {
        return try {
            Settings.canDrawOverlays(context.applicationContext)
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Synchronized
    fun show(context: Context, isDarkTheme: Boolean) {
        val appCtx = context.applicationContext
        if (!canDrawOverlays(appCtx)) return

        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val existing = overlayView
        if (existing != null) {
            applyThemeToView(appCtx, existing, isDarkTheme)
            return
        }

        val prefs = LauncherPrefs(appCtx)
        val view = LayoutInflater.from(appCtx).inflate(R.layout.view_floating_home, null)
        applyThemeToView(appCtx, view, isDarkTheme)
        view.alpha = IDLE_ALPHA

        val metrics = appCtx.resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels
        val marginPx = dpToPx(appCtx, 12)
        val estimatedWidthPx = dpToPx(appCtx, 104)
        val estimatedHeightPx = dpToPx(appCtx, 44)

        val initialX = if (prefs.floatingHomeSideRight) {
            (screenWidth - estimatedWidthPx - marginPx).coerceAtLeast(marginPx)
        } else {
            marginPx
        }
        val initialY = (screenHeight * prefs.floatingHomeYRatio).toInt()
            .coerceIn(dpToPx(appCtx, 24), (screenHeight - estimatedHeightPx - marginPx).coerceAtLeast(dpToPx(appCtx, 24)))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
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
            val curMetrics = appCtx.resources.displayMetrics
            val curW = curMetrics.widthPixels
            val curH = curMetrics.heightPixels
            val viewW = if (v.width > 0) v.width else estimatedWidthPx
            val viewH = if (v.height > 0) v.height else estimatedHeightPx
            val minY = dpToPx(appCtx, 20)
            val maxX = (curW - viewW - marginPx).coerceAtLeast(marginPx)
            val maxY = (curH - viewH - marginPx).coerceAtLeast(minY)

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
                        currentParams.y = (downY + dy).coerceIn(minY, maxY)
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
        } catch (_: Exception) {
            overlayView = null
            layoutParams = null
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

    private const val IDLE_ALPHA = 0.86f
}
