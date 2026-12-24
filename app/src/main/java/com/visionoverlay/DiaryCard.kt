package com.visionoverlay

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import com.visionoverlay.detector.Diary

/** Cartão "por que parou" da tela principal. */
object DiaryCard {
    fun show(activity: Activity, running: Boolean) {
        val card = activity.findViewById<View>(R.id.diaryCard)
        val report = if (running) null else Diary.report(activity)
        card.visibility = if (report == null) View.GONE else View.VISIBLE
        if (report == null) return
        activity.findViewById<TextView>(R.id.diaryText).text = report
        activity.findViewById<Button>(R.id.diaryCopyButton).setOnClickListener {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Vision Overlay", report))
            Toast.makeText(activity, R.string.diary_copied, Toast.LENGTH_SHORT).show()
        }
        activity.findViewById<Button>(R.id.appSettingsButton).setOnClickListener {
            activity.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${activity.packageName}")
                )
            )
        }
    }
}
