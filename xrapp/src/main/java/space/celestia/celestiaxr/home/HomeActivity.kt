package space.celestia.celestiaxr.home

import android.app.Activity
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import dagger.hilt.android.AndroidEntryPoint
import space.celestia.celestia.AppCore
import space.celestia.celestiaui.compose.Mdc3Theme
import space.celestia.celestiaui.compose.ScriptSystemAccessDialog
import space.celestia.celestiaui.compose.ScriptTextDialog
import space.celestia.celestiaxr.di.PanelState
import space.celestia.celestiaxr.tool.ToolActivity
import javax.inject.Inject

@AndroidEntryPoint
class HomeActivity: AppCompatActivity() {
    @Inject
    lateinit var appCore: AppCore

    @PanelState
    @Inject
    lateinit var panelState: MutableState<Boolean>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            Mdc3Theme {
                ScriptSystemAccessDialog(appCore, resumedOnly = true)
                ScriptTextDialog(appCore, resumedOnly = true)
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    HomeScreen(innerPadding)
                }
            }
        }
        onPanelCreated(this, panelState)
    }

    override fun onResume() {
        super.onResume()
        ToolActivity.clearSavedPages()
    }

    override fun onDestroy() {
        super.onDestroy()
        onPanelDestroyed(this, panelState)
    }

    companion object {
        private var openedActivityCount = 0
        private val openInstances = mutableListOf<Activity>()

        fun onPanelCreated(activity: Activity, panelState: MutableState<Boolean>) {
            ToolActivity.clearRestorePending()
            openedActivityCount += 1
            openInstances.add(activity)
            if (openedActivityCount == 1) {
                panelState.value = true
            }
        }

        fun onPanelDestroyed(activity: Activity, panelState: MutableState<Boolean>) {
            openInstances.remove(activity)
            openedActivityCount -= 1
            if (openedActivityCount == 0) {
                panelState.value = false
            }
        }

        // Called by XRActivity right before it kills the process so the Quest
        // panel host doesn't keep the last (about-to-be-stale) surface buffer
        // visible after the JVM exits.
        fun finishAll() {
            for (activity in openInstances.toList()) {
                activity.finish()
            }
        }
    }
}