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
import android.widget.TextView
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
import com.tvguardian.antiaddiction.domain.policy.HomeDestination
import com.tvguardian.antiaddiction.domain.policy.HomeRouter
import com.tvguardian.antiaddiction.domain.policy.LedgerEventType
import com.tvguardian.antiaddiction.domain.policy.TimeAccountCalculator
import com.tvguardian.antiaddiction.domain.policy.WeekKeyCalculator
import com.tvguardian.antiaddiction.nativebridge.NativeQuizBridge
import com.tvguardian.antiaddiction.nativebridge.NativeRoundResult
import com.tvguardian.antiaddiction.platform.alarm.WatchAlarmScheduler
import com.tvguardian.antiaddiction.platform.audio.QuizSoundEffect
import com.tvguardian.antiaddiction.platform.audio.TvAudioPlayer
import com.tvguardian.antiaddiction.platform.capability.DeviceCapabilitySnapshot
import com.tvguardian.antiaddiction.platform.input.RemoteKeyDebouncer
import com.tvguardian.antiaddiction.platform.kiosk.KioskPolicyController
import com.tvguardian.antiaddiction.platform.packagecatalog.TvAppCatalog
import com.tvguardian.antiaddiction.platform.packagecatalog.TvAppInfo
import com.tvguardian.antiaddiction.security.license.LicenseCheckOutcome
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

    private lateinit var tvStatusHeader: TextView
    private lateinit var tvModeSummary: TextView
    private lateinit var panelLicenseGate: LinearLayout
    private lateinit var tvLicenseDeviceCode: TextView
    private lateinit var tvLicenseStatusMsg: TextView
    private lateinit var btnRequestLicense: Button
    private lateinit var btnRefreshLicense: Button
    private lateinit var panelHome: LinearLayout
    private lateinit var panelQuiz: LinearLayout
    private lateinit var panelApps: LinearLayout

    private lateinit var tvHomeDetails: TextView
    private lateinit var btnStartQuiz: Button
    private lateinit var btnOpenApps: Button
    private lateinit var btnGradeCycle: Button

    private lateinit var tvQuestionProgress: TextView
    private lateinit var tvCountdown: TextView
    private lateinit var tvQuestionStem: TextView
    private lateinit var tvQuizFeedback: TextView
    private lateinit var btnReplayAudio: Button
    private lateinit var optionButtons: List<Button>

    private lateinit var tvAppsHeader: TextView
    private lateinit var appsContainer: LinearLayout
    private lateinit var btnBackHome: Button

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
    private var licenseAuthorized: Boolean = false
    private var licenseExpiryLabel: String = "未核验"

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

        bindViews()
        wireActions()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(this, screenEventReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        bootstrap()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Returning to HOME clears temporary Super Mode authorization.
        app.pinManager.clearSuperMode()
        refreshHomeState()
    }

    override fun onResume() {
        super.onResume()
        verifyLicenseAndRefresh()
    }

    override fun onDestroy() {
        super.onDestroy()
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
        }
        return super.dispatchKeyEvent(event)
    }

    private fun bindViews() {
        tvStatusHeader = findViewById(R.id.tv_status_header)
        tvModeSummary = findViewById(R.id.tv_mode_summary)
        panelLicenseGate = findViewById(R.id.panel_license_gate)
        tvLicenseDeviceCode = findViewById(R.id.tv_license_device_code)
        tvLicenseStatusMsg = findViewById(R.id.tv_license_status_msg)
        btnRequestLicense = findViewById(R.id.btn_request_license)
        btnRefreshLicense = findViewById(R.id.btn_refresh_license)
        panelHome = findViewById(R.id.panel_home)
        panelQuiz = findViewById(R.id.panel_quiz)
        panelApps = findViewById(R.id.panel_apps)

        tvHomeDetails = findViewById(R.id.tv_home_details)
        btnStartQuiz = findViewById(R.id.btn_start_quiz)
        btnOpenApps = findViewById(R.id.btn_open_apps)
        btnGradeCycle = findViewById(R.id.btn_grade_cycle)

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
    }

    private fun wireActions() {
        btnRequestLicense.setOnClickListener { submitLicenseRequest() }
        btnRefreshLicense.setOnClickListener { verifyLicenseAndRefresh() }
        btnGradeCycle.setOnClickListener {
            selectedGrade = if (selectedGrade >= 9) 1 else selectedGrade + 1
            btnGradeCycle.text = getString(R.string.grade_button_fmt, selectedGrade)
            refreshHomeState()
        }
        btnStartQuiz.setOnClickListener { startOrResumeQuizRound() }
        btnOpenApps.setOnClickListener { openTvAppLauncher() }
        btnReplayAudio.setOnClickListener { audioPlayer.replayLastPrompt() }
        btnBackHome.setOnClickListener {
            showPanel(panelHome)
            refreshHomeState()
        }
        optionButtons.forEachIndexed { index, button ->
            button.setOnClickListener { submitOption(index) }
        }
    }

    private fun bootstrap() {
        tvLicenseDeviceCode.text = app.licenseManager.deviceCode
        showPanel(panelLicenseGate)
        btnRequestLicense.requestFocus()

        lifecycleScope.launch {
            val contentStatus = withContext(Dispatchers.IO) {
                app.contentRepository.installAndVerify()
            }
            tvModeSummary.text = contentStatus.message
            btnGradeCycle.text = getString(R.string.grade_button_fmt, selectedGrade)
            verifyLicenseAndRefresh()
        }
    }

    private fun verifyLicenseAndRefresh() {
        tvLicenseDeviceCode.text = app.licenseManager.deviceCode
        btnRequestLicense.isEnabled = false
        btnRefreshLicense.isEnabled = false
        lifecycleScope.launch {
            val outcome: LicenseCheckOutcome = withContext(Dispatchers.IO) {
                app.licenseManager.checkAuthorizationOnStartup()
            }
            btnRequestLicense.isEnabled = true
            btnRefreshLicense.isEnabled = true
            applyLicenseOutcome(outcome)
        }
    }

    private fun submitLicenseRequest() {
        btnRequestLicense.isEnabled = false
        btnRefreshLicense.isEnabled = false
        tvLicenseStatusMsg.text = "正在向授权端发送本机硬件唯一码，请稍候..."
        lifecycleScope.launch {
            val outcome: LicenseCheckOutcome = withContext(Dispatchers.IO) {
                app.licenseManager.requestAuthorization()
            }
            btnRequestLicense.isEnabled = true
            btnRefreshLicense.isEnabled = true
            applyLicenseOutcome(outcome)
        }
    }

    private fun applyLicenseOutcome(outcome: LicenseCheckOutcome) {
        licenseAuthorized = outcome.authorized
        licenseExpiryLabel = app.licenseManager.formatExpiry(outcome.expiresAtEpochMs)
        tvLicenseStatusMsg.text = outcome.message
        if (outcome.authorized) {
            if (panelLicenseGate.visibility == View.VISIBLE) {
                showPanel(panelHome)
                btnStartQuiz.requestFocus()
            }
            refreshHomeState()
        } else {
            timerJob?.cancel()
            showPanel(panelLicenseGate)
            btnRequestLicense.requestFocus()
        }
    }

    private fun refreshHomeState() {
        lifecycleScope.launch {
            val snapshot: DeviceCapabilitySnapshot = withContext(Dispatchers.IO) {
                app.capabilityService.inspect()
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
            val dest = HomeRouter.resolve(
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
            tvHomeDetails.text = buildString {
                append("设备: ${snapshot.manufacturer} ${snapshot.model} (API ${snapshot.apiLevel}) · 设备码: ${app.licenseManager.deviceCode}\n")
                append("授权有效期: $licenseExpiryLabel · 运行模式: ${snapshot.controlMode.name} · 默认HOME=${snapshot.isDefaultHome}\n")
                append("当前路由: ${dest.name} · Native核心=${if (NativeQuizBridge.isAvailable()) "C++20 OK" else "Unavailable"}")
                if (snapshot.warnings.isNotEmpty()) {
                    append("\n提示: ${snapshot.warnings.first()}")
                }
            }
            btnOpenApps.isEnabled = superMode || (!saturdayGate && balanceSec > 0)
        }
    }

    private fun startOrResumeQuizRound() {
        lifecycleScope.launch {
            val active = withContext(Dispatchers.IO) { app.userDatabase.quizDao().findActiveSession() }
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
                app.contentRepository.loadCandidatesForGrade(selectedGrade)
            }
            val seed = System.currentTimeMillis()
            val roundRes = withContext(Dispatchers.Default) {
                NativeQuizBridge.buildRound(selectedGrade, seed, candidates)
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
                                    subjectCode = "ENGLISH",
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

            tvQuestionProgress.text = "第 ${currentQuestionIndex + 1} / ${sessionQuestions.size} 题 · ${loaded.type.code}"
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
            refreshHomeState()
        }
    }

    private fun openTvAppLauncher() {
        lifecycleScope.launch {
            val apps: List<TvAppInfo> = withContext(Dispatchers.IO) {
                appCatalog.queryLaunchableApps()
            }
            appsContainer.removeAllViews()
            tvAppsHeader.text = "已发现 ${apps.size} 个 Leanback 电视应用"
            if (apps.isEmpty()) {
                val emptyTv = TextView(this@MainActivity).apply {
                    text = "当前设备未发现其他可启动的 Leanback 应用。"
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
            }
            appCatalog.launch(tvApp)
        }
    }

    private fun showPanel(target: View) {
        panelLicenseGate.visibility = if (target == panelLicenseGate) View.VISIBLE else View.GONE
        panelHome.visibility = if (target == panelHome) View.VISIBLE else View.GONE
        panelQuiz.visibility = if (target == panelQuiz) View.VISIBLE else View.GONE
        panelApps.visibility = if (target == panelApps) View.VISIBLE else View.GONE
    }
}
