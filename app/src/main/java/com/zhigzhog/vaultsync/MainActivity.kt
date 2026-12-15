package com.zhigzhog.vaultsync

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var adapter: VaultAdapter
    private lateinit var logView: android.widget.TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        requestPermissions()

        findViewById<EditText>(R.id.patInput).apply {
            setText(Secrets.pat(this@MainActivity))
            doAfterTextChanged { Secrets.setPat(this@MainActivity, it.toString().trim()) }
        }

        adapter = VaultAdapter(
            onToggle = { v, on ->
                val all = VaultStore.all(this)
                all.find { it.id == v.id }?.let { all[all.indexOf(it)] = it.copy(enabled = on) }
                VaultStore.save(this, all); reschedule(); refresh()
            },
            onTap = { v -> vaultDialog(v) },
            onLongPress = { v -> confirmDelete(v) },
        )
        findViewById<RecyclerView>(R.id.vaultList).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        findViewById<android.widget.Button>(R.id.btnAdd).setOnClickListener { vaultDialog(null) }
        findViewById<android.widget.Button>(R.id.btnSyncNow).setOnClickListener {
            SyncWorker.syncNow(this)
            logView.text = Logger.read(this) + "\n— sync queued —\n"
        }
        logView = findViewById(R.id.logView)
        findViewById<android.widget.ScrollView>(R.id.logScroll).setOnTouchListener { v, ev ->
            when (ev.action) {
                android.view.MotionEvent.ACTION_DOWN -> logTouching = true
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    // let the fling settle before re-evaluating the pin
                    v.postDelayed({ logTouching = false; updateLogPin(v as android.widget.ScrollView) }, 300)
                }
            }
            false
        }
        batteryBanner()
        refresh()
    }

    private var logPinned = true
    private var logTouching = false

    private fun updateLogPin(scroll: android.widget.ScrollView) {
        val maxY = (scroll.getChildAt(0)?.height ?: 0) - scroll.height
        logPinned = maxY <= 0 || scroll.scrollY >= maxY - 24
    }

    private fun batteryBanner() {
        val banner = findViewById<android.view.View>(R.id.batteryBanner)
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        banner.visibility = android.view.View.VISIBLE
        findViewById<android.widget.Button>(R.id.btnBattery).setOnClickListener {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 2000)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    private fun requestPermissions() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            startActivity(Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName"),
            ))
        }
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun vaultDialog(existing: VaultConfig?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_vault, null)
        view.findViewById<EditText>(R.id.editName).setText(existing?.name ?: "")
        view.findViewById<EditText>(R.id.editPath).setText(
            existing?.path ?: "/storage/emulated/0/Documents/")
        view.findViewById<EditText>(R.id.editRemote).setText(existing?.remote ?: "")
        view.findViewById<EditText>(R.id.editBranch).setText(existing?.branch ?: "")
        view.findViewById<EditText>(R.id.editInterval)
            .setText(existing?.intervalMin?.toString() ?: "")
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add vault" else "Edit vault")
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                val v = VaultConfig(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = view.findViewById<EditText>(R.id.editName).text.toString().trim(),
                    path = view.findViewById<EditText>(R.id.editPath).text.toString().trim(),
                    remote = view.findViewById<EditText>(R.id.editRemote).text.toString().trim(),
                    branch = view.findViewById<EditText>(R.id.editBranch).text.toString()
                        .trim().ifBlank { "main" },
                    intervalMin = view.findViewById<EditText>(R.id.editInterval).text.toString()
                        .toIntOrNull()?.coerceAtLeast(15) ?: 60,
                    enabled = existing?.enabled ?: true,
                    lastStatus = existing?.lastStatus ?: "never synced",
                )
                if (!v.path.startsWith("/storage/")) {
                    android.widget.Toast.makeText(
                        this, "Path must start with /storage/", android.widget.Toast.LENGTH_LONG
                    ).show(); return@setPositiveButton
                }
                val all = VaultStore.all(this)
                val idx = all.indexOfFirst { it.id == v.id }
                if (idx >= 0) all[idx] = v else all += v
                VaultStore.save(this, all)
                reschedule(); refresh()
                SyncWorker.syncNow(this)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDelete(v: VaultConfig) {
        AlertDialog.Builder(this)
            .setTitle("Remove ${v.name}?")
            .setMessage("Stops syncing this vault. Files on the device are untouched.")
            .setPositiveButton("Remove") { _, _ ->
                VaultStore.save(this, VaultStore.all(this).filter { it.id != v.id })
                reschedule(); refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun reschedule() {
        val interval = VaultStore.all(this).filter { it.enabled }
            .minOfOrNull { it.intervalMin }
        if (interval != null) SyncWorker.schedule(this, interval)
    }

    private fun refresh() {
        adapter.submit(VaultStore.all(this))
        // Pinned to the tail; restores position on relayout when the user
        // has scrolled up to read (setting text otherwise jumps to top).
        // No repaint when the text is unchanged — avoids the churn.
        val scroll = findViewById<android.widget.ScrollView>(R.id.logScroll)
        val newText = Logger.read(this)
        if (logView.text.toString() != newText) {
            val savedY = scroll.scrollY
            logView.text = newText
            scroll.post {
                val maxY = (scroll.getChildAt(0)?.height ?: 0) - scroll.height
                if (logPinned && !logTouching) scroll.scrollTo(0, maxY)
                else scroll.scrollY = savedY.coerceAtMost(maxY)
            }
        }
        val btn = findViewById<android.widget.Button>(R.id.btnSyncNow)
        val busy = SyncWorker.running > 0
        btn.isEnabled = !busy
        btn.text = if (busy) "Syncing…" else "Sync now"
    }
}
