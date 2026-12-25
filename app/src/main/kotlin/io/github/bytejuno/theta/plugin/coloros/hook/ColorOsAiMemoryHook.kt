package io.github.bytejuno.theta.plugin.coloros.hook

import android.content.ContentProvider
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.Binder
import android.os.Bundle
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryQueryEngine
import io.github.bytejuno.theta.plugin.coloros.memory.ReadOnlyQueryDatabase
import io.github.bytejuno.thetacore.sdk.HookEnvironment
import org.json.JSONObject
import java.io.File

/**
 * Hooks `com.oplus.aimemory.provider.DataShareProvider.call` inside `com.oplus.aimemory`
 * to expose a strictly UID-gated read-only query bridge for Theta's ColorOS AI Memory Agent tools.
 *
 * Security boundary:
 * - Only accepts calls for [ColorOsSuiteConfig.AI_MEMORY_BRIDGE_METHOD].
 * - Rejects every caller except ROOT_UID (0) or Theta's own installed UID.
 * - Honors live `theta_coloros_aimemory_enabled` setting before touching any database.
 */
internal object ColorOsAiMemoryHook {
    private const val PROVIDER_CLASS = "com.oplus.aimemory.provider.DataShareProvider"
    private const val MEMORY_DB_CLASS = "com.oplus.aimemory.db.MemoryDatabase"
    private const val ROOT_UID = 0

    fun install(env: HookEnvironment): Int {
        val count = HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = PROVIDER_CLASS,
            methodName = "call",
            fallbackParams = listOf("java.lang.String", "java.lang.String", "android.os.Bundle"),
        ) { call ->
            // DataShareProvider.call may be (String method, String arg, Bundle extras) or
            // (String authority, String method, String arg, Bundle extras) on API 29+.
            val (method, extras) = extractCallMethodAndExtras(call.args) ?: return@beforeOverloadsOrSingle
            if (method != ColorOsSuiteConfig.AI_MEMORY_BRIDGE_METHOD) return@beforeOverloadsOrSingle

            val provider = call.thisObject as? ContentProvider
            val ctx = provider?.context ?: (env.appContext as? Context)
            if (ctx == null) {
                call.returnEarly(responseBundle(errorJson("NO_CONTEXT", "Provider context unavailable.")))
                return@beforeOverloadsOrSingle
            }
            if (!isAuthorizedCaller(ctx)) {
                env.logDiagnostic("ColorOsAiMemory rejected unauthorized uid=${Binder.getCallingUid()}")
                call.returnEarly(responseBundle(errorJson("UNAUTHORIZED", "Caller UID is not permitted.")))
                return@beforeOverloadsOrSingle
            }
            if (!ColorOsSuiteConfig.readFromResolver(ctx.contentResolver).aiMemoryEnabled) {
                call.returnEarly(responseBundle(errorJson("DISABLED", "ColorOS AI Memory bridge is disabled.")))
                return@beforeOverloadsOrSingle
            }

            val op = extras?.getString(ColorOsSuiteConfig.AI_MEMORY_ARG_OP).orEmpty().trim()
            val payloadText = extras?.getString(ColorOsSuiteConfig.AI_MEMORY_ARG_PAYLOAD).orEmpty().ifBlank { "{}" }
            val argsJson = runCatching { JSONObject(payloadText) }.getOrElse { JSONObject() }

            val json = executeWithLiveDatabase(ctx, env.classLoader, op, argsJson)
            env.logDiagnostic("ColorOsAiMemory served op=$op bytes=${json.length}")
            call.returnEarly(responseBundle(json))
        }
        env.logDiagnostic("ColorOsAiMemoryHook installed=$count")
        return count
    }

    private fun extractCallMethodAndExtras(args: Array<Any?>): Pair<String, Bundle?>? {
        return when (args.size) {
            3 -> {
                val method = args[0] as? String ?: return null
                method to (args[2] as? Bundle)
            }
            4 -> {
                val method = args[1] as? String ?: return null
                method to (args[3] as? Bundle)
            }
            else -> null
        }
    }

    private fun isAuthorizedCaller(context: Context): Boolean {
        val callingUid = Binder.getCallingUid()
        if (callingUid == ROOT_UID) return true
        val thetaUid = runCatching {
            context.packageManager.getApplicationInfo(ColorOsSuiteConfig.THETA_PACKAGE, 0).uid
        }.getOrNull()
        return thetaUid != null && callingUid == thetaUid
    }

    private fun executeWithLiveDatabase(
        context: Context,
        loader: ClassLoader?,
        op: String,
        args: JSONObject,
    ): String {
        // 1. Prefer querying the live Room / SupportSQLiteDatabase inside com.oplus.aimemory (handles encrypted DBs).
        val supportDb = resolveLiveSupportDatabase(context, loader)
        if (supportDb != null) {
            val adapter = ReadOnlyQueryDatabase { sql, sel ->
                invokeSupportQuery(supportDb, sql, sel)
            }
            return ColorOsMemoryQueryEngine.execute(adapter, op, args)
        }

        // 2. Fallback to opening plaintext ai_memory database read-only directly inside app sandbox.
        val dbFile = findDatabaseFile(context)
            ?: return errorJson("DB_NOT_FOUND", "ColorOS AI Memory database file was not found.")
        if (!ColorOsMemoryQueryEngine.isPlaintextSqliteFile(dbFile)) {
            return errorJson("DB_ENCRYPTED", "ColorOS AI Memory database is encrypted and live Room handle was unavailable.")
        }
        return SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            ColorOsMemoryQueryEngine.execute(db, op, args)
        }
    }

    private fun resolveLiveSupportDatabase(context: Context, loader: ClassLoader?): Any? = runCatching {
        val dbClass = Class.forName(MEMORY_DB_CLASS, false, loader ?: context.classLoader)
        // Try common singleton getter patterns on Room database classes (getInstance / getDatabase / companion).
        val dbInstance = dbClass.methods.firstOrNull { m ->
            java.lang.reflect.Modifier.isStatic(m.modifiers) &&
                dbClass.isAssignableFrom(m.returnType) &&
                (m.parameterCount == 0 || (m.parameterCount == 1 && Context::class.java.isAssignableFrom(m.parameterTypes[0])))
        }?.let { m ->
            if (m.parameterCount == 0) m.invoke(null) else m.invoke(null, context.applicationContext)
        } ?: findStaticDbField(dbClass) ?: return null

        val openHelper = dbInstance.javaClass.methods.firstOrNull {
            it.name == "getOpenHelper" && it.parameterCount == 0
        }?.invoke(dbInstance) ?: return null

        openHelper.javaClass.methods.firstOrNull {
            it.name == "getReadableDatabase" && it.parameterCount == 0
        }?.invoke(openHelper)
    }.getOrNull()

    private fun findStaticDbField(dbClass: Class<*>): Any? {
        for (field in dbClass.declaredFields) {
            if (java.lang.reflect.Modifier.isStatic(field.modifiers) && dbClass.isAssignableFrom(field.type)) {
                field.isAccessible = true
                field.get(null)?.let { return it }
            }
        }
        return null
    }

    private fun invokeSupportQuery(supportDb: Any, sql: String, args: Array<String>?): Cursor {
        val methods = supportDb.javaClass.methods
        if (args != null && args.isNotEmpty()) {
            val twoArg = methods.firstOrNull {
                it.name == "query" && it.parameterCount == 2 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1].isArray
            }
            if (twoArg != null) {
                val arrayArg: Array<Any> = Array(args.size) { i -> args[i] }
                return twoArg.invoke(supportDb, sql, arrayArg) as Cursor
            }
        }
        val oneArg = methods.firstOrNull {
            it.name == "query" && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
        } ?: throw IllegalStateException("SupportSQLiteDatabase.query(String) unavailable")
        return oneArg.invoke(supportDb, sql) as Cursor
    }

    private fun findDatabaseFile(context: Context): File? {
        val dbDir = context.getDatabasePath("ai_memory").parentFile ?: return null
        val candidates = listOf("ai_memory", "ai_memory.db", "memory.db", "memories.db")
        for (name in candidates) {
            val file = File(dbDir, name)
            if (file.isFile && file.length() > 0L) return file
        }
        return dbDir.listFiles()?.firstOrNull {
            it.isFile && it.name.contains("memory", ignoreCase = true) && !it.name.endsWith("-wal") && !it.name.endsWith("-shm") && !it.name.endsWith("-journal")
        }
    }

    private fun responseBundle(json: String): Bundle = Bundle().apply {
        putString(ColorOsSuiteConfig.AI_MEMORY_RESULT_KEY, json)
    }

    private fun errorJson(code: String, message: String): String =
        JSONObject().put("ok", false).put("code", code).put("error", message).toString()
}
