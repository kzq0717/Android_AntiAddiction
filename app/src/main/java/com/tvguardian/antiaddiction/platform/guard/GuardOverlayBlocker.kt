package com.tvguardian.antiaddiction.platform.guard

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.tvguardian.antiaddiction.R

/**
 * Full-screen TV-remote-friendly WindowManager shield used when a blocked app resists startActivity()
 * on domestic smart TVs (requires SYSTEM_ALERT_WINDOW). Automatically removed as soon as MainActivity resumes.
 */
class GuardOverlayBlocker(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    @Volatile
    private var overlayView: View? = null
    private var subtitleView: TextView? = null

    fun show(
        reasonCode: String,
        onReturnToStudy: () -> Unit,
        onParentUnlock: () -> Unit
    ) {
        if (!TvPermissionHelper.canDrawOverlays(context) || windowManager == null) return

        mainHandler.post {
            val message = reasonToDisplayText(reasonCode)
            val existing = overlayView
            if (existing != null) {
                subtitleView?.text = message
                return@post
            }

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(ContextCompat.getColor(context, R.color.tv_canvas))
                setPadding(96, 64, 96, 64)
                isFocusableInTouchMode = true
                setOnKeyListener { _, keyCode, event ->
                    event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_BACK
                }
            }

            val titleTv = TextView(context).apply {
                text = "TV Guardian 防沉迷守护中"
                textSize = 30f
                setTextColor(ContextCompat.getColor(context, R.color.tv_text_primary))
                gravity = Gravity.CENTER
            }

            val bodyTv = TextView(context).apply {
                text = message
                textSize = 20f
                setTextColor(ContextCompat.getColor(context, R.color.tv_text_muted))
                gravity = Gravity.CENTER
                setPadding(0, 24, 0, 36)
            }
            subtitleView = bodyTv

            val buttonRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }

            val btnStudy = Button(context).apply {
                text = "返回答题解锁"
                textSize = 20f
                isFocusable = true
                setBackgroundResource(R.drawable.tv_primary_cta)
                setTextColor(ContextCompat.getColor(context, R.color.tv_text_primary))
                setPadding(40, 20, 40, 20)
                setOnClickListener {
                    dismiss()
                    onReturnToStudy()
                }
            }

            val btnParent = Button(context).apply {
                text = "家长密码管理"
                textSize = 18f
                isFocusable = true
                setBackgroundResource(R.drawable.tv_focus_card)
                setTextColor(ContextCompat.getColor(context, R.color.tv_accent))
                setPadding(36, 20, 36, 20)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = 28
                }
                layoutParams = lp
                setOnClickListener {
                    dismiss()
                    onParentUnlock()
                }
            }

            buttonRow.addView(btnStudy)
            buttonRow.addView(btnParent)
            root.addView(titleTv)
            root.addView(bodyTv)
            root.addView(buttonRow)

            val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                windowType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            try {
                windowManager.addView(root, params)
                overlayView = root
                btnStudy.requestFocus()
            } catch (_: Throwable) {
                overlayView = null
                subtitleView = null
            }
        }
    }

    fun dismiss() {
        mainHandler.post {
            val view = overlayView ?: return@post
            overlayView = null
            subtitleView = null
            try {
                windowManager?.removeViewImmediate(view)
            } catch (_: Throwable) {
                // Ignore if already detached
            }
        }
    }

    private fun reasonToDisplayText(reasonCode: String): String = when (reasonCode) {
        "SATURDAY_REVIEW_GATE" -> "周六错题复盘尚未完成，请先返回完成错题复盘后再看电视。"
        "SETTINGS_PROTECTED" -> "系统设置已受家长密码保护，如需调整请验证家长密码。"
        "UNAUTHORIZED_APP" -> "当前应用未通过 TV Guardian 授权打开，请返回选择已解锁的应用。"
        "OEM_HOME_GUARD" -> "当前剩余观看时间为 0，已拦截原厂桌面，请先答题获取时长。"
        else -> "当前观看时长已用完（或尚未答题解锁），请返回答题获取观看时间。"
    }
}
