package io.github.lucje81.homeyauto.car

import android.content.Intent
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.github.lucje81.homeyauto.data.ServerStore

/** Android Auto starts this when the app is opened in the car. */
class HomeyCarAppService : CarAppService() {
    // Installed by hand, for its owner: any Android Auto host may connect. (An app from the Play Store would check
    // the host's signature here.)
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onCreateSession(): Session = HomeySession()
}

/** One drive: the live dashboard follows the car's connection (started while the app is shown in the car). */
class HomeySession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        val live = LiveDashboard(ServerStore(carContext), lifecycleScope)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = live.start()
            override fun onStop(owner: LifecycleOwner) = live.stop()
        })
        return HomeScreen(carContext, live)
    }
}
