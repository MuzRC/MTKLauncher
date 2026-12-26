package com.muzrc.mtklauncher.security

import android.content.Context
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

object BreakSoundPlayer {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastPlayedBreakEndMillis: Long = -1L

    @Volatile
    private var lastPlayedWallClockMillis: Long = 0L

    fun playOnceForBreak(context: Context, breakEndMillis: Long) {
        val now = System.currentTimeMillis()
        if (breakEndMillis > 0L && lastPlayedBreakEndMillis == breakEndMillis) {
            return
        }
        if (now - lastPlayedWallClockMillis < 4_000L) {
            return
        }
        lastPlayedBreakEndMillis = breakEndMillis
        lastPlayedWallClockMillis = now
        playShortAlert(context)
    }

    fun playTestSound(context: Context) {
        playShortAlert(context)
    }

    private fun playShortAlert(context: Context) {
        val appCtx = context.applicationContext
        try {
            val toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            val started = toneGen.startTone(ToneGenerator.TONE_PROP_BEEP2, 420)
            if (started) {
                mainHandler.postDelayed({
                    try {
                        toneGen.release()
                    } catch (_: Exception) {
                    }
                }, 700L)
                return
            } else {
                toneGen.release()
            }
        } catch (_: Exception) {
        }

        // Sandaran: bunyi notifikasi lalai sistem jika ToneGenerator tidak tersedia
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) ?: return
            val ringtone = RingtoneManager.getRingtone(appCtx, uri) ?: return
            ringtone.play()
            mainHandler.postDelayed({
                try {
                    if (ringtone.isPlaying) {
                        ringtone.stop()
                    }
                } catch (_: Exception) {
                }
            }, 1_500L)
        } catch (_: Exception) {
        }
    }
}
