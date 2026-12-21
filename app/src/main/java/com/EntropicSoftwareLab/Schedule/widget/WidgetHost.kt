package com.EntropicSoftwareLab.Schedule.widget

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

private val SLOW_HOSTS = setOf("com.mi.android.globallauncher", "com.miui.home")

/**
 * Whether the default launcher is Xiaomi's, which is slow to take a widget push.
 *
 * HyperOS 4's launcher re-renders widgets through a Flutter translation layer at about 3 ms a view
 * (measured on a POCO F7, com.mi.android.globallauncher, 2026-12-20), so a push of the month
 * widget's ~1,200 views lags the home screen for seconds. com.miui.home is included unverified; at
 * worst it loses the bare-grid frame.
 */
internal fun isSlowWidgetHost(context: Context): Boolean = try {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val home = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
    home?.activityInfo?.packageName in SLOW_HOSTS
} catch (e: Exception) {
    false
}
