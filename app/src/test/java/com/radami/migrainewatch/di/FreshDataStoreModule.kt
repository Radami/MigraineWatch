package com.radami.migrainewatch.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.radami.migrainewatch.data.preferences.UserPreferences
import dagger.Module
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.UUID
import javax.inject.Singleton

/**
 * A new preferences store for every test. The app's `preferencesDataStore` delegate keeps one
 * store for the whole process, so without this a journey would start with whatever the one
 * before it left behind: a changed sensitivity, a question already answered.
 */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [DataStoreModule::class])
object FreshDataStoreModule {

    /** Each test's own file: DataStore refuses two live stores on one file. */
    private fun storeFileName(): String = "user_prefs_${UUID.randomUUID()}.preferences_pb"

    @Provides
    @Singleton
    fun provideDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) {
            context.filesDir.resolve(storeFileName())
        }

    @Provides
    @Singleton
    fun provideUserPreferences(dataStore: DataStore<Preferences>): UserPreferences =
        UserPreferences(dataStore)
}
