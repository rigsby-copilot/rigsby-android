package com.rigsby.operator.apps

import android.content.Context
import android.content.Intent
import com.rigsby.operator.models.ApiException
import org.json.JSONArray
import org.json.JSONObject

object AppLauncher {

    fun list(context: Context): JSONObject {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val apps = pm.queryIntentActivities(intent, 0)
            .distinctBy { it.activityInfo.packageName }
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .sortedBy { it.second.lowercase() }
        val array = JSONArray()
        apps.forEach { (pkg, label) -> array.put(JSONObject().put("package", pkg).put("label", label)) }
        return JSONObject().put("apps", array)
    }

    /** [launcher] should be the accessibility service when available: it may start activities from the background. */
    fun launch(context: Context, launcher: Context, packageName: String): JSONObject {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: throw ApiException("app_not_found", "No launchable app with package '$packageName'")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            launcher.startActivity(intent)
        } catch (e: Exception) {
            throw ApiException("launch_failed", "Could not launch '$packageName': ${e.message}")
        }
        return JSONObject().put("package", packageName)
    }
}
