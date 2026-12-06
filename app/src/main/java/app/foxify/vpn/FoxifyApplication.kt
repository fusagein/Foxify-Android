package app.foxify.vpn

import android.app.Application
import android.content.Context
import app.foxify.vpn.data.FoxifyStore
import app.foxify.vpn.data.UsageTracker
import app.foxify.vpn.network.ControlPlaneHttp
import app.foxify.vpn.network.DiagnosticsRunner
import app.foxify.vpn.network.FastlyChallengeSolver
import app.foxify.vpn.network.FirefoxAccountsClient
import app.foxify.vpn.network.GuardianClient
import app.foxify.vpn.network.ServerDirectoryRepository
import app.foxify.vpn.vpn.ExitIpVerifier
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class FoxifyAppContainer(context: Context) {

    private val appContext = context.applicationContext
    private val libboxInitialized = AtomicBoolean(false)

    val store = FoxifyStore(appContext)
    val usageTracker = UsageTracker(File(appContext.filesDir, "usage_stats.json"))
    val controlHttp = ControlPlaneHttp(appContext)
    val fastlySolver = FastlyChallengeSolver(controlHttp)
    val fxaClient = FirefoxAccountsClient(store, controlHttp, fastlySolver)
    val guardianClient = GuardianClient(fxaClient, store, controlHttp, fastlySolver)
    val directoryRepo = ServerDirectoryRepository(
        cacheFile = File(appContext.filesDir, "mozilla_serverlist_cache.json"),
        controlHttp = controlHttp
    )
    val diagnosticsRunner = DiagnosticsRunner(appContext, controlHttp, directoryRepo)
    val exitIpVerifier = ExitIpVerifier()

    fun ensureLibboxInitialized() {
        if (libboxInitialized.compareAndSet(false, true)) {
            val baseDir = File(appContext.filesDir, "libbox").apply { mkdirs() }
            val workDir = File(appContext.filesDir, "libbox/work").apply { mkdirs() }
            val tempDir = File(appContext.cacheDir, "libbox_tmp").apply { mkdirs() }
            Libbox.setLocale(Locale.US.toLanguageTag())
            Libbox.setup(
                SetupOptions().apply {
                    basePath = baseDir.absolutePath
                    workingPath = workDir.absolutePath
                    tempPath = tempDir.absolutePath
                    fixAndroidStack = true
                    logMaxLines = 200
                    debug = false
                }
            )
        }
    }
}

class FoxifyApplication : Application() {

    lateinit var container: FoxifyAppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = FoxifyAppContainer(this)
    }
}
