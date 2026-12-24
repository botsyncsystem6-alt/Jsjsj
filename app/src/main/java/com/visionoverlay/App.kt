package com.visionoverlay

import android.app.Application
import com.visionoverlay.detector.Diary

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Anota o travamento antes de o Android fechar o processo.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            Diary.error(this, "Travou em ${thread.name}", e)
            previous?.uncaughtException(thread, e)
        }
    }
}
