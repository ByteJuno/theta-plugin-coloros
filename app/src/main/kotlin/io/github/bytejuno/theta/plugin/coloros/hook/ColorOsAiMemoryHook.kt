package io.github.bytejuno.theta.plugin.coloros.hook

import android.content.ContentProvider
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.Binder
import android.os.Bundle
import android.provider.Settings
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryQueryEngine
import io.github.bytejuno.theta.plugin.coloros.memory.ReadOnlyQueryDatabase
import io.github.bytejuno.thetacore.sdk.HookEnvironment
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Modifier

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
    private const val SQLCIPHER_DB_CLASS = "net.zetetic.database.sqlcipher.SQLiteDatabase"
    private const val SUPPORT_OPEN_HELPER_CLASS = "androidx.sqlite.db.SupportSQLiteOpenHelper"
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
            if (method != ColorOsSuiteConfig.AI_MEMORY_BRIDGE_METHOD &&
                method != ColorOsSuiteConfig.AI_MEMORY_BRIDGE_ENCODED) return@beforeOverloadsOrSingle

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
            val enabled = runCatching {
                val value = Settings.Secure.getString(ctx.contentResolver, ColorOsSuiteConfig.KEY_AIMEMORY_ENABLED)
                value == null || ColorOsSuiteConfig.parseEnabled(value, false)
            }.getOrDefault(false)
            if (!enabled) {
                call.returnEarly(responseBundle(errorJson("DISABLED", "ColorOS AI Memory bridge is disabled.")))
                return@beforeOverloadsOrSingle
            }

            val json = runCatching {
                val op = extras?.getString(ColorOsSuiteConfig.AI_MEMORY_ARG_OP).orEmpty()
                val payload = extras?.getString(ColorOsSuiteConfig.AI_MEMORY_ARG_PAYLOAD).orEmpty()
                val args = decodePayload(payload)
                if (args == null || !ColorOsMemoryQueryEngine.validRequest(op, args)) {
                    errorJson("INVALID_ARGUMENT", "Invalid memory request.")
                } else {
                    executeWithLiveDatabase(ctx, env.classLoader, op, args, env)
                }
            }.getOrElse { err ->
                env.logDiagnostic("ColorOsAiMemory error=${err.javaClass.simpleName}")
                errorJson("DB_UNAVAILABLE", "Unable to read ColorOS memory.")
            }
            call.returnEarly(responseBundle(json))
        }
        env.logDiagnostic("ColorOsAiMemoryHook installed=$count")
        return count
    }

    internal fun decodePayload(payload: String): JSONObject? = runCatching {
        if (payload.length !in 2..8192) return null
        val json = if (payload.startsWith("b64.")) {
            java.util.Base64.getUrlDecoder().decode(payload.drop(4)).decodeToString(throwOnInvalidSequence = true)
        } else payload // allow an older host client during upgrade
        JSONObject(json)
    }.getOrNull()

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

    /**
     * Validates that [file] resolves inside [databaseDir] with the exact expected filename.
     * Tolerates Android's standard `/data/data -> /data/user/0` directory symlink while still
     * rejecting database file symlinks that escape the app's own `databases/` directory.
     */
    internal fun isExpectedDatabaseFile(file: File, databaseDir: File): Boolean = runCatching {
        // File.getCanonicalFile does not resolve the leaf symlink on every JVM.
        if (java.nio.file.Files.isSymbolicLink(file.toPath())) return@runCatching false
        val expectedDir = databaseDir.canonicalFile
        val canonical = file.canonicalFile
        canonical.parentFile == expectedDir && canonical.name == file.name
    }.getOrDefault(false)

    private fun executeWithLiveDatabase(
        context: Context,
        loader: ClassLoader?,
        op: String,
        args: JSONObject,
        env: HookEnvironment? = null,
    ): String {
        val file = listOf("ai_memory", "ai_memory.db", "memory.db", "memories.db")
            .map { context.getDatabasePath(it) }.firstOrNull { it.isFile }
            ?: return errorJson("DB_NOT_FOUND", "Memory database missing.")
        val databaseDir = context.getDatabasePath("ai_memory").parentFile
            ?: return errorJson("DB_PATH", "Unexpected database path.")
        if (!isExpectedDatabaseFile(file, databaseDir)) {
            return errorJson("DB_PATH", "Unexpected database path.")
        }
        val canonicalFile = file.canonicalFile
        if (ColorOsMemoryQueryEngine.isPlaintextSqliteFile(canonicalFile)) {
            val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            // Never let Android's default corruption handler delete host-owned files.
            return SQLiteDatabase.openDatabase(canonicalFile.path, null, flags) { _ -> }.use { db ->
                ColorOsMemoryQueryEngine.execute(db, op, args)
            }
        }
        val connection = liveConnection(context, loader ?: context.classLoader, canonicalFile, env)
            ?: return errorJson("DB_ENCRYPTED", "Open ColorOS AI Memory first; no matching active database.")
        return ColorOsMemoryQueryEngine.execute(connection, op, args)
    }

    // Never close() the host app's live database handle.
    private fun liveConnection(
        context: Context,
        loader: ClassLoader,
        file: File,
        env: HookEnvironment? = null,
    ): ReadOnlyQueryDatabase? {
        // 1. Prefer an already-open SQLCipher database handle (zero side effects).
        findActiveSqlCipherConnection(loader, file)?.let { return it }

        // 2. Inspect MemoryDatabase singleton (existing instance first, then cold-start singleton getter).
        val type = runCatching { Class.forName(MEMORY_DB_CLASS, false, loader) }.getOrNull() ?: return null
        val room = resolveRoomInstance(context, type)
        if (room == null) {
            env?.logDiagnostic("ColorOsAiMemory liveConnection: MemoryDatabase instance unavailable")
            return null
        }
        extractSupportDatabase(room, type, file)?.let { return it }

        // 3. Re-check active SQLCipher handles after singleton open helper initialized the DB.
        findActiveSqlCipherConnection(loader, file)?.let { return it }
        env?.logDiagnostic("ColorOsAiMemory liveConnection: no matching open SupportSQLiteDatabase")
        return null
    }

    private fun findActiveSqlCipherConnection(loader: ClassLoader, file: File): ReadOnlyQueryDatabase? = runCatching {
        val cipherClass = Class.forName(SQLCIPHER_DB_CLASS, false, loader)
        val getter = cipherClass.getDeclaredMethod("getActiveDatabases").apply { isAccessible = true }
        val active = getter.invoke(null) as? Collection<*> ?: return null
        for (db in active) {
            if (db == null) continue
            adapter(db, file)?.let { return it }
        }
        null
    }.getOrNull()

    internal fun resolveRoomInstance(context: Context?, dbClass: Class<*>): Any? {
        val singletonField = dbClass.declaredFields.singleOrNull {
            Modifier.isStatic(it.modifiers) && it.type == dbClass
        }
        if (singletonField != null) {
            runCatching {
                singletonField.isAccessible = true
                singletonField.get(null)
            }.getOrNull()?.let { return it }
        }
        if (context == null) return null
        val appCtx = context.applicationContext ?: context
        // Try static Context -> MemoryDatabase getter on dbClass itself.
        findContextFactoryMethod(dbClass, dbClass, requireStatic = true)?.let { method ->
            runCatching {
                method.isAccessible = true
                method.invoke(null, appCtx)
            }.getOrNull()?.let { return it }
        }
        // Try Kotlin Companion object static field (R8 may rename Companion to e.g. MemoryDatabase$a0).
        for (field in dbClass.declaredFields) {
            if (!Modifier.isStatic(field.modifiers)) continue
            if (field.type == dbClass || field.type.isPrimitive || field.type.name.startsWith("java.")) continue
            val companion = runCatching {
                field.isAccessible = true
                field.get(null)
            }.getOrNull() ?: continue
            val factory = findContextFactoryMethod(companion.javaClass, dbClass, requireStatic = false) ?: continue
            runCatching {
                factory.isAccessible = true
                factory.invoke(companion, appCtx)
            }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun findContextFactoryMethod(
        owner: Class<*>,
        returnType: Class<*>,
        requireStatic: Boolean,
    ): java.lang.reflect.Method? {
        val candidates = owner.methods.filter { method ->
            Modifier.isStatic(method.modifiers) == requireStatic &&
                returnType.isAssignableFrom(method.returnType) &&
                method.parameterCount == 1 &&
                Context::class.java.isAssignableFrom(method.parameterTypes[0])
        }
        return candidates.singleOrNull()
    }

    internal fun extractSupportDatabase(
        room: Any,
        dbClass: Class<*>,
        file: File,
    ): ReadOnlyQueryDatabase? {
        val openHelperMethods = dbClass.methods.filter {
            !Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 0 &&
                it.returnType.name == SUPPORT_OPEN_HELPER_CLASS
        }
        val databaseTypes = openHelperMethods.mapNotNull { m ->
            runCatching { m.returnType.getMethod("getReadableDatabase").returnType }.getOrNull()
        }.toSet()
        // First inspect cached volatile database field on RoomDatabase without triggering openHelper.
        var owner: Class<*>? = room.javaClass
        while (owner != null) {
            for (field in owner.declaredFields) {
                if (Modifier.isStatic(field.modifiers) || !Modifier.isVolatile(field.modifiers)) continue
                if (field.type !in databaseTypes && field.type.name != "androidx.sqlite.db.SupportSQLiteDatabase") continue
                val database = runCatching {
                    field.isAccessible = true
                    field.get(room)
                }.getOrNull() ?: continue
                adapter(database, file)?.let { return it }
            }
            owner = owner.superclass
        }
        // Fallback: ask the Room singleton's SupportSQLiteOpenHelper for its readable database handle.
        for (method in openHelperMethods) {
            val openHelper = runCatching {
                method.isAccessible = true
                method.invoke(room)
            }.getOrNull() ?: continue
            val database = runCatching {
                openHelper.javaClass.getMethod("getReadableDatabase").apply { isAccessible = true }.invoke(openHelper)
            }.getOrNull() ?: continue
            adapter(database, file)?.let { return it }
        }
        return null
    }

    internal fun adapter(database: Any, expected: File): ReadOnlyQueryDatabase? {
        val type = database.javaClass
        fun read(name: String) = type.getMethod(name).apply { isAccessible = true }.invoke(database)
        if (read("isOpen") != true) return null
        val path = read("getPath") as? String ?: return null
        if (File(path).canonicalFile != expected.canonicalFile) return null
        val methods = type.methods.filter {
            !Modifier.isStatic(it.modifiers) && it.parameterCount == 2 &&
                it.parameterTypes[0] == String::class.java && Cursor::class.java.isAssignableFrom(it.returnType)
        }
        val method = methods.firstOrNull { it.name == "rawQuery" && it.parameterTypes[1] == Array<String>::class.java }
            ?: methods.firstOrNull { it.name == "query" && it.parameterTypes[1] == Array<Any>::class.java }
            ?: return null
        method.isAccessible = true
        return ReadOnlyQueryDatabase { sql, args ->
            // String[] is also an Object[]; never discard bindings by invoking a SQL-only overload.
            method.invoke(database, sql, args ?: emptyArray<String>()) as Cursor
        }
    }

    private fun responseBundle(json: String): Bundle = Bundle().apply {
        putString(ColorOsSuiteConfig.AI_MEMORY_RESULT_KEY, json)
    }

    private fun errorJson(code: String, message: String): String =
        JSONObject().put("ok", false).put("code", code).put("error", message).toString()
}
