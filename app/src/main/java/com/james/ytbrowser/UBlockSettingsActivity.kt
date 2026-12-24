package com.james.ytbrowser

import android.app.Activity
import android.graphics.Insets
import android.os.Build
import android.os.Bundle
import android.view.WindowInsets
import android.widget.Toast
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/** Shows uBlock Origin's own dashboard (filter lists, whitelist, settings). */
class UBlockSettingsActivity : Activity() {

    private lateinit var session: GeckoSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val geckoView = GeckoView(this)
        setContentView(geckoView)
        geckoView.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars: Insets = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            }
            insets
        }

        val runtime = Gecko.runtime(this)
        session = GeckoSession()
        session.open(runtime)
        geckoView.setSession(session)

        Gecko.ublockReady.accept(
            { ext ->
                val meta = ext?.metaData
                val url = meta?.optionsPageUrl ?: meta?.baseUrl?.let { it + "dashboard.html" }
                if (url != null) session.loadUri(url) else notReady()
            },
            { notReady() }
        )
    }

    private fun notReady() {
        Toast.makeText(this, R.string.ublock_not_ready, Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onDestroy() {
        session.close()
        super.onDestroy()
    }
}
