package com.muzrc.mtklauncher.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.CountDownTimer
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.TranslateAnimation
import android.widget.Button
import androidx.core.content.ContextCompat
import com.muzrc.mtklauncher.R
import com.muzrc.mtklauncher.data.LauncherPrefs
import com.muzrc.mtklauncher.databinding.DialogPinGateBinding

class PinGateDialog(
    private val context: Context,
    private val prefs: LauncherPrefs,
    private val mode: Mode,
    private val onSuccess: () -> Unit
) {

    enum class Mode {
        SETUP,
        VERIFY,
        CHANGE
    }

    private var dialog: Dialog? = null
    private var binding: DialogPinGateBinding? = null
    private var lockoutTimer: CountDownTimer? = null

    private val currentInput = StringBuilder()
    private var firstStepPin: String? = null
    private var isConfirmStep = false

    fun show() {
        val d = Dialog(context)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val b = DialogPinGateBinding.inflate(LayoutInflater.from(context))
        d.setContentView(b.root)
        d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        d.window?.setLayout(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        d.setCancelable(mode != Mode.SETUP)
        d.setCanceledOnTouchOutside(mode != Mode.SETUP)

        dialog = d
        binding = b

        applyTheme(b)
        setupHeader(b)
        setupKeypad(b)

        d.setOnDismissListener {
            lockoutTimer?.cancel()
            lockoutTimer = null
        }

        d.show()

        if (mode == Mode.VERIFY) {
            checkLockoutState(b)
        }
    }

    private fun applyTheme(b: DialogPinGateBinding) {
        val isDark = prefs.isDarkTheme
        if (isDark) {
            b.pinDialogCard.setBackgroundResource(R.drawable.bg_card_dark)
            b.tvPinTitle.setTextColor(ContextCompat.getColor(context, R.color.dark_text_primary))
            b.tvPinSubtitle.setTextColor(ContextCompat.getColor(context, R.color.dark_text_secondary))
            b.btnCancel.setBackgroundResource(R.drawable.bg_button_secondary_dark)
            b.btnCancel.setTextColor(ContextCompat.getColor(context, R.color.dark_text_primary))
        } else {
            b.pinDialogCard.setBackgroundResource(R.drawable.bg_card_light)
            b.tvPinTitle.setTextColor(ContextCompat.getColor(context, R.color.light_text_primary))
            b.tvPinSubtitle.setTextColor(ContextCompat.getColor(context, R.color.light_text_secondary))
            b.btnCancel.setBackgroundResource(R.drawable.bg_button_secondary_light)
            b.btnCancel.setTextColor(ContextCompat.getColor(context, R.color.light_text_primary))
        }

        val keyBg = if (isDark) R.drawable.bg_pin_key_dark else R.drawable.bg_pin_key_light
        val keyTextColor = ContextCompat.getColor(
            context,
            if (isDark) R.color.dark_text_primary else R.color.light_text_primary
        )
        getDigitButtons(b).forEach { btn ->
            btn.setBackgroundResource(keyBg)
            btn.setTextColor(keyTextColor)
        }
        b.btnKeyBackspace.setBackgroundResource(keyBg)
        b.btnKeyBackspace.setTextColor(keyTextColor)
    }

    private fun setupHeader(b: DialogPinGateBinding) {
        when (mode) {
            Mode.SETUP -> {
                b.tvPinTitle.text = context.getString(R.string.pin_setup_title)
                b.tvPinSubtitle.text = context.getString(R.string.pin_setup_subtitle)
                b.btnCancel.visibility = View.GONE
            }
            Mode.VERIFY -> {
                b.tvPinTitle.text = context.getString(R.string.pin_verify_title)
                b.tvPinSubtitle.text = context.getString(R.string.pin_verify_subtitle)
                b.btnCancel.visibility = View.VISIBLE
            }
            Mode.CHANGE -> {
                b.tvPinTitle.text = context.getString(R.string.pin_change_title)
                b.tvPinSubtitle.text = context.getString(R.string.pin_setup_subtitle)
                b.btnCancel.visibility = View.VISIBLE
            }
        }
        b.tvPinError.visibility = View.GONE
        updateDots(b)
    }

    private fun setupKeypad(b: DialogPinGateBinding) {
        val digitMap = listOf(
            b.btnKey0 to "0",
            b.btnKey1 to "1",
            b.btnKey2 to "2",
            b.btnKey3 to "3",
            b.btnKey4 to "4",
            b.btnKey5 to "5",
            b.btnKey6 to "6",
            b.btnKey7 to "7",
            b.btnKey8 to "8",
            b.btnKey9 to "9"
        )

        digitMap.forEach { (button, digit) ->
            button.setOnClickListener {
                if (mode == Mode.VERIFY && prefs.getRemainingLockoutMs() > 0L) return@setOnClickListener
                if (currentInput.length < MAX_PIN_LENGTH) {
                    currentInput.append(digit)
                    b.tvPinError.visibility = View.GONE
                    updateDots(b)
                }
            }
        }

        b.btnKeyBackspace.setOnClickListener {
            if (currentInput.isNotEmpty()) {
                currentInput.deleteCharAt(currentInput.length - 1)
                updateDots(b)
            }
        }

        b.btnKeyOk.setOnClickListener {
            handleSubmit(b)
        }

        b.btnCancel.setOnClickListener {
            dialog?.dismiss()
        }
    }

    private fun handleSubmit(b: DialogPinGateBinding) {
        if (mode == Mode.VERIFY && prefs.getRemainingLockoutMs() > 0L) {
            return
        }

        val pin = currentInput.toString()
        if (pin.length < MIN_PIN_LENGTH) {
            showError(b, context.getString(R.string.pin_err_too_short))
            return
        }

        when (mode) {
            Mode.VERIFY -> {
                if (prefs.verifyPin(pin)) {
                    prefs.resetFailedAttempts()
                    dialog?.dismiss()
                    onSuccess()
                } else {
                    val attempts = prefs.recordFailedAttempt()
                    currentInput.clear()
                    updateDots(b)
                    val remainingLock = prefs.getRemainingLockoutMs()
                    if (remainingLock > 0L) {
                        startLockoutCountdown(b, remainingLock)
                    } else {
                        val left = LauncherPrefs.MAX_FAILED_ATTEMPTS - attempts
                        showError(b, context.getString(R.string.pin_err_wrong_attempts, left))
                    }
                }
            }

            Mode.SETUP, Mode.CHANGE -> {
                if (!isConfirmStep) {
                    firstStepPin = pin
                    isConfirmStep = true
                    currentInput.clear()
                    b.tvPinSubtitle.text = context.getString(R.string.pin_confirm_subtitle)
                    b.tvPinError.visibility = View.GONE
                    updateDots(b)
                } else {
                    if (pin == firstStepPin) {
                        prefs.savePin(pin)
                        dialog?.dismiss()
                        onSuccess()
                    } else {
                        firstStepPin = null
                        isConfirmStep = false
                        currentInput.clear()
                        b.tvPinSubtitle.text = context.getString(R.string.pin_setup_subtitle)
                        updateDots(b)
                        showError(b, context.getString(R.string.pin_err_mismatch))
                    }
                }
            }
        }
    }

    private fun checkLockoutState(b: DialogPinGateBinding) {
        val remaining = prefs.getRemainingLockoutMs()
        if (remaining > 0L) {
            startLockoutCountdown(b, remaining)
        } else {
            setKeypadEnabled(b, true)
        }
    }

    private fun startLockoutCountdown(b: DialogPinGateBinding, durationMs: Long) {
        lockoutTimer?.cancel()
        setKeypadEnabled(b, false)
        b.tvPinError.visibility = View.VISIBLE

        lockoutTimer = object : CountDownTimer(durationMs, 500L) {
            override fun onTick(millisUntilFinished: Long) {
                val secs = ((millisUntilFinished + 999L) / 1000L).toInt().coerceAtLeast(1)
                b.tvPinError.text = context.getString(R.string.pin_err_locked_seconds, secs)
            }

            override fun onFinish() {
                prefs.resetFailedAttempts()
                b.tvPinError.visibility = View.GONE
                setKeypadEnabled(b, true)
            }
        }.start()
    }

    private fun setKeypadEnabled(b: DialogPinGateBinding, enabled: Boolean) {
        getDigitButtons(b).forEach { it.isEnabled = enabled }
        b.btnKeyBackspace.isEnabled = enabled
        b.btnKeyOk.isEnabled = enabled
        val alpha = if (enabled) 1.0f else 0.4f
        b.keypadGrid.alpha = alpha
    }

    private fun updateDots(b: DialogPinGateBinding) {
        val dots = listOf(b.dot1, b.dot2, b.dot3, b.dot4, b.dot5, b.dot6)
        val count = currentInput.length
        dots.forEachIndexed { index, view ->
            view.setBackgroundResource(
                if (index < count) R.drawable.bg_pin_dot_filled else R.drawable.bg_pin_dot_empty
            )
        }
    }

    private fun showError(b: DialogPinGateBinding, msg: String) {
        b.tvPinError.text = msg
        b.tvPinError.visibility = View.VISIBLE
        val shake = TranslateAnimation(-12f, 12f, 0f, 0f).apply {
            duration = 55L
            repeatCount = 4
            repeatMode = TranslateAnimation.REVERSE
        }
        b.dotsContainer.startAnimation(shake)
    }

    private fun getDigitButtons(b: DialogPinGateBinding): List<Button> {
        return listOf(
            b.btnKey0, b.btnKey1, b.btnKey2, b.btnKey3, b.btnKey4,
            b.btnKey5, b.btnKey6, b.btnKey7, b.btnKey8, b.btnKey9
        )
    }

    companion object {
        private const val MIN_PIN_LENGTH = 4
        private const val MAX_PIN_LENGTH = 6
    }
}
