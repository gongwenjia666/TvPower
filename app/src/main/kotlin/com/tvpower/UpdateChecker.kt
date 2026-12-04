package com.tvpower

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 启动时检查 GitHub Release，有新版本就弹框提示、应用内下载、再拉起系统安装。
 *
 * 只用系统自带的 HttpURLConnection + org.json，不引第三方库，包体只增加几十 KB。
 */
object UpdateChecker {

    private const val OWNER = "gongwenjia666"
    private const val REPO = "TvPower"
    private const val API = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"

    // 国内直连 GitHub 慢，先走加速镜像，失败再回源直连
    private const val MIRROR_PREFIX = "https://ghfast.top/"

    private val ui = Handler(Looper.getMainLooper())

    /** 启动时调用：后台拉版本信息，有新版才弹窗。 */
    fun checkOnStart(activity: Activity) {
        Thread {
            // 上一次更新留下的安装包先清掉，避免缓存里越攒越多
            purgeOldDownloads(activity)
            val release = runCatching { fetchLatest() }.getOrNull() ?: return@Thread
            val latest = release.tag.substringBefore('-')
            if (!isNewer(latest, currentVersion(activity))) return@Thread
            val apkAsset = release.apkName ?: return@Thread
            ui.post { showDialog(activity, latest, release.apkSize, release.apkUrl, apkAsset) }
        }.start()
    }

    private fun currentVersion(activity: Activity): String = runCatching {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "0"
    }.getOrDefault("0")

    /** 清掉更新器自己下载过的安装包（只碰 cacheDir 下的 .apk，不动别的缓存）。 */
    private fun purgeOldDownloads(activity: Activity) {
        runCatching {
            activity.cacheDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".apk", ignoreCase = true)) f.delete()
            }
        }
    }

    private data class Release(
        val tag: String,
        val apkName: String?,
        val apkUrl: String?,
        val apkSize: Long
    )

    private fun fetchLatest(): Release {
        val conn = (URL(API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "TvPower-UpdateChecker")
        }
        try {
            if (conn.responseCode != 200) throw IllegalIOException("HTTP ${conn.responseCode}")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name")
            val assets = json.optJSONArray("assets")
            var name: String? = null
            var url: String? = null
            var size = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val n = a.optString("name")
                    if (n.endsWith(".apk", ignoreCase = true)) {
                        name = n
                        url = a.optString("browser_download_url")
                        size = a.optLong("size")
                        break
                    }
                }
            }
            return Release(tag, name, url, size)
        } finally {
            conn.disconnect()
        }
    }

    private class IllegalIOException(msg: String) : Exception(msg)

    /** "v2026.12.03_1" 拆成 [2026,12,3,1] 逐段比大小。 */
    private fun versionParts(v: String): List<Int> =
        v.removePrefix("v").replace('_', '.').split('.')
            .map { seg -> seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

    private fun isNewer(latest: String, current: String): Boolean {
        val a = versionParts(latest)
        val b = versionParts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun showDialog(
        activity: Activity,
        latest: String,
        size: Long,
        url: String?,
        fileName: String
    ) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_update, null)
        // 用裸 Dialog 而不是 AlertDialog：AlertDialog 自带内边距和底色，
        // 会把自绘面板挤小、看起来不居中
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(view)
        dialog.setCanceledOnTouchOutside(true)

        // 面板尺寸和电源菜单同一套黄金比例
        val dm: DisplayMetrics = activity.resources.displayMetrics
        val h = (330f * dm.density).toInt()
        val w = (h / 1.618f).toInt()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setLayout(w, h)
        }

        val title = view.findViewById<TextView>(R.id.updateTitle)
        val detail = view.findViewById<TextView>(R.id.updateDetail)
        val bar = view.findViewById<ProgressBar>(R.id.updateProgress)
        val btnGo = view.findViewById<Button>(R.id.btnUpdateNow)
        val btnLater = view.findViewById<Button>(R.id.btnUpdateLater)

        title.text = activity.getString(R.string.update_title, latest)
        detail.text = activity.getString(
            R.string.update_detail,
            currentVersion(activity),
            latest,
            if (size > 0) String.format("%.1f MB", size / 1048576.0) else activity.getString(R.string.update_size_unknown)
        )

        btnLater.setOnClickListener { dialog.dismiss() }
        btnGo.setOnClickListener {
            btnGo.isEnabled = false
            btnLater.isEnabled = false
            bar.visibility = View.VISIBLE
            detail.text = activity.getString(R.string.update_downloading, 0)
            downloadAndInstall(activity, url, fileName, bar, detail, dialog)
        }

        dialog.show()
        btnGo.requestFocus()
    }

    private fun downloadAndInstall(
        activity: Activity,
        url: String?,
        fileName: String,
        bar: ProgressBar,
        detail: TextView,
        dialog: Dialog
    ) {
        val target = File(activity.cacheDir, fileName)
        Thread {
            val candidates = buildList {
                if (url != null) {
                    add(MIRROR_PREFIX + url)
                    add(url)
                }
            }
            var ok = false
            for (candidate in candidates) {
                if (runCatching { download(candidate, target, bar, detail, activity, dialog) }.getOrDefault(false)) {
                    ok = true
                    break
                }
            }
            ui.post {
                if (!ok) {
                    target.delete()   // 下载失败不留半截文件
                    dialog.dismiss()
                    toast(activity, activity.getString(R.string.update_failed))
                    return@post
                }
                install(activity, target)
                dialog.dismiss()
            }
        }.start()
    }

    private fun download(
        url: String,
        target: File,
        bar: ProgressBar,
        detail: TextView,
        activity: Activity,
        dialog: Dialog
    ): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 15000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "TvPower-UpdateChecker")
            }
            if (conn.responseCode !in 200..299) return false
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: -1L
            bar.progress = 0
            conn.inputStream.use { input ->
                FileOutputStream(target).use { out ->
                    val buf = ByteArray(8192)
                    var read: Int
                    var done = 0L
                    var lastPct = -1
                    while (input.read(buf).also { read = it } != -1) {
                        out.write(buf, 0, read)
                        done += read
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                ui.post {
                                    if (!dialog.isShowing) return@post
                                    bar.progress = pct
                                    detail.text = activity.getString(R.string.update_downloading, pct)
                                }
                            }
                        }
                    }
                }
            }
            target.length() > 1024
        } catch (e: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun install(activity: Activity, apk: File) {
        // 安卓 8 起需要「允许安装未知来源」，没授权就先跳设置页
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            toast(activity, activity.getString(R.string.update_need_permission))
            runCatching {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                )
            }
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { activity.startActivity(intent) }
            .onFailure { toast(activity, activity.getString(R.string.update_failed)) }
    }

    private fun toast(context: Context, text: String) {
        android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
    }
}
