package com.plughub.app.di

import android.content.Context
import androidx.room.Room
import com.plughub.app.control.DeviceController
import com.plughub.app.data.AppDatabase
import com.plughub.app.data.DeviceRepository
import com.plughub.app.data.SettingsRepository
import com.plughub.app.diagnostics.DiagnosticsLog
import com.plughub.core.control.CommandRunner
import com.plughub.core.driver.DriverRegistry
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "plughub.db").build()

    @Provides @Singleton
    fun drivers(log: DiagnosticsLog): DriverRegistry = DriverRegistry.default(log)

    @Provides @Singleton
    fun commandRunner(log: DiagnosticsLog): CommandRunner = CommandRunner(log)
}

/** Access for components Hilt can't inject directly (Glance widget, tile actions). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AppEntryPoint {
    fun controller(): DeviceController
    fun repository(): DeviceRepository
    fun settings(): SettingsRepository
}
