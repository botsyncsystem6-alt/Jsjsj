package com.visionoverlay.detector

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log

/**
 * Guarda no próprio aparelho por que a detecção parou, para mostrar na tela do
 * app. Sem internet e sem precisar de logcat.
 */
object Diary {
    private fun prefs(c: Context) = c.getSharedPreferences("diario", Context.MODE_PRIVATE)

    /**
     * Começa uma sessão. Devolve true se este [mode] já derrubou o app enquanto
     * carregava ou na primeira análise: aí é melhor usar o modo rápido.
     */
    fun started(c: Context, mode: Int): Boolean {
        val p = prefs(c)
        val version = c.packageManager.getPackageInfo(c.packageName, 0).versionName
        val died = p.getBoolean("running", false) && p.getInt("mode", -1) == mode &&
            p.getString("step", "") in EARLY_STEPS
        val key = "unsafe_${version}_$mode"
        val unsafe = died || p.getBoolean(key, false)
        p.edit().clear()
            .putBoolean("running", true)
            .putInt("mode", mode)
            .putBoolean(key, unsafe)
            .putLong("since", System.currentTimeMillis())
            .commit()
        return unsafe
    }

    const val LOADING = "carregando o modelo"
    const val FIRST = "primeira análise em andamento"
    private val EARLY_STEPS = listOf(LOADING, FIRST)

    fun stopped(c: Context, reason: String) {
        prefs(c).edit().putBoolean("running", false).putString("reason", reason).commit()
    }

    /** Só o primeiro erro de cada sessão: é o que explica os seguintes. */
    fun error(c: Context, where: String, e: Throwable) {
        if (prefs(c).contains("error")) return
        val trace = Log.getStackTraceString(e).lines().take(25).joinToString("\n")
        prefs(c).edit().putString("error", "$where: $e\n$trace").commit()
    }

    /** Até onde a sessão chegou; gravado na hora, caso o processo morra. */
    fun step(c: Context, text: String) {
        prefs(c).edit().putString("step", text).commit()
    }

    fun stats(c: Context, text: String) {
        prefs(c).edit().putString("stats", text).apply()
    }

    fun note(c: Context, text: String) {
        prefs(c).edit().putString("note", text).commit()
    }

    /** Texto sobre a última sessão, ou null se não há o que contar. */
    fun report(c: Context): String? {
        val p = prefs(c)
        val since = p.getLong("since", 0L)
        val reason = p.getString("reason", null)
        if (since == 0L && reason == null) return null
        val version = c.packageManager.getPackageInfo(c.packageName, 0).versionName
        val lines = ArrayList<String>()
        lines.add("v$version · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}")
        lines.add("Parou porque: " + (reason ?: "o processo do app foi encerrado sem aviso"))
        p.getString("step", null)?.let { lines.add("Etapa: $it") }
        p.getString("stats", null)?.let { lines.add(it) }
        p.getString("note", null)?.let { lines.add(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) exit(c, since)?.let { lines.add(it) }
        p.getString("error", null)?.let { lines.add(it) }
        return lines.joinToString("\n")
    }

    /** O que o próprio Android registrou sobre a morte do processo. */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun exit(c: Context, since: Long): String? {
        val manager = c.getSystemService(ActivityManager::class.java)
        val info = manager.getHistoricalProcessExitReasons(c.packageName, 0, 1).firstOrNull()
            ?: return null
        if (info.timestamp < since) return null
        val name = when (info.reason) {
            ApplicationExitInfo.REASON_CRASH -> "travamento do app"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "travamento nativo"
            ApplicationExitInfo.REASON_ANR -> "app sem responder"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "falta de memória"
            ApplicationExitInfo.REASON_SIGNALED -> "morto pelo sistema"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "consumo excessivo"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "fechado pelo usuário ou pelo sistema"
            else -> "outro"
        }
        return "Android registrou: $name (código ${info.reason}) ${info.description ?: ""}"
    }
}
