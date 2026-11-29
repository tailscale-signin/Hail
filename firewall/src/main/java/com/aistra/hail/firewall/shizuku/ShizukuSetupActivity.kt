package com.aistra.hail.firewall.shizuku

import android.os.Bundle
import android.widget.TextView
import com.aistra.hail.firewall.ui.BaseActivity
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.google.android.material.button.MaterialButton
import com.google.android.material.appbar.MaterialToolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.enableEdgeToEdge
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.utils.ShizukuPackageResolver

class ShizukuSetupActivity : BaseActivity() {

    private lateinit var viewPager: ViewPager2
    private lateinit var tabLayout: TabLayout
    private lateinit var descriptionView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.hail_fw_activity_shizuku_setup)

        val root = findViewById<android.view.View>(R.id.hail_fw_shizukuSetupRoot)
        val toolbar = findViewById<MaterialToolbar>(R.id.hail_fw_toolbar)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val toolbarParams = toolbar.layoutParams as android.view.ViewGroup.MarginLayoutParams
            toolbarParams.topMargin = systemBars.top
            toolbar.layoutParams = toolbarParams
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, systemBars.bottom)
            insets
        }

        val typedValue = android.util.TypedValue()
        val theme = theme
        theme.resolveAttribute(com.google.android.material.R.attr.colorOnSurface, typedValue, true)
        val onSurfaceColor = typedValue.data
        toolbar.setTitleTextColor(onSurfaceColor)
        toolbar.navigationIcon?.setTint(onSurfaceColor)
        toolbar.setNavigationOnClickListener { finish() }

        viewPager = findViewById(R.id.hail_fw_shizukuViewPager)
        tabLayout = findViewById(R.id.hail_fw_shizukuTabLayout)
        descriptionView = findViewById(R.id.hail_fw_shizukuSlideDescription)

        val slides = loadSlides()

        viewPager.adapter = ShizukuSlideAdapter(slides, this)
        descriptionView.text = slides.firstOrNull()?.description ?: ""

        TabLayoutMediator(tabLayout, viewPager) { _, _ -> }.attach()

        val prev = findViewById<MaterialButton>(R.id.hail_fw_prevButton)
        val next = findViewById<MaterialButton>(R.id.hail_fw_nextButton)

        val tvPrimaryContainer = android.util.TypedValue()
        theme.resolveAttribute(com.google.android.material.R.attr.colorPrimaryContainer, tvPrimaryContainer, true)
        val colorPrimaryContainer = tvPrimaryContainer.data
        val tvOnPrimaryContainer = android.util.TypedValue()
        theme.resolveAttribute(com.google.android.material.R.attr.colorOnPrimaryContainer, tvOnPrimaryContainer, true)
        val colorOnPrimaryContainer = tvOnPrimaryContainer.data

        prev.setBackgroundColor(colorPrimaryContainer)
        prev.setTextColor(colorOnPrimaryContainer)
        next.setBackgroundColor(colorPrimaryContainer)
        next.setTextColor(colorOnPrimaryContainer)

        prev.setOnClickListener {
            if (viewPager.currentItem > 0) viewPager.currentItem = viewPager.currentItem - 1
        }

        next.setOnClickListener {
            if (viewPager.currentItem < (slides.size - 1)) {
                viewPager.currentItem = viewPager.currentItem + 1
            } else {
                ShizukuPackageResolver.launch(this)
                finish()
            }
        }

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                descriptionView.text = slides.getOrNull(position)?.description ?: ""
                next.setText(if (position == slides.lastIndex) R.string.hail_fw_open_shizuku else R.string.hail_fw_next)
            }
        })
    }

    private fun loadSlides(): List<ShizukuSlide> {
        val slides = mutableListOf<ShizukuSlide>()
        try {
            val rawAssets = assets.list("shizuku_setup") ?: emptyArray()
            val assetFiles = rawAssets.sortedWith(compareBy { filename ->
                Regex("(\\d+)").find(filename)?.value?.toIntOrNull() ?: Int.MAX_VALUE
            })

            if (assetFiles.isNotEmpty()) {
                for ((index, file) in assetFiles.withIndex()) {
                    if (index >= 11) break
                    val descRes = resources.getIdentifier("hail_fw_shizuku_step_${index + 1}", "string", packageName)
                    val desc = if (descRes != 0) getString(descRes) else ""
                    slides.add(ShizukuSlide(file, desc))
                }
                return slides
            }
        } catch (_: Exception) {
        }

        return slides
    }
}
