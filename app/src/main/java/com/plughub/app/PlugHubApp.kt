package com.plughub.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import com.plughub.app.control.DeviceController
import com.plughub.app.schedule.AppScheduler
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class PlugHubApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var controller: DeviceController
    @Inject lateinit var scheduler: AppScheduler

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        // Poll / hold push connections only while the app is visible.
        ProcessLifecycleOwner.get().lifecycle.addObserver(controller)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { scheduler.rearmAll() }
    }
}
