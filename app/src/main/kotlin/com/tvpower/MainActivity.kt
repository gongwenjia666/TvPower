package com.tvpower

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.DataOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var btnReboot: Button
    private lateinit var btnShutdown: Button
    private lateinit var btnSleep: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 代码层双保险：主题若被某些 ROM 覆盖成不透明，这里再强制把窗口背景清成透明
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        // 和「音量放大」一样：点弹窗外面的空白处直接关闭
        setFinishOnTouchOutside(true)

        setContentView(R.layout.activity_main)

        // 弹窗宽度：横屏（电视）按屏宽 42%，上限 420dp；窄屏按 82%。
        // 电脑上之所以要夹一个上限，是因为 4K 电视的 displayMetrics 很宽，
        // 系统默认会让 Dialog 占屏 65%，按钮会被拉成一条长条
        val dm: DisplayMetrics = resources.displayMetrics
        val landscape = dm.widthPixels > dm.heightPixels
        val maxPx = 420f * dm.density
        val ratioPx = if (landscape) dm.widthPixels * 0.42f else dm.widthPixels * 0.82f
        val dialogWidth = minOf(ratioPx, maxPx).toInt()
        val dialogHeight = (340f * dm.density).toInt()
        // 宽高都按内容给定，再显式居中：只给宽度、高度交给 WRAP_CONTENT 时，
        // 窗口和布局尺寸对不上，面板会被挤到窗口左上角，看起来就是偏左上
        window.setGravity(Gravity.CENTER)
        window.setLayout(dialogWidth, dialogHeight)

        btnReboot = findViewById(R.id.btnReboot)
        btnShutdown = findViewById(R.id.btnShutdown)
        btnSleep = findViewById(R.id.btnSleep)

        // 重启：直接执行 reboot，不再弹二次确认
        btnReboot.setOnClickListener {
            val ok = execRootCmd("reboot")
            if (!ok) toast(getString(R.string.toast_no_root))
        }

        // 关机：直接执行 reboot -p（部分海思固件可改用 poweroff）
        btnShutdown.setOnClickListener {
            val ok = execRootCmd("reboot -p")
            if (!ok) toast(getString(R.string.toast_no_root))
        }

        // 睡眠：模拟电源键息屏，可逆，不弹确认
        btnSleep.setOnClickListener {
            val ok = execRootCmd("input keyevent KEYCODE_POWER")
            if (!ok) toast(getString(R.string.toast_no_root))
        }

        // 兜底：进入界面把焦点给到最上面的“关机”，与布局里的 requestFocus 保持一致
        btnShutdown.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        // 回到界面时恢复绘制（onPause 里把它隐藏过）
        window.decorView.visibility = View.VISIBLE
    }

    override fun onPause() {
        super.onPause()
        // 一离开界面立即抹掉内容：即便某些 ROM 的退出动画拖尾，也不会留下按钮残影
        window.decorView.visibility = View.GONE
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        // 先隐藏再收尾，保证返回键退出时按钮立刻消失，不跟随窗口做淡出
        window.decorView.visibility = View.GONE
        super.onBackPressed()
        overridePendingTransition(0, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
    }

    /**
     * 通过 su 执行 root shell 命令。
     * @return true 表示 su 进程已拉起；false 表示没有 ROOT 或执行异常。
     */
    private fun execRootCmd(cmd: String): Boolean {
        return try {
            val su = Runtime.getRuntime().exec("su")
            DataOutputStream(su.outputStream).use { os ->
                os.writeBytes("$cmd\n")
                os.flush()
            }
            su.waitFor()
            true
        } catch (e: Exception) {
            toast(getString(R.string.toast_no_root))
            false
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }
}
