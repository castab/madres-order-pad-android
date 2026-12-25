package com.madrestacoshop.orderpad

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.madrestacoshop.orderpad.ui.OrderScreen
import com.madrestacoshop.orderpad.ui.OrderViewModel
import com.madrestacoshop.orderpad.ui.theme.OrderPadTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val REFRESH_MS = 10_000L

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        // Nobody should have to wake the tablet between customers. Only lasts while the app shows.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val station = (application as OrderPadApp).station
        val viewModel = ViewModelProvider(
            this,
            viewModelFactory { initializer { OrderViewModel(station) } },
        )[OrderViewModel::class.java]

        setContent { OrderPadTheme { OrderScreen(viewModel) } }

        // While on screen: keep Today right across 4 AM and the printer status current, and
        // ask about a print whose answer was lost. None of this ever prints.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    station.refresh()
                    delay(REFRESH_MS)
                }
            }
        }
    }
}
