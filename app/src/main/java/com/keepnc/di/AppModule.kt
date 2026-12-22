package com.keepnc.di

import android.content.Context
import androidx.work.WorkManager
import com.google.gson.Gson
import com.keepnc.BuildConfig
import com.keepnc.data.auth.TokenStorage
import com.keepnc.data.local.AppDatabase
import com.keepnc.data.local.NoteDao
import com.keepnc.data.remote.AuthInterceptor
import com.keepnc.data.remote.NotesApi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

/**
 * Main Hilt dependency injection module.
 *
 * BEGINNER NOTE: @InstallIn(SingletonComponent::class) means these bindings
 * live as long as the Application does — they are created once and shared everywhere.
 *
 * IMPORTANT — Dynamic base URL:
 * Retrofit requires a base URL at construction time, while the Nextcloud server URL
 * is only known after Login Flow v2 succeeds (or changes on account switch).
 * We initialize Retrofit with the stored URL (or a placeholder URL when logged out)
 * and rely on [AuthInterceptor] to dynamically rewrite the scheme, host, port, and
 * base path on every request using the latest credentials from [TokenStorage].
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideGson(): Gson = Gson()

    /**
     * Unauthenticated OkHttpClient — used by LoginFlowService, which runs before credentials exist.
     * Note: Relies on Android's default platform TrustManager, which honors
     * network_security_config.xml (system + user-installed CAs for self-signed certificates).
     */
    @Provides
    @Singleton
    @Named("unauthenticated")
    fun provideUnauthenticatedOkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(
                HttpLoggingInterceptor().apply {
                    level = if (BuildConfig.DEBUG) {
                        HttpLoggingInterceptor.Level.BASIC
                    } else {
                        HttpLoggingInterceptor.Level.NONE
                    }
                }
            )
            .build()

    /**
     * Authenticated OkHttpClient — used by Retrofit to call Notes API.
     * Note: Relies on Android's default platform TrustManager, which honors
     * network_security_config.xml (system + user-installed CAs for self-signed certificates).
     */
    @Provides
    @Singleton
    fun provideOkHttpClient(authInterceptor: AuthInterceptor): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(authInterceptor)
            .addInterceptor(
                HttpLoggingInterceptor().apply {
                    level = if (BuildConfig.DEBUG) {
                        HttpLoggingInterceptor.Level.BODY
                    } else {
                        HttpLoggingInterceptor.Level.NONE
                    }
                    redactHeader("Authorization")
                }
            )
            .build()

    @Provides
    @Singleton
    fun provideRetrofit(
        okHttpClient: OkHttpClient,
        gson: Gson,
        tokenStorage: TokenStorage
    ): Retrofit {
        // Build the Notes API base URL from stored server URL, or use a placeholder.
        // AuthInterceptor rewrites outbound requests dynamically using TokenStorage.
        val baseUrl = tokenStorage.getServerUrl()
            ?.let { com.keepnc.data.remote.ServerUrlUtils.normalizeServerUrl(it) }
            ?.let { "$it/index.php/apps/notes/api/v1/" }
            ?: "https://placeholder.invalid/index.php/apps/notes/api/v1/"

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
    }

    @Provides
    @Singleton
    fun provideNotesApi(retrofit: Retrofit): NotesApi =
        retrofit.create(NotesApi::class.java)

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        androidx.room.Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            AppDatabase.DATABASE_NAME
        ).addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3).build()

    @Provides
    @Singleton
    fun provideNoteDao(database: AppDatabase): NoteDao = database.noteDao()

    /**
     * Provide WorkManager so Hilt can inject it.
     *
     * We use WorkManager.getInstance() rather than letting Hilt construct it,
     * because WorkManager is already initialised by [KeepNcApp] via
     * [Configuration.Provider] with our custom HiltWorkerFactory.
     * Creating a second instance would break SyncWorker injection.
     */
    @Provides
    @Singleton
    fun provideWorkManager(@ApplicationContext context: Context): WorkManager =
        WorkManager.getInstance(context)
}
