// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.UserManager
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.addTextChangedListener
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Play Store control, install policy, and per-app hide / suspend / uninstall-block / approval. */
class AppsActivity : BaseActivity() {
    data class AppItem(val pkg: String, val label: String, val system: Boolean, val info: ApplicationInfo)

    /** A row's system state, read off the main thread (P-01) so scrolling makes no system calls. */
    private data class Status(val hidden: Boolean, val suspended: Boolean, val noUninstall: Boolean)

    private lateinit var m: Mdm
    private var all: List<AppItem> = emptyList()
    private var status: Map<String, Status> = emptyMap()
    private var shown: List<AppItem> = emptyList()
    private var showSystem = false
    private var query = ""
    /** Apps paused by the social media block (from preferences, so rows need no system calls). */
    private val socialPaused: Set<String> get() = Holds.get(this, Hold.SUSPEND_SOCIAL)

    /** Apps paused by Block app or the Tor block (from preferences). */
    private val pcBlocked: Set<String> get() = Holds.get(this, Hold.SUSPEND_BLOCKED)

    private lateinit var header: LinearLayout
    private lateinit var dyn: LinearLayout
    private val adapter = AppAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        m = Mdm(this)

        dyn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        header.addView(dyn)
        header.addView(EditText(this).apply {
            hint = "Search apps"
            isSingleLine = true
            addTextChangedListener(afterTextChanged = { query = it.toString().trim().lowercase(); filter() })
        })
        header.addView(CheckBox(this).apply {
            text = "Show system apps"
            setOnCheckedChangeListener { _, v -> showSystem = v; filter() }
        })

        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@AppsActivity)
            adapter = this@AppsActivity.adapter
            setPadding(dp(16), dp(8), dp(16), dp(16))
            clipToPadding = false
        }
        setPage(rv)
        load()
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        renderHeader()
        // Other features (social media block, Screen time, Bloatware) may have hidden or paused apps meanwhile.
        if (all.isNotEmpty()) refreshStatus() // the first time, load() reads the status
    }

    private fun load() = inBackground({
        val list = Apps.list(this, Apps.INCLUDE_REMOVED)
            .filter { it.packageName != packageName && (it.flags and ApplicationInfo.FLAG_INSTALLED) != 0 }
            .map { AppItem(it.packageName, Apps.label(this, it), Apps.isSystem(it), it) }
            .sortedBy { it.label.lowercase() }
        list to list.associate { it.pkg to readStatus(it.pkg) }
    }) { (list, st) -> all = list; status = st; filter() }

    /** Re-reads every app's status in the background, then redraws the rows. */
    private fun refreshStatus() {
        val items = all
        inBackground({ items.associate { it.pkg to readStatus(it.pkg) } }) { status = it; adapter.notifyDataSetChanged() }
    }

    /** 3 system calls: fine for one app on a tap, never per row while scrolling. */
    private fun readStatus(pkg: String) =
        Status(m.isHidden(pkg), m.isSuspended(pkg), m.isUninstallBlocked(pkg))

    /** After changing one app: re-read only its status and redraw only its row (the list stays where it is). */
    private fun updated(pkg: String) {
        status = status + (pkg to readStatus(pkg))
        val i = shown.indexOfFirst { it.pkg == pkg }
        if (i >= 0) adapter.notifyItemChanged(i + 1) else adapter.notifyDataSetChanged()
    }

    private fun filter() {
        shown = all.filter {
            (showSystem || !it.system || it.pkg == Mdm.PLAY_STORE) &&
                (query.isEmpty() || it.label.lowercase().contains(query) || it.pkg.contains(query))
        }
        adapter.notifyDataSetChanged()
    }

    private fun renderHeader() {
        dyn.removeAllViews()
        dyn.pageHeader(this, "Apps", "Play Store, installs and per-app control", back = true)
        val owner = m.isOwner
        if (!owner) dyn.card { text("⚠️ Device Owner required for these controls", 13f, bold = true, color = Palette.ORANGE) }

        val current = when {
            m.isHidden(Mdm.PLAY_STORE) -> "Hide"
            m.isSuspended(Mdm.PLAY_STORE) -> "Suspend"
            else -> "Allow"
        }
        dyn.section("Play Store")
        dyn.tileGrid(listOf(
            Triple("Allow", R.drawable.ic_shop, Palette.GREEN),
            Triple("Suspend", R.drawable.ic_lock, Palette.ORANGE),
            Triple("Hide", R.drawable.ic_delete, Palette.RED),
        ).map { (label, icon, color) ->
            Tile(
                label, icon,
                color = if (label == current) color else withAlpha(color, 0x80),
                sub = if (label == current) "● Current" else null,
                enabled = owner,
            ) { setPlayStore(label) }
        })

        dyn.card("Installs") {
        switchRow(
            "Approved apps only",
            "New installs are paused until you approve them here. Apps installed while this panel is unlocked are approved automatically.",
            Prefs.approvalMode(this@AppsActivity), owner,
        ) { _, on ->
            if (on) Approval.enable(this@AppsActivity) else Approval.disable(this@AppsActivity)
            refreshStatus(); true // turning it off un-pauses apps
        }
        switchRow(
            "Block all installs", "Nothing can be installed, not even from Play Store",
            m.hasRestriction(UserManager.DISALLOW_INSTALL_APPS), owner,
        ) { _, on -> m.setRestriction(UserManager.DISALLOW_INSTALL_APPS, on); true }
        }

        dyn.card("Blocked apps 🔒") {
            val names = (AppBlock.apps(this@AppsActivity) + pcBlocked).map { SocialBlock.label(this@AppsActivity, it) }.distinct().sortedBy { it.lowercase() }
            text(if (names.isEmpty()) "None." else names.joinToString(" · "), 14f)
            text("Tor (Tor Browser, Orbot, Tor VPN): " + if (AppBlock.torBlocked(this@AppsActivity)) "blocked" else "not blocked", 13f)
            text("To block an app on the phone: tap it below → Actions… → Block app. Only the PC can unblock it.", 12f).alpha = 0.7f
            button("Block by Play Store link", outlined = true) { blockByLink() }.isEnabled = owner
        }

        dyn.section("All apps: tap one to manage")
    }

    private fun setPlayStore(mode: String) {
        act {
            val p = Mdm.PLAY_STORE
            when (mode) {
                "Allow" -> { Holds.set(this, Hold.HIDE_MANUAL, p, false); Holds.set(this, Hold.SUSPEND_MANUAL, p, false) }
                "Suspend" -> {
                    Holds.set(this, Hold.HIDE_MANUAL, p, false)
                    if (!Holds.set(this, Hold.SUSPEND_MANUAL, p, true)) {
                        // On Google phones the Play Store is the system's "package verifier", which Android never lets anyone pause.
                        confirm(
                            "Play Store can't be paused",
                            "On this phone the Play Store also checks every app install for Android (package verifier), so Android doesn't allow pausing it.\n\n" +
                                "Hide it instead? The icon disappears and it can't be opened. App updates also stop while it's hidden.\n\n" +
                                "Social media apps are already blocked by the social media block.",
                            "Hide Play Store",
                        ) { act { Holds.set(this, Hold.HIDE_MANUAL, p, true) }; renderHeader(); updated(p) }
                    }
                }
                "Hide" -> { Holds.set(this, Hold.SUSPEND_MANUAL, p, false); if (!Holds.set(this, Hold.HIDE_MANUAL, p, true)) toast("Could not hide Play Store") }
            }
        }
        renderHeader()
        updated(Mdm.PLAY_STORE)
    }

    /** Row tags: system state from the saved [status] (no system calls), the rest from preferences. */
    private fun statusOf(a: AppItem): String {
        val tags = mutableListOf<String>()
        val s = status[a.pkg]
        if (s?.hidden == true) tags += "HIDDEN"
        if (s?.suspended == true) tags += "SUSPENDED"
        if (s?.noUninstall == true) tags += "NO-UNINSTALL"
        if (a.pkg in pcBlocked) tags += "BLOCKED (PC unlock only)"
        if (a.pkg in socialPaused) tags += "SOCIAL-BLOCKED"
        if (ScreenTime.hasLimit(this, a.pkg)) tags += "LIMIT-LOCKED"
        if (Prefs.approvalMode(this) && a.pkg !in Prefs.approved(this)) tags += "UNAPPROVED"
        if (a.system) tags += "system"
        return tags.joinToString(" · ")
    }

    private fun manage(a: AppItem) {
        if (!m.isOwner) { toast("Device Owner required"); return }
        val labels = arrayOf(
            "Hidden (removed from launcher & disabled)",
            "Suspended (greyed out, can't open)",
            "Block uninstall",
            "Approved (for approved-apps mode)",
        )
        val cur = booleanArrayOf(
            m.isHidden(a.pkg), m.isSuspended(a.pkg), m.isUninstallBlocked(a.pkg),
            a.pkg in Prefs.approved(this),
        )
        val next = cur.copyOf()
        val dlg = MaterialAlertDialogBuilder(this).setTitle(a.label)
            .setMultiChoiceItems(labels, next) { _, i, v -> next[i] = v }
            .setPositiveButton("Apply") { _, _ ->
                val risky = a.system && ((!cur[0] && next[0]) || (!cur[1] && next[1]))
                if (risky) confirm("System app", "Hiding or suspending system apps can break phone features. Continue?") { apply(a, cur, next) }
                else apply(a, cur, next)
            }
            .setNegativeButton("Cancel", null)
        dlg.setNeutralButton("Actions…") { _, _ -> actions(a) }
        dlg.show()
    }

    /** Permissions, plus Uninstall (user apps) or Bloatware (system apps). */
    private fun actions(a: AppItem) {
        val blocked = a.pkg in AppBlock.apps(this) || a.pkg in pcBlocked
        val items = listOf("Permissions…", if (a.system) "Open Bloatware" else "Uninstall",
            if (blocked) "Unblock (PC only)…" else "Block app (PC unlock only)…")
        MaterialAlertDialogBuilder(this).setTitle(a.label)
            .setItems(items.toTypedArray()) { _, i ->
                when {
                    i == 0 -> permissions(a)
                    i == 2 -> if (blocked) unblockInfo(a) else block(a.pkg, a.label, a.system)
                    a.system -> startActivity(android.content.Intent(this, BloatActivity::class.java))
                    else -> confirm("Uninstall ${a.label}?", "The app and its data are removed from the phone.", "Uninstall") { uninstall(a) }
                }
            }.show()
    }

    /** Blocks an app that may not be on the phone, from a pasted Play Store link or package name. */
    private fun blockByLink() {
        val input = EditText(this).apply {
            hint = "https://play.google.com/store/apps/details?id=…"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val col = column()
        col.text("In the Play Store open the app → ⋮ → Share → Copy link, then paste it here. A package name works too.", 13f)
        col.addView(input)
        val dlg = MaterialAlertDialogBuilder(this).setTitle("Block by Play Store link").setView(col)
            .setPositiveButton("Next", null).setNegativeButton("Cancel", null).show()
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener { // stays open if the link is wrong
            val pkg = SocialBlock.parse(input.text.toString())
            if (pkg == null) { input.error = "That isn't a Play Store app link or a package name"; return@setOnClickListener }
            dlg.dismiss()
            if (pkg in AppBlock.apps(this)) { toast("Already blocked"); return@setOnClickListener }
            block(pkg, SocialBlock.label(this, pkg), system = false)
        }
    }

    /** Pauses the app (or removes it when it gets installed) until the PC unblocks it. */
    private fun block(pkg: String, name: String, system: Boolean) {
        AppControl.protectedReason(this, pkg)?.let { toast(it); return }
        confirm(
            "Block $name?",
            (if (SocialBlock.isInstalled(this, pkg)) "It can't be opened any more. Its data is kept."
            else "$pkg isn't on this phone. If it's installed, it's removed straight away.") + "\n\nYou can't undo this on the phone, not even with the PIN: only the PC can unblock it " +
                "(DeviceGuard Desktop → Blocked apps)." + if (system) "\n\nThis is a system app: blocking it can break phone features." else "",
            "Block",
        ) {
            inBackground({ AppBlock.block(this, pkg) }) { problem ->
                toast(problem ?: "$name is blocked. Only the PC can unblock it.")
                renderHeader()
                updated(pkg)
            }
        }
    }

    private fun unblockInfo(a: AppItem) {
        val col = column()
        col.text("${a.label} can only be unblocked from the PC: DeviceGuard Desktop → Blocked apps, or:", 14f)
        if (a.pkg in AppBlock.apps(this)) col.commandRow("Unblock this app:", AdbReceiver.command(AdbReceiver.APP_UNBLOCK, "--es pkg ${a.pkg}"))
        else col.commandRow("It's paused by the Tor block. Turn that off:", AdbReceiver.command(AdbReceiver.TOR_BLOCK_OFF))
        MaterialAlertDialogBuilder(this).setTitle("Blocked app").setView(android.widget.ScrollView(this).apply { addView(col) })
            .setPositiveButton("OK", null).show()
    }

    /** Per-app permission control: Let the user decide / Always allow / Always deny, per permission group. */
    private fun permissions(a: AppItem) {
        val groups = Device.permissionGroups(this, a.pkg)
        if (groups.isEmpty()) { toast("${a.label} doesn't ask for any sensitive permissions"); return }
        val labels = groups.map { (name, _, s) -> "$name: ${Device.GRANT_STATES[s]}" }.toTypedArray()
        MaterialAlertDialogBuilder(this).setTitle("${a.label}: permissions")
            .setItems(labels) { _, i ->
                val (name, perms, cur) = groups[i]
                MaterialAlertDialogBuilder(this).setTitle(name)
                    .setSingleChoiceItems(Device.GRANT_STATES.toTypedArray(), cur) { d, s ->
                        d.dismiss()
                        val failed = Device.setGroup(this, a.pkg, perms, s)
                        toast(if (failed == 0) "$name: ${Device.GRANT_STATES[s]}" else "$name: $failed permission(s) can't be changed by Android")
                        permissions(a)
                    }.show()
            }
            .setNegativeButton("Close", null).show()
    }

    /** Silent uninstall (Device Owner only). */
    private fun uninstall(a: AppItem) = act {
        AppControl.uninstall(this, a.pkg) // a failure shows a notification
        toast("Uninstalling ${a.label}…")
        android.os.Handler(mainLooper).postDelayed({ load() }, 2500)
    }

    private fun apply(a: AppItem, cur: BooleanArray, next: BooleanArray) {
        act {
            // Manual hide/pause is one claim among several (Holds): unticking removes only yours.
            if (cur[0] != next[0]) {
                if (!Holds.set(this, Hold.HIDE_MANUAL, a.pkg, next[0]) && next[0]) toast("This app can't be hidden")
                else if (!next[0] && m.isHidden(a.pkg)) toast("Still hidden by: ${Holds.describe(this, a.pkg, hide = true)}")
            }
            if (cur[1] != next[1]) {
                if (!Holds.set(this, Hold.SUSPEND_MANUAL, a.pkg, next[1]) && next[1]) toast("This app can't be suspended")
                else if (!next[1] && m.isSuspended(a.pkg)) toast("Still paused by: ${Holds.describe(this, a.pkg, hide = false)}")
            }
            if (cur[2] != next[2]) m.setUninstallBlocked(a.pkg, next[2])
            if (cur[3] != next[3]) { if (next[3]) Approval.approve(this, a.pkg) else Approval.unapprove(this, a.pkg) }
        }
        updated(a.pkg)
    }

    inner class Row(val root: LinearLayout, val icon: ImageView, val title: TextView, val sub: TextView, val status: TextView) :
        RecyclerView.ViewHolder(root)

    inner class AppAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemViewType(position: Int) = if (position == 0) 0 else 1
        override fun getItemCount() = shown.size + 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 0) return object : RecyclerView.ViewHolder(header) {}
            val c = parent.context
            val root = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, c.dp(8), 0, c.dp(8))
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                isClickable = true
                isFocusable = true
                val ta = c.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = ta.getDrawable(0); ta.recycle()
            }
            val icon = ImageView(c)
            root.addView(icon, LinearLayout.LayoutParams(c.dp(40), c.dp(40)).apply { marginEnd = c.dp(12) })
            val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            val title = TextView(c).apply { textSize = 16f }
            val sub = TextView(c).apply { textSize = 11f; alpha = 0.6f }
            val status = TextView(c).apply { textSize = 11f; setTextColor(0xFFD9534F.toInt()) }
            texts.addView(title); texts.addView(sub); texts.addView(status)
            root.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            return Row(root, icon, title, sub, status)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder !is Row) return
            val a = shown[position - 1]
            holder.title.text = a.label
            holder.sub.text = a.pkg
            val s = statusOf(a)
            holder.status.text = s
            holder.status.visibility = if (s.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
            Apps.loadIcon(holder.icon, a.pkg, a.info)
            holder.root.setOnClickListener { manage(a) }
        }
    }
}
