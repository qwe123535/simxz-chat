package com.simplechat.app

import android.app.Application
import android.content.Context
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.LocaleHelper
import com.simplechat.app.data.Res
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.db.AppDatabase
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.SseClient
import com.simplechat.app.net.anthropic.AnthropicApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

class App : Application() {

    lateinit var container: AppContainer
        private set

    override fun attachBaseContext(newBase: Context) {
        // 先按语言设置包一层：数据层 / ViewModel 取词（Res）都走这条路。
        // wrapAppBase 会把**未包装**的 base 记给 LocaleHelper —— 换语言后 Res 要从它现算。
        super.attachBaseContext(LocaleHelper.wrapAppBase(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        com.simplechat.app.data.StartupTrace.mark(this, "app.onCreate")
        com.simplechat.app.data.CrashDiagnostics.install(this)
        Res.init(this)
        container = AppContainer(this)
        com.simplechat.app.data.StartupTrace.mark(this, "app.container")

        /*
         * 几个进程级开关必须在第一个界面 / 第一条网络请求之前从磁盘取到真值。
         * 早先它们只在 ChatViewModel 构造时才同步，导致两个问题：
         * ① 引导页在 ViewModel 之前就能发请求，用户关掉的明文 HTTP 开关被默认值放行；
         * ② 通知/后台保活在冷启动时拿到默认 true，与用户设置不符。
         * DataStore 的第一次读取很快（就是一次文件读），放在主线程这里最稳。
         */
        val boot = runCatching {
            runBlocking { container.settingsStore.flow.first() }
        }.getOrNull()
        if (boot != null) {
            com.simplechat.app.net.NetworkPolicy.allowAnyHttp = boot.allowAnyHttp
            com.simplechat.app.data.BackgroundGeneration.enabled = boot.generationNotification
            com.simplechat.app.data.BackgroundGeneration.keepAwake = boot.keepAliveWakeLock
            com.simplechat.app.data.BackgroundGeneration.silentAudio = boot.keepAliveFakeAudio
        }

        // 「后台继续生成」的前台服务需要 application context（见 BackgroundGeneration）
        com.simplechat.app.data.BackgroundGeneration.install(this)

        // 把 v1.7 之前留在 DataStore 里的**明文** API Key 就地加密。
        // 一次性动作，放在进程启动时做，不与任何界面竞争。
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                container.settingsStore.migrateLegacyApiKey()
                container.settingsStore.migrateApiProfiles()
            }.onFailure { android.util.Log.w("SimpleChat/Settings", "Configuration migration failed: ${it.javaClass.simpleName}") }
        }

        /*
         * 启动期回收没人引用的落盘图片。
         *
         * 正常删除会连文件一起清，但进程在删除中途被杀时会留下"引用没了、文件还在"
         * 的残渣 —— 它们永远不再被显示，却一直占空间（`TODO.md` 记着这条）。
         * 放在 IO 协程里、且自身有七天一次的节流，所以不影响冷启动：
         * 绝大多数启动只读一个时间戳就返回。
         */
        CoroutineScope(Dispatchers.IO).launch {
            // 具名传参：database 是第二个参数，尾随 lambda 会落到最后一个参数 now 上
            runCatching {
                com.simplechat.app.data.StorageUsage.sweepOrphans(
                    context = this@App,
                    database = { container.database },
                )
            }
                .onFailure { android.util.Log.w("SimpleChat/Storage", "Orphan sweep failed: ${it.javaClass.simpleName}") }
        }
    }
}

/**
 * 手写依赖容器。不引入 Hilt / Koin —— 依赖少到这程度，框架是负担。
 * 各 Store 与 Repository 随里程碑逐步填充。
 */
class AppContainer(private val app: Application) {

    val json: Json by lazy { ChatApi.defaultJson() }

    val httpClient: OkHttpClient by lazy { ChatApi.defaultClient() }

    private val sseClient: SseClient by lazy { SseClient(httpClient, json) }

    private val anthropicApi: AnthropicApi by lazy { AnthropicApi(httpClient, json) }

    val chatApi: ChatApi by lazy { ChatApi(httpClient, sseClient, anthropicApi, json) }

    val settingsStore: SettingsStore by lazy { SettingsStore(app) }

    val database: AppDatabase by lazy { AppDatabase.build(app) }

    val chatRepository: ChatRepository by lazy { ChatRepository(database, app) }

    /**
     * OpenCode Go 的路由标识（`x-opencode-session`），安装级稳定即可。
     * 后续会持久化到 DataStore，避免每次启动变化。
     */
    val openCodeSessionId: String by lazy { java.util.UUID.randomUUID().toString() }
}
