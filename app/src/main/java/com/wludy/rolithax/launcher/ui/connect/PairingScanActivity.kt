package com.wludy.rolithax.launcher.ui.connect

import android.os.Bundle
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.wludy.rolithax.launcher.R

class PairingScanActivity : CaptureActivity() {
    override fun initializeContent(): DecoratedBarcodeView {
        setContentView(R.layout.activity_pairing_scan)
        return findViewById(R.id.zxing_barcode_scanner)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        findViewById<View>(R.id.scan_close).setOnClickListener { finish() }
        val root = findViewById<View>(android.R.id.content)
        val top = findViewById<View>(R.id.scan_top_bar)
        val bottom = findViewById<View>(R.id.scan_bottom_panel)
        val compact = resources.configuration.screenHeightDp < 540
        if (compact) {
            bottom.visibility = View.GONE
            findViewById<View>(R.id.scan_subtitle).visibility = View.GONE
        }
        val topStart = top.paddingLeft
        val topEnd = top.paddingRight
        val side = bottom.paddingLeft
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val spacing = if (compact) 4 else 18
            top.setPadding(topStart + bars.left, spacing.dpPx() + bars.top, topEnd + bars.right, top.paddingBottom)
            bottom.setPadding(side + bars.left, bottom.paddingTop, side + bars.right, 28.dpPx() + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun Int.dpPx(): Int = (this * resources.displayMetrics.density).toInt()
}
