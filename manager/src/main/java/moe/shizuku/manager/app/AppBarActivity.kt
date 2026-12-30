package moe.shizuku.manager.app

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.appcompat.widget.Toolbar
import androidx.core.view.WindowCompat
import androidx.fragment.app.Fragment
import com.google.android.material.appbar.AppBarLayout
import moe.shizuku.manager.R
import rikka.core.ktx.unsafeLazy

abstract class AppBarActivity : AppActivity() {

    protected val rootView: ViewGroup by unsafeLazy {
        findViewById<ViewGroup>(R.id.root)
    }

    private val toolbarContainer: AppBarLayout by unsafeLazy {
        findViewById<AppBarLayout>(R.id.toolbar_container)
    }

    private val toolbar: Toolbar by unsafeLazy {
        findViewById<Toolbar>(R.id.toolbar)
    }

    private var isToolbarReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        super.setContentView(getLayoutId())

        setSupportActionBar(toolbar)
        isToolbarReady = true
        applyAppBarStyle()
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        if (isToolbarReady) {
            toolbar.post { applyToolbarTypography() }
        }
    }

    override fun onTitleChanged(title: CharSequence?, color: Int) {
        super.onTitleChanged(title, color)
        if (isToolbarReady) {
            toolbar.post { applyToolbarTypography() }
        }
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val result = super.onPrepareOptionsMenu(menu)
        if (!isToolbarReady) return result
        val tint = getToolbarAccentTint()
        if (tint != null) {
            for (i in 0 until menu.size()) {
                menu.getItem(i).icon?.mutate()?.setTint(tint)
            }
            toolbar.overflowIcon?.mutate()?.setTint(tint)
            toolbar.navigationIcon?.mutate()?.setTint(tint)
        }
        return result
    }

    private fun getToolbarAccentTint(): Int? {
        return when (ThemeHelper.getUiStyle()) {
            ThemeHelper.UI_STYLE_TERMINAL -> Color.parseColor("#00FF88")
            ThemeHelper.UI_STYLE_NOTHING -> Color.WHITE
            ThemeHelper.UI_STYLE_GLASS -> Color.parseColor("#F5F8FF")
            else -> null
        }
    }

    private fun applyAppBarStyle() {
        when (ThemeHelper.getUiStyle()) {
            ThemeHelper.UI_STYLE_GLASS -> {
                window.setBackgroundDrawableResource(R.drawable.bg_glass_gradient)
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
                toolbarContainer.setBackgroundColor(Color.TRANSPARENT)
                toolbarContainer.setStatusBarForegroundColor(Color.TRANSPARENT)
                toolbarContainer.isLiftOnScroll = false
                toolbarContainer.elevation = 0f
                toolbarContainer.stateListAnimator = null
                toolbar.setBackgroundColor(Color.TRANSPARENT)
                toolbar.setTitleTextColor(Color.parseColor("#F5F8FF"))
                toolbar.overflowIcon?.mutate()?.setTint(Color.parseColor("#F5F8FF"))
                toolbar.navigationIcon?.mutate()?.setTint(Color.parseColor("#F5F8FF"))
            }
            ThemeHelper.UI_STYLE_TERMINAL -> {
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
                toolbarContainer.setBackgroundColor(Color.BLACK)
                toolbarContainer.setStatusBarForegroundColor(Color.BLACK)
                toolbarContainer.isLiftOnScroll = false
                toolbarContainer.elevation = 0f
                toolbarContainer.stateListAnimator = null
                toolbar.setBackgroundColor(Color.BLACK)
                toolbar.setTitleTextColor(Color.parseColor("#00FF88"))
                toolbar.overflowIcon?.mutate()?.setTint(Color.parseColor("#00FF88"))
                toolbar.navigationIcon?.mutate()?.setTint(Color.parseColor("#00FF88"))
            }
            ThemeHelper.UI_STYLE_NOTHING -> {
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
                toolbarContainer.setBackgroundColor(Color.BLACK)
                toolbarContainer.setStatusBarForegroundColor(Color.BLACK)
                toolbarContainer.isLiftOnScroll = false
                toolbarContainer.elevation = 0f
                toolbarContainer.stateListAnimator = null
                toolbar.setBackgroundColor(Color.BLACK)
                toolbar.setTitleTextColor(Color.WHITE)
                toolbar.overflowIcon?.mutate()?.setTint(Color.WHITE)
                toolbar.navigationIcon?.mutate()?.setTint(Color.WHITE)
            }
        }
        toolbar.post { applyToolbarTypography() }
    }

    private fun applyToolbarTypography() {
        val uiStyle = ThemeHelper.getUiStyle()
        if (uiStyle != ThemeHelper.UI_STYLE_TERMINAL && uiStyle != ThemeHelper.UI_STYLE_NOTHING) {
            return
        }
        for (i in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(i)
            if (child is TextView) {
                when (uiStyle) {
                    ThemeHelper.UI_STYLE_TERMINAL -> {
                        child.typeface = Typeface.MONOSPACE
                        child.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        child.letterSpacing = 0.06f
                    }
                    ThemeHelper.UI_STYLE_NOTHING -> {
                        child.isAllCaps = true
                        child.letterSpacing = 0.16f
                        child.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    }
                }
            }
        }
    }

    @LayoutRes
    open fun getLayoutId(): Int {
        return R.layout.appbar_activity
    }

    override fun setContentView(layoutResID: Int) {
        layoutInflater.inflate(layoutResID, rootView, true)
        rootView.bringChildToFront(toolbarContainer)
    }

    override fun setContentView(view: View?) {
        setContentView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun setContentView(view: View?, params: ViewGroup.LayoutParams?) {
        rootView.addView(view, 0, params)
    }

}

abstract class AppBarFragmentActivity : AppBarActivity() {

    abstract fun createFragment(): Fragment

    override fun getLayoutId(): Int = R.layout.appbar_fragment_activity

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.fragment_container, createFragment())
                .commit()
        }
    }

}
