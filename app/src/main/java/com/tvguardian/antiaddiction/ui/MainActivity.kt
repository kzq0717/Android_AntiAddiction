package com.tvguardian.antiaddiction.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.room.withTransaction
import com.tvguardian.antiaddiction.R
import com.tvguardian.antiaddiction.TvGuardianApp
import com.tvguardian.antiaddiction.data.content.ContentOption
import com.tvguardian.antiaddiction.data.content.ContentQuestion
import com.tvguardian.antiaddiction.data.local.QuizSessionEntity
import com.tvguardian.antiaddiction.data.local.QuizSessionQuestionEntity
import com.tvguardian.antiaddiction.data.local.TimeLedgerEntity
import com.tvguardian.antiaddiction.data.local.WatchSessionEntity
import com.tvguardian.antiaddiction.domain.policy.AppPolicy
import com.tvguardian.antiaddiction.domain.policy.HomeRouter
import com.tvguardian.antiaddiction.domain.policy.LedgerEventType
import com.tvguardian.antiaddiction.domain.policy.SubjectCode
import com.tvguardian.antiaddiction.domain.policy.TimeAccountCalculator
import com.tvguardian.antiaddiction.domain.policy.WeekKeyCalculator
import com.tvguardian.antiaddiction.nativebridge.NativeQuizBridge
import com.tvguardian.antiaddiction.nativebridge.NativeRoundResult
import com.tvguardian.antiaddiction.platform.alarm.WatchAlarmScheduler
import com.tvguardian.antiaddiction.platform.audio.QuizSoundEffect
import com.tvguardian.antiaddiction.platform.audio.TvAudioPlayer
import com.tvguardian.antiaddiction.platform.boot.SystemHomeExitHelper
import com.tvguardian.antiaddiction.platform.capability.DeviceCapabilitySnapshot
import com.tvguardian.antiaddiction.platform.guard.GuardReadinessSnapshot
import com.tvguardian.antiaddiction.platform.guard.GuardRuntimeState
import com.tvguardian.antiaddiction.platform.guard.TvGuardService
import com.tvguardian.antiaddiction.platform.guard.TvPermissionHelper
import com.tvguardian.antiaddiction.platform.input.RemoteKeyDebouncer
import com.tvguardian.antiaddiction.platform.kiosk.KioskPolicyController
import com.tvguardian.antiaddiction.platform.packagecatalog.TvAppCatalog
import com.tvguardian.antiaddiction.platform.packagecatalog.TvAppInfo
import com.tvguardian.antiaddiction.security.pin.PinVerifyResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var app: TvGuardianApp
    private lateinit var audioPlayer: TvAudioPlayer
    private lateinit var alarmScheduler: WatchAlarmScheduler
    private lateinit var appCatalog: TvAppCatalog
    private lateinit var kioskController: KioskPolicyController
    private val keyDebouncer = RemoteKeyDebouncer()

    private enum class ParentPinMode {
        SETUP_FIRST,
        SETUP_CONFIRM,
        VERIFY,
        CHANGE_NEW,
        CHANGE_CONFIRM
    }

    private enum class PinSuccessTarget {
        PARENT_MENU,
        SETUP_WIZARD
    }

    private lateinit var tvStatusHeader: TextView
    private lateinit var tvModeSummary: TextView
    private lateinit var panelHome: LinearLayout
    private lateinit var panelQuiz: LinearLayout
    private lateinit var panelApps: LinearLayout
    private lateinit var panelParentPin: LinearLayout
    private lateinit var panelParentMenu: ScrollView
    private lateinit var panelSetupWizard: ScrollView

    private lateinit var tvHomeDetails: TextView
    private lateinit var btnStartQuiz: Button
    private lateinit var btnOpenApps: Button
    private lateinit var btnSubjectCycle: Button
    private lateinit var btnGradeCycle: Button
    private lateinit var btnParentControls: Button
    private lateinit var btnSetupBanner: Button

    private lateinit var tvQuestionProgress: TextView
    private lateinit var tvCountdown: TextView
    private lateinit var tvQuestionStem: TextView
    private lateinit var tvQuizFeedback: TextView
    private lateinit var btnReplayAudio: Button
    private lateinit var optionButtons: List<Button>

    private lateinit var tvAppsHeader: TextView
    private lateinit var appsContainer: LinearLayout
    private lateinit var btnBackHome: Button

    private lateinit var tvPinTitle: TextView
    private lateinit var tvPinDots: TextView
    private lateinit var tvPinMessage: TextView
    private lateinit var pinDigitButtons: Map<Int, Button>
    private lateinit var btnPinDel: Button
    private lateinit var btnPinCancel: Button

    private lateinit var tvParentMenuStatus: TextView
    private lateinit var btnParentExitApp: Button
    private lateinit var btnParentToggleGuard: Button
    private lateinit var btnParentSetupWizard: Button
    private lateinit var btnParentSuperMode: Button
    private lateinit var btnParentToggleAutostart: Button
    private lateinit var btnParentToggleOemHome: Button
    private lateinit var btnParentToggleSettingsLock: Button
    private lateinit var btnParentDefaultHome: Button
    private lateinit var btnParentChangePin: Button
    private lateinit var btnParentClose: Button

    private lateinit var tvWizardSummary: TextView
    private lateinit var btnWizOverlay: Button
    private lateinit var btnWizUsage: Button
    private lateinit var btnWizAccessibility: Button
    private lateinit var btnWizAutostart: Button
    private lateinit var btnWizDefaultHome: Button
    private lateinit var btnWizExactAlarm: Button
    private lateinit var btnWizRefresh: Button
    private lateinit var btnWizBack: Button

    private var selectedSubject: SubjectCode = SubjectCode.ENGLISH
    private var selectedGrade: Int = 7
    private var activeSessionId: Long? = null
    private var sessionQuestions: List<QuizSessionQuestionEntity> = emptyList()
    private var currentQuestionIndex: Int = 0
    private var currentLoadedQuestion: ContentQuestion? = null
    private var currentOrderedOptions: List<ContentOption> = emptyList()
    private var questionDeadlineElapsedMs: Long = 0L
    private var answerLocked: Boolean = false
    private var lastTickSecond: Int = -1
    private var timerJob: Job? = null

    private var pinMode: ParentPinMode = ParentPinMode.VERIFY
    private var pinSuccessTarget: PinSuccessTarget = PinSuccessTarget.PARENT_MENU
    private var wizardReturnToParentMenu: Boolean = false
    private val pinBuffer = StringBuilder()
    private var pendingNewPin: String = ""
    private var pinBusy: Boolean = false

    private val screenEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON || intent.action == Intent.ACTION_SCREEN_OFF) {
                app.pinManager.clearSuperMode()
                refreshHomeState()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        app = application as TvGuardianApp
        audioPlayer = TvAudioPlayer(this)
        alarmScheduler = WatchAlarmScheduler(this)
        appCatalog = TvAppCatalog(this)
        kioskController = KioskPolicyController(this)

        // Manually opening TV Guardian clears any previous temporary exit flag.
        app.bootPreferences.clearTransientExit()

        bindViews()
        wireActions()
        registerBackGuard()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(this, screenEventReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        bootstrap()
        handleIncomingIntent(intent)
    }

    private fun registerBackGuard() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    panelSetupWizard.visibility == View.VISIBLE -> {
                        if (wizardReturnToParentMenu && app.bootPreferences.hasParentPin()) {
                            openParentMenu()
                        } else {
                            showPanel(panelHome)
                            btnStartQuiz.requestFocus()
                            refreshHomeState()
                        }
                    }
                    panelParentPin.visibility == View.VISIBLE || panelParentMenu.visibility == View.VISIBLE -> {
                        showPanel(panelHome)
                        btnStartQuiz.requestFocus()
                        refreshHomeState()
                    }
                    panelApps.visibility == View.VISIBLE -> {
                        showPanel(panelHome)
                        btnStartQuiz.requestFocus()
                        refreshHomeState()
                    }
                    panelQuiz.visibility == View.VISIBLE -> {
                        timerJob?.cancel()
                        showPanel(panelHome)
                        btnStartQuiz.requestFocus()
                        refreshHomeState()
                    }
                    panelHome.visibility == View.VISIBLE -> {
                        // Prevent kids from casually bypassing anti-addiction with BACK; direct parents to PIN exit.
                        tvModeSummary.text = getString(R.string.back_blocked_hint)
                        btnParentControls.requestFocus()
                    }
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Returning to HOME clears temporary Super Mode and temporary settings bypass.
        app.pinManager.clearSuperMode()
        app.bootPreferences.clearTransientExit()
        GuardRuntimeState.clearSettingsBypass()
        handleIncomingIntent(intent)
        refreshHomeState()
    }

    override fun onResume() {
        super.onResume()
        GuardRuntimeState.isMainActivityForeground = true
        TvGuardService.dismissOverlay(this)
        ensureGuardServiceIfArmed()
        when {
            panelSetupWizard.visibility == View.VISIBLE -> refreshWizardStatus()
            panelParentMenu.visibility == View.VISIBLE -> refreshParentMenuStatus()
            panelHome.visibility == View.VISIBLE -> refreshHomeState()
        }
    }

    override fun onPause() {
        GuardRuntimeState.isMainActivityForeground = false
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        GuardRuntimeState.isMainActivityForeground = false
        timerJob?.cancel()
        audioPlayer.release()
        try {
            unregisterReceiver(screenEventReceiver)
        } catch (_: IllegalArgumentException) {
            // already unregistered
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val isDirectional = event.keyCode in setOf(
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT
            )
            if (!keyDebouncer.shouldAccept(
                    keyCode = event.keyCode,
                    repeatCount = event.repeatCount,
                    isDirectional = isDirectional,
                    nowElapsedMs = SystemClock.elapsedRealtime()
                )
            ) {
                return true
            }

            if (panelParentPin.visibility == View.VISIBLE) {
                val digit = mapNumericKeyCode(event.keyCode)
                if (digit != null) {
                    appendPinDigit(digit)
                    return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_DEL) {
                    deleteLastPinDigit()
                    return true
                }
            }

            if (event.keyCode == KeyEvent.KEYCODE_MENU && panelHome.visibility == View.VISIBLE) {
                openParentPinGate(target = PinSuccessTarget.PARENT_MENU)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun mapNumericKeyCode(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> 0
        KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> 1
        KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> 2
        KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> 3
        KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> 4
        KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> 5
        KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> 6
        KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> 7
        KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> 8
        KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> 9
        else -> null
    }

    private fun bindViews() {
        tvStatusHeader = findViewById(R.id.tv_status_header)
        tvModeSummary = findViewById(R.id.tv_mode_summary)
        panelHome = findViewById(R.id.panel_home)
        panelQuiz = findViewById(R.id.panel_quiz)
        panelApps = findViewById(R.id.panel_apps)
        panelParentPin = findViewById(R.id.panel_parent_pin)
        panelParentMenu = findViewById(R.id.panel_parent_menu)
        panelSetupWizard = findViewById(R.id.panel_setup_wizard)

        tvHomeDetails = findViewById(R.id.tv_home_details)
        btnStartQuiz = findViewById(R.id.btn_start_quiz)
        btnOpenApps = findViewById(R.id.btn_open_apps)
        btnSubjectCycle = findViewById(R.id.btn_subject_cycle)
        btnGradeCycle = findViewById(R.id.btn_grade_cycle)
        btnParentControls = findViewById(R.id.btn_parent_controls)
        btnSetupBanner = findViewById(R.id.btn_setup_banner)

        tvQuestionProgress = findViewById(R.id.tv_question_progress)
        tvCountdown = findViewById(R.id.tv_countdown)
        tvQuestionStem = findViewById(R.id.tv_question_stem)
        tvQuizFeedback = findViewById(R.id.tv_quiz_feedback)
        btnReplayAudio = findViewById(R.id.btn_replay_audio)
        optionButtons = listOf(
            findViewById(R.id.btn_opt_0),
            findViewById(R.id.btn_opt_1),
            findViewById(R.id.btn_opt_2),
            findViewById(R.id.btn_opt_3)
        )

        tvAppsHeader = findViewById(R.id.tv_apps_header)
        appsContainer = findViewById(R.id.apps_container)
        btnBackHome = findViewById(R.id.btn_back_home)

        tvPinTitle = findViewById(R.id.tv_pin_title)
        tvPinDots = findViewById(R.id.tv_pin_dots)
        tvPinMessage = findViewById(R.id.tv_pin_message)
        pinDigitButtons = mapOf(
            0 to findViewById(R.id.btn_pin_0),
            1 to findViewById(R.id.btn_pin_1),
            2 to findViewById(R.id.btn_pin_2),
            3 to findViewById(R.id.btn_pin_3),
            4 to findViewById(R.id.btn_pin_4),
            5 to findViewById(R.id.btn_pin_5),
            6 to findViewById(R.id.btn_pin_6),
            7 to findViewById(R.id.btn_pin_7),
            8 to findViewById(R.id.btn_pin_8),
            9 to findViewById(R.id.btn_pin_9)
        )
        btnPinDel = findViewById(R.id.btn_pin_del)
        btnPinCancel = findViewById(R.id.btn_pin_cancel)

        tvParentMenuStatus = findViewById(R.id.tv_parent_menu_status)
        btnParentExitApp = findViewById(R.id.btn_parent_exit_app)
        btnParentToggleGuard = findViewById(R.id.btn_parent_toggle_guard)
        btnParentSetupWizard = findViewById(R.id.btn_parent_setup_wizard)
        btnParentSuperMode = findViewById(R.id.btn_parent_super_mode)
        btnParentToggleAutostart = findViewById(R.id.btn_parent_toggle_autostart)
        btnParentToggleOemHome = findViewById(R.id.btn_parent_toggle_oem_home)
        btnParentToggleSettingsLock = findViewById(R.id.btn_parent_toggle_settings_lock)
        btnParentDefaultHome = findViewById(R.id.btn_parent_default_home)
        btnParentChangePin = findViewById(R.id.btn_parent_change_pin)
        btnParentClose = findViewById(R.id.btn_parent_close)

        tvWizardSummary = findViewById(R.id.tv_wizard_summary)
        btnWizOverlay = findViewById(R.id.btn_wiz_overlay)
        btnWizUsage = findViewById(R.id.btn_wiz_usage)
        btnWizAccessibility = findViewById(R.id.btn_wiz_accessibility)
        btnWizAutostart = findViewById(R.id.btn_wiz_autostart)
        btnWizDefaultHome = findViewById(R.id.btn_wiz_default_home)
        btnWizExactAlarm = findViewById(R.id.btn_wiz_exact_alarm)
        btnWizRefresh = findViewById(R.id.btn_wiz_refresh)
        btnWizBack = findViewById(R.id.btn_wiz_back)
    }

    private fun wireActions() {
        btnSubjectCycle.setOnClickListener {
            selectedSubject = selectedSubject.next()
            btnSubjectCycle.text = getString(R.string.subject_button_fmt, selectedSubject.displayName)
            btnStartQuiz.text = getString(R.string.start_quiz_subject_fmt, selectedSubject.displayName)
            refreshHomeState()
        }
        btnGradeCycle.setOnClickListener {
            selectedGrade = if (selectedGrade >= 9) 1 else selectedGrade + 1
            btnGradeCycle.text = getString(R.string.grade_button_fmt, selectedGrade)
            refreshHomeState()
        }
        btnStartQuiz.setOnClickListener { startOrResumeQuizRound() }
        btnOpenApps.setOnClickListener { openTvAppLauncher() }
        btnParentControls.setOnClickListener { openParentPinGate(target = PinSuccessTarget.PARENT_MENU) }
        btnSetupBanner.setOnClickListener {
            wizardReturnToParentMenu = false
            openParentPinGate(target = PinSuccessTarget.SETUP_WIZARD)
        }
        btnReplayAudio.setOnClickListener { audioPlayer.replayLastPrompt() }
        btnBackHome.setOnClickListener {
            showPanel(panelHome)
            btnStartQuiz.requestFocus()
            refreshHomeState()
        }
        optionButtons.forEachIndexed { index, button ->
            button.setOnClickListener { submitOption(index) }
        }

        pinDigitButtons.forEach { (digit, btn) ->
            btn.setOnClickListener { appendPinDigit(digit) }
        }
        btnPinDel.setOnClickListener { deleteLastPinDigit() }
        btnPinCancel.setOnClickListener {
            showPanel(panelHome)
            btnStartQuiz.requestFocus()
            refreshHomeState()
        }

        btnParentExitApp.setOnClickListener {
            app.bootPreferences.markTransientExitForCurrentBoot()
            app.pinManager.clearSuperMode()
            TvGuardService.stop(this)
            SystemHomeExitHelper.exitToOriginalTvHome(this, kioskController)
        }
        btnParentToggleGuard.setOnClickListener {
            val nextEnabled = !app.bootPreferences.isGuardEnabled()
            app.bootPreferences.setGuardEnabled(nextEnabled)
            if (nextEnabled) {
                app.bootPreferences.clearTransientExit()
                ensureGuardServiceIfArmed()
            } else {
                TvGuardService.stop(this)
            }
            refreshParentMenuStatus(
                if (nextEnabled) "已开启全局防沉迷守卫：未解锁时将自动拦截视频软件与原厂桌面。"
                else "已暂停防沉迷守卫（重启后也不会自动拦截，直到重新开启）。"
            )
        }
        btnParentSetupWizard.setOnClickListener {
            openSetupWizard(fromParentMenu = true)
        }
        btnParentToggleAutostart.setOnClickListener {
            val nextEnabled = !app.bootPreferences.isAutoStartEnabled()
            app.bootPreferences.setAutoStartEnabled(nextEnabled)
            refreshParentMenuStatus(
                if (nextEnabled) "已开启开机自启动：电视重启后将自动启动 TV Guardian。"
                else "已关闭开机自启动：重启后将只保留后台守卫（若未设默认桌面）。"
            )
        }
        btnParentToggleOemHome.setOnClickListener {
            val nextEnabled = !app.bootPreferences.isInterceptOemHomeEnabled()
            app.bootPreferences.setInterceptOemHomeEnabled(nextEnabled)
            refreshParentMenuStatus(
                if (nextEnabled) "已开启原厂桌面拦截（推荐创维/海尔开启）：孩子按 HOME 退回酷开/海尔桌面时将自动拉回答题页。"
                else "已关闭原厂桌面拦截：仅拦截视频与娱乐应用。"
            )
        }
        btnParentToggleSettingsLock.setOnClickListener {
            val nextEnabled = !app.bootPreferences.isProtectSettingsEnabled()
            app.bootPreferences.setProtectSettingsEnabled(nextEnabled)
            refreshParentMenuStatus(
                if (nextEnabled) "已开启系统设置保护：防止孩子进入系统设置卸载软件或修改时间。"
                else "已关闭系统设置保护：允许直接打开系统设置。"
            )
        }
        btnParentDefaultHome.setOnClickListener {
            GuardRuntimeState.grantSettingsBypass()
            val opened = SystemHomeExitHelper.openDefaultHomeSettings(this)
            if (!opened) {
                refreshParentMenuStatus("当前电视系统隐藏了默认桌面入口，请使用「防沉迷权限体检」开启悬浮窗与无障碍守卫替代。")
            }
        }
        btnParentSuperMode.setOnClickListener {
            app.pinManager.activateSuperMode(SystemClock.elapsedRealtime())
            showPanel(panelHome)
            btnOpenApps.requestFocus()
            refreshHomeState()
        }
        btnParentChangePin.setOnClickListener {
            openParentPinGate(forceChange = true, target = PinSuccessTarget.PARENT_MENU)
        }
        btnParentClose.setOnClickListener {
            showPanel(panelHome)
            btnStartQuiz.requestFocus()
            refreshHomeState()
        }

        // Setup Wizard buttons (each automatically grants 5-min Settings Bypass since it is PIN-gated)
        btnWizOverlay.setOnClickListener {
            val ok = TvPermissionHelper.openOverlaySettings(this)
            if (!ok) {
                refreshWizardStatus("未能打开悬浮窗设置页，请在电视「设置 -> 应用 -> 特殊权限 -> 显示在其他应用上层」开启。")
            }
        }
        btnWizUsage.setOnClickListener {
            val ok = TvPermissionHelper.openUsageStatsSettings(this)
            if (!ok) {
                refreshWizardStatus("未能打开使用情况设置页，请尝试在「设置 -> 安全/隐私」开启，或改用下方「无障碍守卫」。")
            }
        }
        btnWizAccessibility.setOnClickListener {
            val ok = TvPermissionHelper.openAccessibilitySettings(this)
            if (!ok) {
                refreshWizardStatus("未能打开无障碍设置页，请在电视「设置 -> 无障碍/辅助功能」中开启「TV Guardian 防沉迷守卫」。")
            }
        }
        btnWizAutostart.setOnClickListener {
            val ok = TvPermissionHelper.openAutostartAndBatterySettings(this)
            if (!ok) {
                refreshWizardStatus("请在创维酷开/海尔「电视管家 / 权限管理 / 自启动」中允许本软件开机自启与后台保活。")
            }
        }
        btnWizDefaultHome.setOnClickListener {
            GuardRuntimeState.grantSettingsBypass()
            val ok = SystemHomeExitHelper.openDefaultHomeSettings(this)
            if (!ok) {
                refreshWizardStatus("创维/海尔若隐藏了默认桌面切换，只需开启「悬浮窗 + 无障碍守卫 + 拦截原厂桌面」即可达到同等效果。")
            }
        }
        btnWizExactAlarm.setOnClickListener {
            val ok = TvPermissionHelper.openExactAlarmOrNotificationSettings(this)
            if (!ok) {
                refreshWizardStatus("请在系统「应用信息 -> 权限/通知/闹钟与提醒」中允许本软件通知与精确闹钟。")
            }
        }
        btnWizRefresh.setOnClickListener {
            refreshWizardStatus("已刷新最新权限与守卫就绪状态。")
        }
        btnWizBack.setOnClickListener {
            if (wizardReturnToParentMenu && app.bootPreferences.hasParentPin()) {
                openParentMenu()
            } else {
                showPanel(panelHome)
                btnStartQuiz.requestFocus()
                refreshHomeState()
            }
        }
    }

    private fun bootstrap() {
        showPanel(panelHome)
        btnStartQuiz.requestFocus()

        lifecycleScope.launch {
            val contentStatus = withContext(Dispatchers.IO) {
                app.contentRepository.installAndVerify()
            }
            if (tvModeSummary.text.isNullOrBlank()) {
                tvModeSummary.text = contentStatus.message
            }
            btnSubjectCycle.text = getString(R.string.subject_button_fmt, selectedSubject.displayName)
            btnStartQuiz.text = getString(R.string.start_quiz_subject_fmt, selectedSubject.displayName)
            btnGradeCycle.text = getString(R.string.grade_button_fmt, selectedGrade)
            ensureGuardServiceIfArmed()
            refreshHomeState()
        }
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        val reason = incoming.getStringExtra(TvGuardService.EXTRA_GUARD_INTERCEPT_REASON)
        if (!reason.isNullOrBlank()) {
            tvModeSummary.text = when (reason) {
                "WATCH_EXPIRED" -> "本次电视观看时间已到，请继续答题获取新时长。"
                "SATURDAY_REVIEW_GATE" -> "周六错题复盘未完成，请先完成错题复盘。"
                "SETTINGS_PROTECTED" -> "系统设置已受家长密码保护，如需调整请点「家长管理 / 退出」。"
                "OEM_HOME_GUARD" -> "防沉迷守护中：当前可用时间为 0，已拦截原厂桌面。"
                else -> "防沉迷守护中：请先答题获取观看时长后再打开电视应用。"
            }
        }
        if (incoming.getBooleanExtra(TvGuardService.EXTRA_OPEN_PARENT_PIN, false)) {
            openParentPinGate(target = PinSuccessTarget.PARENT_MENU)
        }
    }

    private fun ensureGuardServiceIfArmed() {
        if (app.bootPreferences.isGuardEnabled() &&
            app.bootPreferences.hasParentPin() &&
            !app.bootPreferences.isTransientExitActive()
        ) {
            TvGuardService.ensureStarted(this)
        }
    }

    private fun refreshHomeState() {
        lifecycleScope.launch {
            val snapshot: DeviceCapabilitySnapshot = withContext(Dispatchers.IO) {
                app.capabilityService.inspect()
            }
            val readiness: GuardReadinessSnapshot = withContext(Dispatchers.IO) {
                TvPermissionHelper.inspect(
                    context = this@MainActivity,
                    hasParentPin = app.bootPreferences.hasParentPin(),
                    guardEnabled = app.bootPreferences.isGuardEnabled(),
                    isDefaultHome = snapshot.isDefaultHome
                )
            }
            val nowMs = System.currentTimeMillis()
            val dayKey = WeekKeyCalculator.dayKey(nowMs)
            val weekKey = WeekKeyCalculator.weekKey(nowMs)

            val (balanceSec, mistakeCount, reviewCompletedWeek) = withContext(Dispatchers.IO) {
                val dao = app.userDatabase.ledgerAndWatchDao()
                val activeWatch = dao.findActiveWatchSession()
                if (activeWatch != null && nowMs >= activeWatch.deadlineEpochMs) {
                    dao.updateWatchSessionState(activeWatch.watchId, "EXPIRED")
                    dao.insertLedgerIdempotent(
                        TimeLedgerEntity(
                            eventType = LedgerEventType.WATCH_CONSUMPTION.name,
                            deltaSeconds = -activeWatch.initialSeconds,
                            sourceId = "watch:${activeWatch.watchId}",
                            eventAtEpochMs = nowMs,
                            dayKey = dayKey
                        )
                    )
                }
                val bal = maxOf(0, dao.sumDayBalance(dayKey))
                val mistakes = app.userDatabase.mistakeDao().countMistakes()
                val reviewRun = dao.findReviewRun(weekKey)
                Triple(bal, mistakes, if (reviewRun?.state == "COMPLETED") weekKey else null)
            }

            val superMode = app.pinManager.isSuperModeActive()
            val saturdayGate = WeekKeyCalculator.isSaturdayReviewRequired(
                epochMs = nowMs,
                mistakeCount = mistakeCount,
                lastCompletedWeekKey = reviewCompletedWeek
            )
            HomeRouter.resolve(
                superModeActive = superMode,
                saturdayReviewRequired = saturdayGate,
                mistakeCount = mistakeCount,
                remainingWatchSeconds = balanceSec,
                fromHomeIntent = intent?.hasCategory(Intent.CATEGORY_HOME) == true
            )

            val timeDisplay = if (superMode) "∞" else "${balanceSec / 60}分${balanceSec % 60}秒"
            tvStatusHeader.text = getString(
                R.string.header_status_fmt,
                snapshot.controlMode.name,
                timeDisplay,
                mistakeCount
            )
            val guardStateLabel = when {
                !readiness.hasParentPin -> "待初始化（未设家长密码，暂不拦截）"
                !readiness.guardEnabled -> "已手动暂停"
                readiness.coreReady -> "防沉迷守卫生效中"
                else -> "部分生效（建议补全悬浮窗/识别权限）"
            }
            val autoBoot = if (app.bootPreferences.isAutoStartEnabled()) "已开启" else "已关闭"
            tvHomeDetails.text = buildString {
                append("题库: ${selectedSubject.displayName}（支持英语/语文/数学） · 年级: ${selectedGrade} 年级 · 纯本地免联网\n")
                append("设备: ${snapshot.manufacturer} ${snapshot.model} (Android ${snapshot.releaseVersion} / API ${snapshot.apiLevel})\n")
                append("守护状态: $guardStateLabel · 开机自启: $autoBoot · 就绪度: ${readiness.score}/${readiness.maxScore}\n")
                append(
                    "悬浮窗:${mark(readiness.canDrawOverlays)} · 应用识别:${mark(readiness.hasForegroundDetector)} · " +
                        "无障碍保活:${mark(readiness.accessibilityEnabled)} · 默认桌面:${mark(readiness.isDefaultHome)}"
                )
            }

            if (!readiness.coreReady) {
                btnSetupBanner.visibility = View.VISIBLE
                btnSetupBanner.text = if (!readiness.hasParentPin) {
                    getString(R.string.btn_setup_banner_pin_first)
                } else {
                    getString(R.string.btn_setup_banner_perms_fmt, readiness.score, readiness.maxScore)
                }
            } else {
                btnSetupBanner.visibility = View.GONE
            }

            btnOpenApps.isEnabled = superMode || (!saturdayGate && balanceSec > 0)
        }
    }

    private fun mark(ok: Boolean): String = if (ok) "✓" else "✗"

    private fun startOrResumeQuizRound() {
        lifecycleScope.launch {
            val active = withContext(Dispatchers.IO) {
                app.userDatabase.quizDao().findActiveSessionFor(selectedSubject.code, selectedGrade)
            }
            if (active != null) {
                activeSessionId = active.sessionId
                sessionQuestions = withContext(Dispatchers.IO) {
                    app.userDatabase.quizDao().getSessionQuestions(active.sessionId)
                }
                val nextIdx = sessionQuestions.indexOfFirst { it.state == "PENDING" }
                if (nextIdx >= 0) {
                    currentQuestionIndex = nextIdx
                    showPanel(panelQuiz)
                    loadCurrentQuestion()
                    return@launch
                }
            }

            val candidates = withContext(Dispatchers.IO) {
                app.contentRepository.loadCandidatesForGrade(selectedGrade, selectedSubject)
            }
            val seed = System.currentTimeMillis()
            val roundRes = withContext(Dispatchers.Default) {
                NativeQuizBridge.buildRound(selectedGrade, seed, candidates, selectedSubject)
            }

            when (roundRes) {
                is NativeRoundResult.Failure -> {
                    tvHomeDetails.text = "无法开题 [${roundRes.errorCode}]: ${roundRes.message}"
                }
                is NativeRoundResult.Success -> {
                    val newSessionId = withContext(Dispatchers.IO) {
                        app.userDatabase.withTransaction {
                            val sid = app.userDatabase.quizDao().insertSession(
                                QuizSessionEntity(
                                    subjectCode = selectedSubject.code,
                                    grade = selectedGrade,
                                    policyVersion = AppPolicy.CONTENT_SCHEMA_VERSION,
                                    state = "ACTIVE",
                                    createdAtEpochMs = System.currentTimeMillis(),
                                    seed = seed
                                )
                            )
                            val rows = roundRes.questions.mapIndexed { idx, pq ->
                                QuizSessionQuestionEntity(
                                    sessionId = sid,
                                    questionId = pq.questionId,
                                    sequenceNo = idx + 1,
                                    optionOrderCsv = pq.shuffledOptionIds.joinToString(","),
                                    state = "PENDING"
                                )
                            }
                            app.userDatabase.quizDao().insertSessionQuestions(rows)
                            sid
                        }
                    }
                    activeSessionId = newSessionId
                    sessionQuestions = withContext(Dispatchers.IO) {
                        app.userDatabase.quizDao().getSessionQuestions(newSessionId)
                    }
                    currentQuestionIndex = 0
                    showPanel(panelQuiz)
                    loadCurrentQuestion()
                }
            }
        }
    }

    private fun loadCurrentQuestion() {
        timerJob?.cancel()
        if (currentQuestionIndex >= sessionQuestions.size) {
            finishQuizRound()
            return
        }
        val row = sessionQuestions[currentQuestionIndex]
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                app.contentRepository.loadQuestionById(row.questionId)
            } ?: return@launch

            val order = row.optionOrderCsv.split(",").mapNotNull { it.toLongOrNull() }
            val byId = loaded.options.associateBy { it.optionId }
            currentOrderedOptions = order.mapNotNull { byId[it] }.ifEmpty { loaded.options }
            currentLoadedQuestion = loaded
            answerLocked = false
            lastTickSecond = -1
            questionDeadlineElapsedMs = SystemClock.elapsedRealtime() + (AppPolicy.QUESTION_TIMEOUT_SECONDS * 1_000L)

            tvQuestionProgress.text =
                "第 ${currentQuestionIndex + 1} / ${sessionQuestions.size} 题 · ${loaded.subjectCode.displayName} · ${loaded.type.displayName}"
            tvQuestionStem.text = loaded.stem
            tvQuizFeedback.text = ""
            optionButtons.forEachIndexed { i, btn ->
                val opt = currentOrderedOptions.getOrNull(i)
                btn.text = if (opt != null) "${('A' + i)}. ${opt.text}" else ""
                btn.isEnabled = opt != null
            }
            optionButtons.firstOrNull()?.requestFocus()
            audioPlayer.playPromptAsset(loaded.promptAudioPath)
            startMonotonicCountdown()
        }
    }

    private fun startMonotonicCountdown() {
        timerJob?.cancel()
        timerJob = lifecycleScope.launch {
            while (isActive && !answerLocked) {
                val remainMs = questionDeadlineElapsedMs - SystemClock.elapsedRealtime()
                val remainSec = ((remainMs + 999L) / 1_000L).toInt().coerceAtLeast(0)
                tvCountdown.text = if (remainSec <= AppPolicy.WARNING_SECONDS) {
                    "警告 · 剩余 ${remainSec}s"
                } else {
                    "剩余 ${remainSec}s"
                }
                if (remainSec in 1..AppPolicy.TICK_START_SECONDS && remainSec != lastTickSecond) {
                    lastTickSecond = remainSec
                    audioPlayer.playEffect(QuizSoundEffect.TICK)
                }
                if (remainMs <= 0L) {
                    settleAnswer(selectedOptionId = -1L, timedOut = true)
                    break
                }
                delay(150L)
            }
        }
    }

    private fun submitOption(index: Int) {
        if (answerLocked) return
        val opt = currentOrderedOptions.getOrNull(index) ?: return
        val nowElapsed = SystemClock.elapsedRealtime()
        settleAnswer(selectedOptionId = opt.optionId, timedOut = nowElapsed >= questionDeadlineElapsedMs)
    }

    private fun settleAnswer(selectedOptionId: Long, timedOut: Boolean) {
        if (answerLocked) return
        answerLocked = true
        timerJob?.cancel()

        val row = sessionQuestions.getOrNull(currentQuestionIndex) ?: return
        val loaded = currentLoadedQuestion ?: return
        val correctOpt = loaded.options.firstOrNull { it.isCorrect } ?: return
        val isCorrect = !timedOut && (selectedOptionId == correctOpt.optionId)
        val finalState = when {
            timedOut -> "TIMEOUT"
            isCorrect -> "CORRECT"
            else -> "WRONG"
        }

        lifecycleScope.launch {
            val nowMs = System.currentTimeMillis()
            val dayKey = WeekKeyCalculator.dayKey(nowMs)
            val grantedSeconds = withContext(Dispatchers.IO) {
                app.userDatabase.withTransaction {
                    val updated = app.userDatabase.quizDao().commitAnswerIfPending(
                        rowId = row.id,
                        newState = finalState,
                        selectedOptionId = if (timedOut) null else selectedOptionId,
                        answeredAt = nowMs
                    )
                    if (updated == 0) return@withTransaction 0

                    if (isCorrect) {
                        val alreadyToday = app.userDatabase.ledgerAndWatchDao().sumDayRewards(dayKey)
                        val grant = TimeAccountCalculator.computeRewardGrant(alreadyToday)
                        if (grant > 0) {
                            app.userDatabase.ledgerAndWatchDao().insertLedgerIdempotent(
                                TimeLedgerEntity(
                                    eventType = LedgerEventType.ANSWER_REWARD.name,
                                    deltaSeconds = grant,
                                    sourceId = "answer:${row.id}",
                                    eventAtEpochMs = nowMs,
                                    dayKey = dayKey
                                )
                            )
                        }
                        grant
                    } else {
                        app.userDatabase.mistakeDao().recordWrong(
                            questionId = loaded.questionId,
                            nowEpochMs = nowMs,
                            sourceType = finalState
                        )
                        0
                    }
                }
            }

            audioPlayer.playEffect(
                when (finalState) {
                    "CORRECT" -> QuizSoundEffect.CORRECT
                    "TIMEOUT" -> QuizSoundEffect.TIMEOUT
                    else -> QuizSoundEffect.WRONG
                }
            )
            tvQuizFeedback.text = when (finalState) {
                "CORRECT" -> "回答正确！+${grantedSeconds}秒 · ${loaded.explanation}"
                "TIMEOUT" -> "已超时，记入错题库 · 正确答案：${correctOpt.text}"
                else -> "回答错误，已记入错题库 · ${loaded.explanation}"
            }
            delay(1_100L)
            currentQuestionIndex += 1
            loadCurrentQuestion()
        }
    }

    private fun finishQuizRound() {
        val sid = activeSessionId
        lifecycleScope.launch {
            if (sid != null) {
                withContext(Dispatchers.IO) {
                    app.userDatabase.quizDao().markSessionCompleted(sid, System.currentTimeMillis())
                }
            }
            audioPlayer.playEffect(QuizSoundEffect.SETTLE)
            showPanel(panelHome)
            btnStartQuiz.requestFocus()
            refreshHomeState()
        }
    }

    private fun openTvAppLauncher() {
        lifecycleScope.launch {
            val apps: List<TvAppInfo> = withContext(Dispatchers.IO) {
                appCatalog.queryLaunchableApps()
            }
            appsContainer.removeAllViews()
            tvAppsHeader.text = "已发现 ${apps.size} 个电视应用（仅限可用时长内观看）"
            if (apps.isEmpty()) {
                val emptyTv = TextView(this@MainActivity).apply {
                    text = "当前设备未发现其他可启动的电视应用。"
                    textSize = 18f
                }
                appsContainer.addView(emptyTv)
            } else {
                apps.forEach { tvApp ->
                    val btn = Button(this@MainActivity).apply {
                        text = tvApp.label
                        isFocusable = true
                        setOnClickListener { startWatchAndLaunch(tvApp) }
                    }
                    appsContainer.addView(btn)
                }
            }
            showPanel(panelApps)
            appsContainer.getChildAt(0)?.requestFocus() ?: btnBackHome.requestFocus()
        }
    }

    private fun startWatchAndLaunch(tvApp: TvAppInfo) {
        lifecycleScope.launch {
            val nowMs = System.currentTimeMillis()
            val dayKey = WeekKeyCalculator.dayKey(nowMs)
            val superMode = app.pinManager.isSuperModeActive()

            if (!superMode) {
                val balanceSec = withContext(Dispatchers.IO) {
                    maxOf(0, app.userDatabase.ledgerAndWatchDao().sumDayBalance(dayKey))
                }
                if (balanceSec <= 0) {
                    tvAppsHeader.text = "今日剩余观看时间为 0，请先完成答题。"
                    return@launch
                }
                val watchId = UUID.randomUUID().toString()
                val deadlineMs = nowMs + (balanceSec * 1_000L)
                withContext(Dispatchers.IO) {
                    app.userDatabase.ledgerAndWatchDao().upsertWatchSession(
                        WatchSessionEntity(
                            watchId = watchId,
                            startedAtEpochMs = nowMs,
                            deadlineEpochMs = deadlineMs,
                            initialSeconds = balanceSec,
                            state = "ACTIVE",
                            targetPackage = tvApp.packageName,
                            mode = if (kioskController.isDeviceOwner()) "MANAGED_KIOSK" else "SOFT_HOME"
                        )
                    )
                }
                alarmScheduler.scheduleDeadline(watchId, deadlineMs)
                if (kioskController.isDeviceOwner()) {
                    kioskController.enterWatchAllowlist(setOf(tvApp.packageName))
                }
                ensureGuardServiceIfArmed()
                TvGuardService.notifyForegroundChanged(this@MainActivity)
            }
            appCatalog.launch(tvApp)
        }
    }

    private fun openParentPinGate(
        forceChange: Boolean = false,
        target: PinSuccessTarget = PinSuccessTarget.PARENT_MENU
    ) {
        pinBuffer.clear()
        pendingNewPin = ""
        pinBusy = false
        pinSuccessTarget = target
        pinMode = when {
            forceChange -> ParentPinMode.CHANGE_NEW
            app.bootPreferences.hasParentPin() -> ParentPinMode.VERIFY
            else -> ParentPinMode.SETUP_FIRST
        }
        tvPinTitle.text = when (pinMode) {
            ParentPinMode.SETUP_FIRST -> getString(R.string.parent_pin_title_setup)
            ParentPinMode.CHANGE_NEW -> getString(R.string.parent_pin_title_change)
            else -> getString(R.string.parent_pin_title_verify)
        }
        tvPinMessage.text = when (pinMode) {
            ParentPinMode.SETUP_FIRST -> "使用遥控器方向键和确认键（或数字键）设置 6 位家长密码。设好后将开启防沉迷守护与安全退出验证。"
            ParentPinMode.CHANGE_NEW -> "请输入新的 6 位数字家长密码。"
            else -> "输入 6 位家长密码后可进入防沉迷体检向导、调整守护开关或安全退出软件。"
        }
        updatePinDots()
        showPanel(panelParentPin)
        pinDigitButtons[1]?.requestFocus()
    }

    private fun appendPinDigit(digit: Int) {
        if (pinBusy || pinBuffer.length >= 6) return
        pinBuffer.append(digit)
        updatePinDots()
        if (pinBuffer.length == 6) {
            processCompletedPin(pinBuffer.toString())
        }
    }

    private fun deleteLastPinDigit() {
        if (pinBusy || pinBuffer.isEmpty()) return
        pinBuffer.deleteCharAt(pinBuffer.length - 1)
        updatePinDots()
    }

    private fun updatePinDots() {
        val len = pinBuffer.length
        val display = (0 until 6).joinToString(" ") { idx -> if (idx < len) "●" else "○" }
        tvPinDots.text = display
    }

    private fun processCompletedPin(enteredPin: String) {
        when (pinMode) {
            ParentPinMode.SETUP_FIRST, ParentPinMode.CHANGE_NEW -> {
                pendingNewPin = enteredPin
                pinBuffer.clear()
                updatePinDots()
                pinMode = if (pinMode == ParentPinMode.SETUP_FIRST) {
                    ParentPinMode.SETUP_CONFIRM
                } else {
                    ParentPinMode.CHANGE_CONFIRM
                }
                tvPinTitle.text = getString(R.string.parent_pin_title_confirm)
                tvPinMessage.text = "请再次输入相同的 6 位密码完成确认。"
            }
            ParentPinMode.SETUP_CONFIRM, ParentPinMode.CHANGE_CONFIRM -> {
                if (enteredPin != pendingNewPin) {
                    pinBuffer.clear()
                    pendingNewPin = ""
                    updatePinDots()
                    pinMode = if (pinMode == ParentPinMode.SETUP_CONFIRM) {
                        ParentPinMode.SETUP_FIRST
                    } else {
                        ParentPinMode.CHANGE_NEW
                    }
                    tvPinTitle.text = if (pinMode == ParentPinMode.SETUP_FIRST) {
                        getString(R.string.parent_pin_title_setup)
                    } else {
                        getString(R.string.parent_pin_title_change)
                    }
                    tvPinMessage.text = "两次输入的密码不一致，请重新设置 6 位数字密码。"
                    return
                }
                pinBusy = true
                tvPinMessage.text = "正在安全加密保存家长密码..."
                lifecycleScope.launch {
                    val record = withContext(Dispatchers.Default) {
                        app.pinManager.createPinHash(enteredPin)
                    }
                    app.bootPreferences.saveParentPin(record)
                    ensureGuardServiceIfArmed()
                    pinBuffer.clear()
                    pendingNewPin = ""
                    pinBusy = false
                    navigateAfterPinSuccess("已保存 6 位家长密码。")
                }
            }
            ParentPinMode.VERIFY -> {
                val stored = app.bootPreferences.loadParentPin()
                if (stored == null) {
                    openParentPinGate(forceChange = false, target = pinSuccessTarget)
                    return
                }
                pinBusy = true
                tvPinMessage.text = "正在验证家长密码..."
                lifecycleScope.launch {
                    val nowMs = System.currentTimeMillis()
                    val result = withContext(Dispatchers.Default) {
                        app.pinManager.verifyPin(
                            candidatePin = enteredPin,
                            stored = stored,
                            failedAttempts = app.bootPreferences.getPinFailedAttempts(),
                            lockoutUntilMs = app.bootPreferences.getPinLockoutUntilMs(),
                            nowMs = nowMs
                        )
                    }
                    pinBuffer.clear()
                    updatePinDots()
                    pinBusy = false
                    when (result) {
                        is PinVerifyResult.Success -> {
                            app.bootPreferences.clearPinFailures()
                            navigateAfterPinSuccess("身份验证通过。")
                        }
                        is PinVerifyResult.LockedOut -> {
                            val sec = ((result.remainingLockoutMs + 999L) / 1_000L).coerceAtLeast(1L)
                            tvPinMessage.text = "密码错误次数过多，请等待 ${sec} 秒后再试。"
                        }
                        is PinVerifyResult.Failed -> {
                            app.bootPreferences.recordPinFailure(
                                failedAttempts = result.failedAttempts,
                                lockoutUntilMs = nowMs + result.nextLockoutMs
                            )
                            val lockSec = (result.nextLockoutMs / 1_000L).coerceAtLeast(1L)
                            tvPinMessage.text = "家长密码错误（第 ${result.failedAttempts} 次），请等待 ${lockSec} 秒后重试。"
                        }
                    }
                }
            }
        }
    }

    private fun navigateAfterPinSuccess(note: String) {
        when (pinSuccessTarget) {
            PinSuccessTarget.SETUP_WIZARD -> openSetupWizard(fromParentMenu = false, note = note)
            PinSuccessTarget.PARENT_MENU -> openParentMenu(note)
        }
    }

    private fun openParentMenu(note: String = "") {
        showPanel(panelParentMenu)
        refreshParentMenuStatus(note)
        btnParentExitApp.requestFocus()
    }

    private fun refreshParentMenuStatus(note: String = "") {
        lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) { app.capabilityService.inspect() }
            val readiness = withContext(Dispatchers.IO) {
                TvPermissionHelper.inspect(
                    context = this@MainActivity,
                    hasParentPin = app.bootPreferences.hasParentPin(),
                    guardEnabled = app.bootPreferences.isGuardEnabled(),
                    isDefaultHome = snapshot.isDefaultHome
                )
            }
            val oemList = withContext(Dispatchers.IO) { SystemHomeExitHelper.findOriginalTvLaunchers(this@MainActivity) }
            val guardOn = app.bootPreferences.isGuardEnabled()
            val autoStart = app.bootPreferences.isAutoStartEnabled()
            val interceptOem = app.bootPreferences.isInterceptOemHomeEnabled()
            val protectSettings = app.bootPreferences.isProtectSettingsEnabled()

            btnParentToggleGuard.text = if (guardOn) "防沉迷守卫：已开启" else "防沉迷守卫：已暂停"
            btnParentToggleAutostart.text = if (autoStart) "开机自动启动：已开启" else "开机自动启动：已关闭"
            btnParentToggleOemHome.text = if (interceptOem) "拦截原厂桌面：已开启" else "拦截原厂桌面：已关闭"
            btnParentToggleSettingsLock.text = if (protectSettings) "保护系统设置：已开启" else "保护系统设置：已关闭"

            val oemName = oemList.firstOrNull()?.label ?: "电视原厂系统桌面"
            tvParentMenuStatus.text = buildString {
                if (note.isNotBlank()) append("$note\n")
                append("守卫体检: ${readiness.score}/${readiness.maxScore} · 悬浮窗:${mark(readiness.canDrawOverlays)} · 应用识别:${mark(readiness.hasForegroundDetector)} · 无障碍:${mark(readiness.accessibilityEnabled)} · 默认桌面:${mark(readiness.isDefaultHome)}\n")
                append("「临时退出」仅本轮开机有效，电视重启后自动恢复防沉迷；退出后切回: $oemName")
            }
        }
    }

    private fun openSetupWizard(fromParentMenu: Boolean, note: String = "") {
        wizardReturnToParentMenu = fromParentMenu
        showPanel(panelSetupWizard)
        refreshWizardStatus(note)
        btnWizOverlay.requestFocus()
    }

    private fun refreshWizardStatus(note: String = "") {
        lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) { app.capabilityService.inspect() }
            val readiness = withContext(Dispatchers.IO) {
                TvPermissionHelper.inspect(
                    context = this@MainActivity,
                    hasParentPin = app.bootPreferences.hasParentPin(),
                    guardEnabled = app.bootPreferences.isGuardEnabled(),
                    isDefaultHome = snapshot.isDefaultHome
                )
            }

            btnWizOverlay.text = "1. 悬浮窗权限（到时强拉回）：${if (readiness.canDrawOverlays) "✓ 已开启" else "✗ 未开启"}"
            btnWizUsage.text = "2. 使用情况权限（识别视频App）：${if (readiness.hasUsageStats) "✓ 已开启" else "✗ 未开启"}"
            btnWizAccessibility.text = "3. 无障碍守卫（重启保活）：${if (readiness.accessibilityEnabled) "✓ 已开启" else "○ 未开启"}"
            btnWizAutostart.text = "4. 开机自启 / 电池：${if (readiness.ignoringBatteryOptimizations) "✓ 电池已白名单" else "请点此设置"}"
            btnWizDefaultHome.text = "5. 默认电视桌面 HOME：${if (readiness.isDefaultHome) "✓ 已设本软件" else "○ 未设(可选)"}"
            btnWizExactAlarm.text = "6. 精确闹钟与通知：${if (readiness.canScheduleExactAlarms && readiness.notificationsEnabled) "✓ 已就绪" else "○ 点击授权"}"

            tvWizardSummary.text = buildString {
                if (note.isNotBlank()) append("$note\n")
                append("当前就绪度: ${readiness.score}/${readiness.maxScore} · 核心防沉迷: ${if (readiness.coreReady) "✓ 已就绪" else "✗ 请至少开启「1. 悬浮窗」+「2 或 3」"}\n")
                append("创维(酷开)/海尔建议：必开「1. 悬浮窗」+「3. 无障碍守卫（推荐与2同开）」，并在「4. 电视管家/自启动」允许开机自启，即可实现重启不失效。")
            }
        }
    }

    private fun showPanel(target: View) {
        panelHome.visibility = if (target == panelHome) View.VISIBLE else View.GONE
        panelQuiz.visibility = if (target == panelQuiz) View.VISIBLE else View.GONE
        panelApps.visibility = if (target == panelApps) View.VISIBLE else View.GONE
        panelParentPin.visibility = if (target == panelParentPin) View.VISIBLE else View.GONE
        panelParentMenu.visibility = if (target == panelParentMenu) View.VISIBLE else View.GONE
        panelSetupWizard.visibility = if (target == panelSetupWizard) View.VISIBLE else View.GONE
    }
}
