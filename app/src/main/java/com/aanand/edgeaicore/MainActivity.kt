package com.aanand.edgeaicore

import androidx.core.content.ContextCompat
import android.animation.AnimatorInflater
import android.animation.ValueAnimator
import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationView
import com.google.android.material.navigationrail.NavigationRailView
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import dev.architanand.console.tokens.ConsoleTokens
import dev.architanand.console.views.R as ConsoleR

/**
 * The app's one activity: the frame around the tabs (navigation by width, the sphere, the status receiver, the
 * activity-result launchers) and [render], the one place every control's state is computed. Each tab's views and code
 * live in its own class ([ServerTab], [TestsAndLogs], [ModelsTab], [ModelPage], [TokensTab]), which applies the part it is handed.
 */
class MainActivity : AppCompatActivity(), TabHost {

    // One of the three navigation pieces exists, depending on the width frame.
    private var bottomNav: BottomNavigationView? = null
    private var navRail: NavigationRailView? = null
    private var navPanel: NavigationView? = null
    private lateinit var toolbar: MaterialToolbar
    private var currentPage = R.id.nav_server
    private var serverScrolledPastOpen = false
    private var solid = false
    private lateinit var pageServer: android.view.View
    private lateinit var pageModels: android.view.View
    private lateinit var pageModel: android.view.View
    private lateinit var pageTokens: android.view.View
    private lateinit var pageCourier: android.view.View

    // Console at Rest UI. Control state is decided by ControlsPolicy and applied only from render().
    private lateinit var sphere: DotSphereView
    final override lateinit var ui: ConsoleUi
        private set
    private var ivHeaderStatusLight: ImageView? = null
    private var tvHeaderStatusWord: TextView? = null
    private val busy = mutableSetOf<BusyTask>()

    /** The model whose own page shows under the Models tab; null: the list. */
    private var settingsOf: String? = null

    /** The tab a model's page was opened from (Models, or Server for its model rows): where Back goes. */
    private var modelOrigin = R.id.nav_models

    /** Courier's page is open under the Server tab (Back returns to it). */
    private var courierOpen = false

    private lateinit var serverTab: ServerTab
    private lateinit var testsAndLogs: TestsAndLogs
    private lateinit var modelsTab: ModelsTab
    private lateinit var modelPage: ModelPage
    private lateinit var tokensTab: TokensTab
    private lateinit var courierPage: CourierPage

    override val activity: AppCompatActivity get() = this

    /** Back returns from a model's page to the list and from the other pages to Server; on Server it is off, so Back leaves the app. */
    private val backToServer = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            goBack()
        }
    }

    /** The registry changed (a model was added, loaded, failed or unloaded, possibly on another thread): show the list again. */
    private val registryListener: (List<ModelEntry>) -> Unit = { runOnUiThread { render() } }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Log.d(TAG, "Broadcast received: ${intent.action}")
            if (intent.action == InferenceService.ACTION_STATUS_UPDATE) {
                val status = ServerStatusStore.current
                Log.d(TAG, "Received STATUS_UPDATE: ${status.kind}")
                if (status.detail.isNotEmpty()) appendLog(getString(R.string.log_status, status.detail))
                serverTab.clearPendingAction()
                render()
            }
            if (intent.action == InferenceService.ACTION_COURIER_UPDATE) render()
            if (intent.action == InferenceService.ACTION_PROBE_UPDATE) {
                testsAndLogs.logProbeResult()
                render()
            }
        }
    }

    // The launchers stay registered here, in this order, so their request keys stay the same; the tabs launch them.
    private val backupTokensLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { tokensTab.onBackupUri(it) }
    }

    private val restoreTokensLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { tokensTab.onRestoreUri(it) }
    }

    private val addModelLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                modelsTab.onModelPicked(uri)
            }
        }
    }

    private val selectImageLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                testsAndLogs.onImagePicked(uri)
            }
        }
    }

    private val requestPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        testsAndLogs.onMicrophoneAnswer(isGranted)
        render()
    }

    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        serverTab.answerCard(ExplainCard.NOTIFICATIONS)
    }

    private val batteryExemptionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Courier's card and the Server tab's card ask for the same exemption; the answer goes to the one that asked.
        if (!courierPage.onBatteryResult()) serverTab.answerCard(ExplainCard.BATTERY)
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter().apply {
            addAction(InferenceService.ACTION_STATUS_UPDATE)
            addAction(InferenceService.ACTION_PROBE_UPDATE)
            addAction(InferenceService.ACTION_COURIER_UPDATE)
        }
        ContextCompat.registerReceiver(this, statusReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        // A status reached while the activity was in the background did not arrive as a broadcast; read it now.
        serverTab.clearPendingAction()
        testsAndLogs.logProbeResult()
        // The network may have changed while the app was away.
        serverTab.refreshNetworkAddress()
        courierPage.refreshKeys()
        courierPage.debugScanFromFile()
        ModelRegistry.getInstance(this).addListener(registryListener)
        render()
        sphere.start()
        ui.resume()
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(statusReceiver)
        ModelRegistry.getInstance(this).removeListener(registryListener)
        serverTab.stopReadingAddress()
        sphere.stop()
        ui.pause()
    }

    override fun onDestroy() {
        if (::ui.isInitialized) ui.dismissSheet()
        if (::testsAndLogs.isInitialized) testsAndLogs.destroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_PAGE, currentPage)
        outState.putBoolean(STATE_COURIER, courierOpen)
        outState.putString(STATE_MODEL, settingsOf)
        outState.putInt(STATE_MODEL_ORIGIN, modelOrigin)
        outState.putBoolean(STATE_FOLD_OPEN, testsAndLogs.isFoldOpen)
        testsAndLogs.saveState(outState)
        outState.putString(STATE_TOKEN_FAILURE, tokensTab.failureName)
    }

    /**
     * The notification's press reaches the running activity here (it is sent with `CLEAR_TOP | SINGLE_TOP`), also after
     * the system recreated it from saved state. `onCreate` never reads the action: the intent outlives a rotation.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (ServingNotification.opensServer(intent.action)) openTab(R.id.nav_server)
    }

    /** The sphere leans toward a touch and stays there when it ends; the touch goes on to the views as usual. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> sphere.leanToward(ev.x, ev.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> sphere.touchEnded()
        }
        return super.dispatchTouchEvent(ev)
    }

    /** Escape closes the top layer (rule book 7.14): a model's page returns to the list, Models or Tokens to Server. */
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && backToServer.isEnabled) {
            goBack()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Frosted glass needs API 31; below it, or when a debug build is asked to, every surface uses its solid colour.
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        solid = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || (debuggable && intent.getBooleanExtra(EXTRA_FORCE_SOLID, false))
        if (solid) theme.applyStyle(R.style.ThemeOverlay_Console_Solid, true)
        setContentView(R.layout.activity_main)

        sphere = findViewById(R.id.sphere)
        ui = ConsoleUi(this, findViewById(R.id.brief_host))
        ivHeaderStatusLight = findViewById(R.id.iv_header_status_light)
        tvHeaderStatusWord = findViewById(R.id.tv_header_status_word)
        // Every tab binds its views before any of them restores, logs or asks for render().
        modelPage = ModelPage(this)
        modelsTab = ModelsTab(this, addModelLauncher)
        tokensTab = TokensTab(this, backupTokensLauncher, restoreTokensLauncher)
        serverTab = ServerTab(this, modelPage, notificationPermissionLauncher, batteryExemptionLauncher)
        courierPage = CourierPage(this, batteryExemptionLauncher)
        testsAndLogs = TestsAndLogs(this, tokensTab, selectImageLauncher, requestPermissionLauncher, ::onFoldOpenChanged)

        // Navigation UI
        toolbar = findViewById(R.id.toolbar)
        bottomNav = findViewById(R.id.bottom_navigation)
        navRail = findViewById(R.id.nav_rail)
        navPanel = findViewById(R.id.nav_panel)
        pageServer = findViewById(R.id.page_server)
        pageModels = findViewById(R.id.page_models)
        pageModel = findViewById(R.id.page_model)
        pageTokens = findViewById(R.id.page_tokens)
        pageCourier = findViewById(R.id.page_courier)
        bottomNav?.setOnItemSelectedListener { openTab(it.itemId) }
        navRail?.setOnItemSelectedListener { openTab(it.itemId) }
        navPanel?.setNavigationItemSelectedListener { openTab(it.itemId) }
        // Pressing Models again, on a model's page, shows the list.
        bottomNav?.setOnItemReselectedListener { openTab(it.itemId) }
        navRail?.setOnItemReselectedListener { openTab(it.itemId) }
        navRail?.let { rail ->
            // Icons only: each keeps its title as its spoken name and gets it as a tip.
            for (i in 0 until rail.menu.size()) {
                val item = rail.menu.getItem(i)
                rail.findViewById<View>(item.itemId)?.let {
                    TooltipCompat.setTooltipText(it, item.title)
                    // The focus ring is the tab's foreground: the checked tile is a child and would cover a ring drawn in the background.
                    it.foreground = ContextCompat.getDrawable(this, R.drawable.nav_rail_focus_ring)
                }
            }
        }
        // Pressing the mark sends a ripple through the sphere (rule book 2.8 rule 9). The whole head is the target: 52 tall.
        (navRail?.getHeaderView() ?: navPanel?.getHeaderView(0))?.setOnClickListener { sphere.ripple() }
        onBackPressedDispatcher.addCallback(this, backToServer)
        // Open only at the top of Server (rule book 3.2): the threshold is `sphere.openUntilScroll` (dp), the scroll in pixels.
        val openUntilScroll = ConsoleTokens.Sphere.openUntilScroll * resources.displayMetrics.density
        (pageServer as androidx.core.widget.NestedScrollView).setOnScrollChangeListener { _: androidx.core.widget.NestedScrollView, _: Int, y: Int, _: Int, _: Int ->
            serverScrolledPastOpen = y > openUntilScroll
            updateSphereStrength()
        }
        val readingColumn = resources.getDimensionPixelSize(R.dimen.settings_measure)
        for (panel in listOf(R.id.models_panel, R.id.model_panel, R.id.tokens_panel, R.id.courier_panel)) {
            ReadingColumn.attach(findViewById(panel)) { readingColumn }
        }
        fillToBottom(pageServer, R.id.server_column)
        fillToBottom(pageModels, R.id.models_panel)
        fillToBottom(pageModel, R.id.model_panel)
        fillToBottom(pageTokens, R.id.tokens_panel)
        fillToBottom(pageCourier, R.id.courier_panel)
        setUpEdgeToEdge()
        attachFrosts()

        // Saved state, in the order it has always been restored (the log lines follow it).
        tokensTab.restore(savedInstanceState?.getString(STATE_TOKEN_FAILURE))
        modelsTab.restore()
        serverTab.restore()
        courierPage.restore()
        testsAndLogs.restore()
        testsAndLogs.restoreState(savedInstanceState)

        testsAndLogs.setFoldOpen(savedInstanceState?.getBoolean(STATE_FOLD_OPEN) == true, animate = false)
        // A model's page is restored after a turn or a night switch, when the model is still there.
        courierOpen = savedInstanceState?.getBoolean(STATE_COURIER) == true
        settingsOf = savedInstanceState?.getString(STATE_MODEL)?.takeIf { ModelRegistry.getInstance(this).get(it) != null }
        modelOrigin = savedInstanceState?.getInt(STATE_MODEL_ORIGIN, R.id.nav_models) ?: R.id.nav_models
        showPage(savedInstanceState?.getInt(STATE_PAGE, R.id.nav_server) ?: R.id.nav_server, animate = false)
        render()
    }

    /**
     * The only code that computes the controls' state: the status light, word and detail, enabled and checked states,
     * reason lines, busy labels, the working movements and the error strip. Every event ends here; each tab applies its part.
     */
    override fun render() {
        val status = ServerStatusStore.current
        val probing = if (ContextProbeStore.running != null) setOf(BusyTask.PROBE_CONTEXT) else emptySet()
        val models = serverTab.models(status)
        tokensTab.sync()
        val c = ControlsPolicy.compute(
            ControlsState(
                status, serverTab.pendingAction, serverTab.hasModel, tokensTab.hasToken, busy + probing,
                NetworkSetting.get(this), serverTab.replacedSinceFailure, models,
                testsAndLogs.testModel(ModelRegistry.getInstance(this).snapshot()), testsAndLogs.isFoldOpen
            )
        )
        val word = getString(statusWordRes(c.kind))
        ivHeaderStatusLight?.setImageLevel(c.kind.ordinal)
        ivHeaderStatusLight?.let { ui.setLightPulsing(it, c.working) }
        tvHeaderStatusWord?.text = word
        sphere.setWorking(c.working)

        serverTab.render(c, status, word)
        testsAndLogs.render(c)
        modelsTab.render()
        modelPage.render(status)
        tokensTab.render(c)
        courierPage.render(c.kind)
    }

    /** Marks [task] busy and redraws. Main thread. */
    override fun startBusy(task: BusyTask) {
        busy.add(task)
        render()
    }

    /** Ends [task] from any thread (called from `finally` blocks). */
    override fun endBusy(task: BusyTask) {
        runOnUiThread {
            busy.remove(task)
            render()
        }
    }

    override fun appendLog(msg: String, newLine: Boolean) = testsAndLogs.appendLog(msg, newLine)

    override fun ripple() = sphere.ripple()

    override fun openModel(id: String) {
        // Back returns to where the page was opened from: the Server tab's rows, or the Models list.
        modelOrigin = if (currentPage == R.id.nav_server) R.id.nav_server else R.id.nav_models
        settingsOf = id
        showPage(R.id.nav_models)
    }

    override fun openModels() {
        openTab(R.id.nav_models)
    }

    override fun openCourier() {
        courierOpen = true
        showPage(R.id.nav_server)
        render()
    }

    /** Leaves Courier's page for the Server tab (Back, a tab press, the notification). */
    private fun closeCourier() {
        if (!courierOpen) return
        courierOpen = false
        courierPage.leave()
    }

    override fun modelAdded() = serverTab.modelAdded()

    /** A tab was chosen: the Models tab shows its list, not the page of the model last opened. */
    private fun openTab(itemId: Int): Boolean {
        closeCourier()
        modelPage.leave()
        settingsOf = null
        return showPage(itemId)
    }

    /** Back or Escape: a model's page returns to the list, any other page but Server to Server. */
    private fun goBack() {
        openTab(if (settingsOf != null) modelOrigin else R.id.nav_server)
    }

    override fun showReason(view: TextView, reason: OffReason?) {
        view.visibility = if (reason == null) View.GONE else View.VISIBLE
        if (reason != null) view.text = getString(reasonRes(reason))
    }

    /** Shows one page: its visibility, the top bar title, the selected navigation item, Back and the sphere's strength. */
    private fun showPage(itemId: Int, animate: Boolean = true): Boolean {
        val openModel = settingsOf.takeIf { itemId == R.id.nav_models }
        val onCourier = courierOpen && itemId == R.id.nav_server
        val (page, title) = when (itemId) {
            R.id.nav_server -> if (onCourier) pageCourier to getString(R.string.courier_title) else pageServer to getString(R.string.nav_server)
            R.id.nav_models -> if (openModel != null) pageModel to openModel else pageModels to getString(R.string.nav_models)
            R.id.nav_tokens -> pageTokens to getString(R.string.nav_tokens)
            else -> return false
        }
        val changed = currentPage != itemId || page.visibility != View.VISIBLE
        currentPage = itemId
        for (p in listOf(pageServer, pageModels, pageModel, pageTokens, pageCourier)) p.visibility = if (p === page) View.VISIBLE else View.GONE
        toolbar.title = title
        if (openModel != null) modelPage.show(openModel)
        // A model's page, and Courier's, have Back in the top bar: to the list they were opened from, and to Server.
        val hasBack = openModel != null || onCourier
        toolbar.navigationIcon = if (hasBack) ContextCompat.getDrawable(this, R.drawable.ic_back) else null
        toolbar.navigationContentDescription = if (hasBack) getString(R.string.nav_back) else null
        toolbar.setNavigationOnClickListener { goBack() }
        showTopBarFor(itemId)
        applyFrame(itemId)
        bottomNav?.menu?.findItem(itemId)?.isChecked = true
        navRail?.menu?.findItem(itemId)?.isChecked = true
        navPanel?.setCheckedItem(itemId)
        backToServer.isEnabled = itemId != R.id.nav_server || onCourier
        updateSphereStrength()
        // A change of tab wakes a resting sphere (rule book 3.1).
        if (changed) sphere.wake()
        if (animate && changed && ValueAnimator.areAnimatorsEnabled()) {
            AnimatorInflater.loadAnimator(this, R.animator.fade_scale).apply { setTarget(page) }.start()
        }
        return true
    }

    /**
     * The phone's top bar has no panel behind it, so the sphere shows through (one background from top to bottom); on the open
     * Server screen its title is bare (the dots give way to its words), on the reading pages one rule runs under it, as drawn.
     */
    private fun showTopBarFor(itemId: Int) {
        // The wide frames keep their own bars (the frame story): only the phone's top bar changes.
        if (findViewById<View?>(R.id.frame_row) != null) return
        val bare = itemId == R.id.nav_server && !testsAndLogs.isFoldOpen && !courierOpen
        findViewById<View>(R.id.toolbar_rule).visibility = if (bare) View.GONE else View.VISIBLE
        for (i in 0 until toolbar.childCount) {
            val title = toolbar.getChildAt(i) as? TextView ?: continue
            if (bare) DotSphereView.markBare(DotSphereView.Bare.WORDS, title) else title.setTag(R.id.sphere_bare, null)
        }
    }

    /**
     * The rail and navigation-panel frames follow the tab ([FramePolicy]): on Server the piece is solid and its frost hidden, the
     * header is bare (no panel, the dots give way to its name, no light, word or tick rule); on Models and Tokens the piece is
     * the frosted glass again and the header is the panel, at 1024 and over with its light, word and tick rule. The phone has
     * none of these views and keeps [showTopBarFor].
     */
    private fun applyFrame(itemId: Int) {
        if (findViewById<View?>(R.id.frame_row) == null) return
        val page = when (itemId) {
            R.id.nav_models -> Page.MODELS
            R.id.nav_tokens -> Page.TOKENS
            else -> if (courierOpen) Page.COURIER else if (testsAndLogs.isFoldOpen) Page.SERVER_READING else Page.SERVER
        }
        val navPiece: View = navRail ?: navPanel ?: return
        navPiece.setBackgroundResource(if (FramePolicy.navSolid(page)) R.drawable.nav_solid_background else R.drawable.float_background)
        findViewById<View?>(R.id.frost_nav)?.visibility = if (FramePolicy.navSolid(page)) View.GONE else View.VISIBLE

        val computerFrame = findViewById<View?>(R.id.content_header) != null
        // The panel sits on the header piece itself: the content header at 1024 and over, the top bar on the rail.
        val header: View = findViewById<View?>(R.id.content_header) ?: toolbar
        val bare = FramePolicy.headerBare(page)
        header.setBackgroundResource(if (bare) 0 else R.drawable.page_panel)
        header.elevation = resources.getDimension(if (bare) R.dimen.elevation_none else R.dimen.page_panel_elevation)
        for (i in 0 until toolbar.childCount) {
            val title = toolbar.getChildAt(i) as? TextView ?: continue
            if (bare) DotSphereView.markBare(DotSphereView.Bare.WORDS, title) else title.setTag(R.id.sphere_bare, null)
        }
        val status = if (FramePolicy.headerShowsStatus(computerFrame, page)) View.VISIBLE else View.GONE
        ivHeaderStatusLight?.visibility = status
        tvHeaderStatusWord?.visibility = status
        findViewById<View?>(R.id.header_tick_rule)?.visibility =
            if (FramePolicy.headerShowsTickRule(computerFrame, page)) View.VISIBLE else View.GONE
    }

    /** Keeps a page's reading panel reaching the bottom of the screen when its content is shorter than the page. */
    private fun fillToBottom(page: View, panelId: Int) {
        val panel = page.findViewById<View>(panelId)
        page.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val offset = panel.top
            val min = maxOf(0, bottom - top - offset)
            if (panel.minimumHeight != min) panel.post { panel.minimumHeight = min }
        }
    }

    /**
     * Tests and logs opened or shut. Open, the Server tab is a reading screen (the sphere dims, the top block is the status line),
     * shown from its top; shut, it is the open screen again.
     */
    private fun onFoldOpenChanged(open: Boolean) {
        serverTab.setReading(open)
        if (open) pageServer.scrollTo(0, 0)
        showTopBarFor(currentPage)
        applyFrame(currentPage)
        updateSphereStrength()
        render()
    }

    /** Open at the top of Server with Tests and logs shut; reading strength once its headline has scrolled away, and on every other page. */
    private fun updateSphereStrength() {
        sphere.setOpen(currentPage == R.id.nav_server && !courierOpen && !serverScrolledPastOpen && !testsAndLogs.isFoldOpen)
    }

    /**
     * Draws behind the system bars and keeps content clear of them and of the keyboard (rule book Part 6). Bar icons follow
     * day and night here, for every API level.
     */
    private fun setUpEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        // The background also fills a camera cutout on a short edge (landscape); the insets below keep content clear of it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val gap = resources.getDimensionPixelSize(R.dimen.floating_gap)
        val topBarHeight = resources.getDimensionPixelSize(R.dimen.top_bar_height)
        val briefHost = findViewById<View>(R.id.brief_host)
        val frameRow = findViewById<View?>(R.id.frame_row)
        val column = findViewById<View>(R.id.content_column)
        val bars = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        val phoneNav = bottomNav
        if (frameRow == null && phoneNav != null) {
            ViewCompat.setOnApplyWindowInsetsListener(column) { _, insets ->
                val b = insets.getInsets(bars)
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
                val typing = insets.isVisible(WindowInsetsCompat.Type.ime())
                // The bar reaches under the status bar; its own height stays clear of it.
                toolbar.updatePadding(top = b.top)
                toolbar.minimumHeight = topBarHeight + b.top
                column.updatePadding(left = b.left, right = b.right, bottom = if (typing) ime.bottom else 0)
                // While typing, the field rides above the keyboard and the bottom bar steps aside.
                phoneNav.visibility = if (typing) View.GONE else View.VISIBLE
                briefHost.updatePadding(bottom = if (typing) ime.bottom else b.bottom + phoneNav.height)
                insets
            }
            phoneNav.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) ViewCompat.requestApplyInsets(column)
            }
        } else if (frameRow != null) {
            ViewCompat.setOnApplyWindowInsetsListener(frameRow) { _, insets ->
                val b = insets.getInsets(bars)
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
                val bottom = maxOf(b.bottom, ime.bottom)
                frameRow.updatePadding(left = gap + b.left, top = gap + b.top, right = gap + b.right, bottom = gap + bottom)
                briefHost.updatePadding(bottom = gap + bottom)
                // The frame has made room; the rail and the navigation panel must not pad again.
                WindowInsetsCompat.CONSUMED
            }
        }
    }

    /**
     * On API 31 and later in glass mode, frosts the floating navigation piece (rail or navigation panel) with a blurred
     * copy of the sphere. Content panels use the light glass tint alone: rule book 2.1 keeps their blur "almost none", and a
     * blurred copy behind every panel cost about two thirds of CPU decode speed on the test emulator.
     */
    private fun attachFrosts() {
        if (solid || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val r = resources
        val panel = floatArrayOf(
            r.getDimension(ConsoleR.dimen.console_radius_panel_top_left),
            r.getDimension(ConsoleR.dimen.console_radius_panel_top_right),
            r.getDimension(ConsoleR.dimen.console_radius_panel_bottom_right),
            r.getDimension(ConsoleR.dimen.console_radius_panel_bottom_left),
        )
        findViewById<SphereFrostView?>(R.id.frost_nav)?.attach(sphere, r.getDimension(ConsoleR.dimen.console_glass_float_blur), panel)
    }

    private fun reasonRes(reason: OffReason) = when (reason) {
        OffReason.ADD_MODEL_FIRST -> R.string.reason_add_model_first
        OffReason.START_SERVER_FIRST -> R.string.reason_start_server_first
        OffReason.GENERATE_TOKEN_FIRST -> R.string.reason_generate_token_first
        OffReason.WAIT_FOR_PROBE -> R.string.reason_wait_for_probe
        OffReason.WAIT_FOR_TEST -> R.string.reason_wait_for_test
        OffReason.LOAD_MODEL_FIRST -> R.string.reason_load_model_first
        OffReason.LOADING_MODEL -> R.string.reason_loading_model
        OffReason.TEXT_ONLY -> R.string.reason_text_only
        OffReason.TEXT_AND_IMAGES -> R.string.reason_text_and_images
        OffReason.TEXT_AND_SOUND -> R.string.reason_text_and_sound
        OffReason.PROBE_FIRST_CHAT_ONLY -> R.string.reason_probe_first_chat_only
    }

    private fun statusWordRes(kind: ServerStatus) = when (kind) {
        ServerStatus.OFF -> R.string.status_word_off
        ServerStatus.STARTING -> R.string.status_word_starting
        ServerStatus.READY -> R.string.status_word_ready
        ServerStatus.ERROR -> R.string.status_word_error
    }

    companion object {
        private const val TAG = "MainActivity"
        /** Where the app's own server listens; the diagnostics tests call it and the Server page shows it. */
        internal const val SERVER_PORT = 8080
        internal const val SERVER_ADDRESS = "http://localhost:$SERVER_PORT"
        /** The UI's settings file: the explain-card answers, and the 3.0.0 model path (read once, to migrate it). */
        internal const val PREFS_NAME = "litertlm_prefs"
        private const val STATE_PAGE = "page"
        private const val STATE_FOLD_OPEN = "fold_open"
        private const val STATE_COURIER = "courier_open"
        private const val STATE_MODEL = "model_page"
        private const val STATE_MODEL_ORIGIN = "model_origin"
        /** The Tokens tab's failed backup or restore, so its notice outlives a re-creation. */
        private const val STATE_TOKEN_FAILURE = "token_failure"
        /** Debug builds only: start with solid surfaces, to check the solid look on an API level that can blur. */
        const val EXTRA_FORCE_SOLID = "console_solid"
        /** Sent by the notification's press ([ServingNotification]): show the Server tab. */
        const val ACTION_SHOW_SERVER = "com.aanand.edgeaicore.SHOW_SERVER"
    }
}
