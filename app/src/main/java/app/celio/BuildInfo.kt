package app.celio

import android.content.Context

object BuildInfo {
    @Suppress("DEPRECATION")
    fun versionCode(context: Context) = context.packageManager.getPackageInfo(context.packageName, 0).versionCode
    fun versionName(context: Context) = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
}
