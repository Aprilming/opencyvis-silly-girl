package ai.sillygirl.sandbox

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.TimeZone
import kotlin.math.abs

/**
 * PRoot configuration holder and command builder.
 *
 * Ported from OpenMinis (com.openminis.app.sandbox.PRootKernel). PRoot is
 * process-per-command on Android (there is no persistent guest kernel), so
 * this object holds the boot state, environment and bind mounts shared by the
 * agent's shell and the interactive terminal.
 */
object PRootKernel {

    private const val TAG = "PRootKernel"

    @Volatile
    var isBooted: Boolean = false
        private set

    /** Path to native library directory (for LD_LIBRARY_PATH). */
    @Volatile
    var nativeLibDir: String = ""
        private set

    @Volatile
    var prootLoaderPath: String = ""
        private set

    @Volatile
    var prootLoader32Path: String = ""
        private set

    private lateinit var rootfsManager: RootfsManager

    /** Serializes [boot]; the flag alone would be a check-then-act race. */
    private val bootMutex = Mutex()

    /** Custom environment variables injected into every proot command. */
    val customEnvironment: MutableMap<String, String> = linkedMapOf()

    /**
     * Global bind mounts: Linux path -> host filesystem path. Per-session
     * mounts live in each shell's own argv (see [SessionMounts]) so one
     * session can never change what another session sees.
     */
    val bindMounts: MutableMap<String, String> = linkedMapOf()

    /**
     * Initialize the PRoot environment: install rootfs + proot binary.
     * [variant] is only used when nothing is installed yet; an existing
     * installation is kept.
     */
    suspend fun boot(context: Context, variant: RootfsVariant? = null) {
        if (isBooted) return
        bootMutex.withLock {
            if (isBooted) return@withLock
            bootLocked(context.applicationContext, variant)
        }
    }

    private suspend fun bootLocked(context: Context, variant: RootfsVariant?) {
        rootfsManager = RootfsManager.getInstance(context)
        rootfsManager.installIfNeeded(variant ?: RootfsVariant.DEFAULT)
        rootfsManager.installProotIfNeeded()
        rootfsManager.applyDefaultMountOverlay()
        // The overlay restores the shipped pip.conf / repositories, so any
        // user-chosen mirror must be written again after it runs.
        MirrorManager.applyAllActiveMirrors(context)
        rootfsManager.refreshDns()

        nativeLibDir = rootfsManager.nativeLibDir.absolutePath

        val loaderPath = File(rootfsManager.nativeLibDir, "libproot-loader.so")
        val loader32Path = File(rootfsManager.nativeLibDir, "libproot-loader32.so")
        if (loaderPath.exists()) prootLoaderPath = loaderPath.absolutePath
        if (loader32Path.exists()) prootLoader32Path = loader32Path.absolutePath

        customEnvironment.putIfAbsent(
            "PATH",
            "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/opt/bin",
        )
        customEnvironment.putIfAbsent("HOME", "/root")
        customEnvironment.putIfAbsent("ENV", "/etc/profile")
        customEnvironment.putIfAbsent("CHARSET", "UTF-8")
        customEnvironment.putIfAbsent("NO_COLOR", "1")
        customEnvironment.putIfAbsent("PYTHONDONTWRITEBYTECODE", "1")
        customEnvironment.putIfAbsent("GOMAXPROCS", "2")
        customEnvironment.putIfAbsent("UV_LINK_MODE", "symlink")
        if (!customEnvironment.containsKey("GIT_CONFIG_COUNT")) {
            customEnvironment["GIT_CONFIG_COUNT"] = "1"
            customEnvironment["GIT_CONFIG_KEY_0"] = "core.createObject"
            customEnvironment["GIT_CONFIG_VALUE_0"] = "rename"
        }
        customEnvironment["TZ"] = posixTz()
        customEnvironment.putAll(systemProxyEnv(context))

        registerGlobalBindMounts(context)
        installShellWrappers(rootfsManager.rootfsDir)

        isBooted = true
        Log.i(
            TAG,
            "booted rootfs=${rootfsManager.rootfsDir.absolutePath} " +
                "nativeLibDir=$nativeLibDir loader=$prootLoaderPath bindMounts=${bindMounts.size}",
        )
    }

    /** Mark the kernel unbooted after the rootfs was replaced/reset. */
    fun resetBootState() {
        isBooted = false
    }

    fun addBindMount(linuxPath: String, hostPath: String) {
        if (SessionMounts.isPerSessionPath(linuxPath)) {
            Log.e(TAG, "refusing per-session bind mount in global table: $linuxPath -> $hostPath")
            return
        }
        bindMounts[linuxPath] = hostPath
    }

    fun removeBindMount(linuxPath: String) {
        bindMounts.remove(linuxPath)
    }

    fun clearBindMounts() {
        bindMounts.clear()
    }

    /**
     * Register the shared host directories so both the agent's shell and the
     * terminal see the same persistent files.
     */
    fun registerGlobalBindMounts(context: Context) {
        val globalBase = File(context.filesDir, "sillygirl-global")
        listOf("shared", "memory", "skills").forEach { subdir ->
            val hostDir = File(globalBase, subdir).also { it.mkdirs() }
            bindMounts["/var/sillygirl/$subdir"] = hostDir.absolutePath
        }
    }

    /** Build a proot command line for a one-shot `sh -c` invocation. */
    fun buildProotCommand(shellCommand: String): List<String> {
        check(isBooted) { "PRootKernel.boot() must be called before building commands" }
        val cmd = buildProotPrefix()
        addGlobalBindMounts(cmd)
        cmd.add("/bin/sh")
        cmd.add("-c")
        cmd.add(shellCommand)
        Log.d(TAG, "proot cmd: ${cmd.take(cmd.size - 1).joinToString(" ")} <shellCommand ${shellCommand.length} bytes>")
        return cmd
    }

    /** Build a proot command line for the interactive login shell. */
    fun buildInteractiveCommand(): List<String> {
        check(isBooted) { "PRootKernel.boot() must be called before building commands" }
        val cmd = buildProotPrefix()
        addGlobalBindMounts(cmd)
        cmd.add("/bin/sh")
        cmd.add("-l")
        cmd.add("-i")
        return cmd
    }

    private fun buildProotPrefix(): MutableList<String> {
        val cmd = mutableListOf<String>()
        cmd.add(rootfsManager.prootBinary.absolutePath)
        // Fake root inside the guest.
        cmd.add("-0")
        // Android refuses cross-directory hardlinks for app uids; translate
        // link() to symlink() so `apk add` can install busybox applets.
        cmd.add("--link2symlink")
        cmd.add("-r")
        cmd.add(rootfsManager.rootfsDir.absolutePath)
        cmd.add("-b"); cmd.add("/dev")
        cmd.add("-b"); cmd.add("/proc")
        cmd.add("-b"); cmd.add("/sys")
        cmd.add("-w"); cmd.add("/root")
        // Android's untrusted_app domain may not open AF_NETLINK. Answer
        // rtnetlink with an empty interface list so Go tools can start.
        cmd.add("--fake-netlink")
        return cmd
    }

    private fun addGlobalBindMounts(cmd: MutableList<String>) {
        for ((linuxPath, hostPath) in bindMounts) {
            cmd.add("-b")
            cmd.add("$hostPath:$linuxPath")
        }
    }

    /** Environment required by every proot invocation. */
    fun baseEnvironment(context: Context): Map<String, String> {
        val env = linkedMapOf<String, String>()
        env["PROOT_TMP_DIR"] = getProotTmpDir(context).absolutePath
        if (nativeLibDir.isNotEmpty()) env["LD_LIBRARY_PATH"] = nativeLibDir
        if (prootLoaderPath.isNotEmpty()) env["PROOT_LOADER"] = prootLoaderPath
        if (prootLoader32Path.isNotEmpty()) env["PROOT_LOADER_32"] = prootLoader32Path
        env.putAll(customEnvironment)
        return env
    }

    /**
     * Build a POSIX TZ string from the current system timezone.
     * UTC+8 -> "LCL-8"; UTC+5:30 -> "LCL-5:30".
     */
    fun posixTz(): String {
        val offsetMs = TimeZone.getDefault().getOffset(System.currentTimeMillis())
        val secs = offsetMs / 1000L
        val hrs = (secs / 3600).toInt()
        val mins = ((abs(secs) % 3600) / 60).toInt()
        val posixHrs = -hrs
        val sign = if (posixHrs >= 0) "+" else "-"
        return if (mins != 0) "LCL$sign${abs(posixHrs)}:${"%02d".format(mins)}"
        else "LCL$sign${abs(posixHrs)}"
    }

    fun updateTimezone(): String {
        val tz = posixTz()
        customEnvironment["TZ"] = tz
        return tz
    }

    private val PROXY_KEYS = listOf(
        "http_proxy", "https_proxy", "HTTP_PROXY", "HTTPS_PROXY", "no_proxy", "NO_PROXY",
    )
    private const val PROXY_NO_PROXY = "localhost,127.0.0.1,::1"

    fun systemProxyEnv(context: Context): Map<String, String> {
        val proxyUri = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val info = cm?.defaultProxy
            if (info != null && info.host.isNotBlank() && info.port > 0) {
                "http://${info.host}:${info.port}"
            } else ""
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to read system proxy: ${t.message}")
            ""
        }
        val out = linkedMapOf<String, String>()
        for (key in PROXY_KEYS) {
            out[key] = when (key) {
                "no_proxy", "NO_PROXY" -> if (proxyUri.isNotEmpty()) PROXY_NO_PROXY else ""
                else -> proxyUri
            }
        }
        return out
    }

    fun updateProxy(context: Context): Map<String, String> {
        val env = systemProxyEnv(context)
        customEnvironment.putAll(env)
        return env
    }

    /**
     * Resolve a guest Linux path to a host file through the bind-mount table,
     * falling back to the rootfs itself.
     */
    fun resolveHostPath(linuxPath: String): File? {
        val sorted = bindMounts.keys.sortedByDescending { it.length }
        for (mountPoint in sorted) {
            if (linuxPath == mountPoint || linuxPath.startsWith("$mountPoint/")) {
                val hostBase = bindMounts[mountPoint]!!
                val relativePath = linuxPath.removePrefix(mountPoint).removePrefix("/")
                return if (relativePath.isEmpty()) File(hostBase) else File(hostBase, relativePath)
            }
        }
        if (!::rootfsManager.isInitialized) return null
        val stripped = linuxPath.removePrefix("/")
        return if (stripped.isEmpty()) rootfsManager.rootfsDir else File(rootfsManager.rootfsDir, stripped)
    }

    internal fun rootfs(): RootfsManager? = if (::rootfsManager.isInitialized) rootfsManager else null

    internal fun getProotTmpDir(context: Context): File {
        val tmpDir = File(context.cacheDir, "proot-tmp")
        tmpDir.mkdirs()
        return tmpDir
    }

    /**
     * busybox `top` walks all of /proc and aborts on the first unreadable
     * /proc/<pid>/stat (Android hidepid/SELinux). Replace it with a ps-backed
     * view scoped to the PIDs this app can actually read.
     */
    private fun installShellWrappers(rootfsDir: File) {
        val binDir = File(rootfsDir, "usr/local/bin").also { it.mkdirs() }
        val topWrapper = File(binDir, "top")
        topWrapper.writeText(
            """#!/bin/sh
            |# Auto-installed by SillyGirl. Android's procfs hides other UIDs, so
            |# emulate `top` with ps over the processes we can inspect.
            |delay=2
            |iters=-1
            |batch=0
            |while [ ${'$'}# -gt 0 ]; do
            |    case "${'$'}1" in
            |        -d) delay=${'$'}2; shift 2;;
            |        -n) iters=${'$'}2; shift 2;;
            |        -b) batch=1; shift;;
            |        -h|--help) echo "Usage: top [-b] [-n COUNT] [-d SECONDS]"; exit 0;;
            |        *) shift;;
            |    esac
            |done
            |list_readable_pids() {
            |    for d in /proc/[0-9]*; do
            |        [ -r "${'$'}d/stat" ] && printf '%s\n' "${'$'}{d##*/}"
            |    done
            |}
            |render_once() {
            |    pids=${'$'}(list_readable_pids | tr '\n' ',' | sed 's/,${'$'}//')
            |    [ -z "${'$'}pids" ] && { echo "top: no readable processes"; return; }
            |    visible=${'$'}(echo "${'$'}pids" | tr ',' '\n' | wc -l)
            |    echo "visible processes: ${'$'}visible (own session only)"
            |    echo "  PID USER     STAT  RSS  PPID COMMAND"
            |    /bin/busybox ps -o pid,user,stat,rss,ppid,comm 2>/dev/null \
            |        | awk -v pids=",${'$'}pids," 'NR==1 {next} {if (index(pids,","${'$'}1",")) print "  " ${'$'}0}'
            |}
            |count=0
            |while [ ${'$'}iters -lt 0 ] || [ ${'$'}count -lt ${'$'}iters ]; do
            |    [ ${'$'}batch -eq 0 ] && printf '\033[H\033[2J'
            |    render_once
            |    count=${'$'}((count + 1))
            |    [ ${'$'}iters -ge 0 ] && [ ${'$'}count -ge ${'$'}iters ] && break
            |    sleep "${'$'}delay"
            |done
            |""".trimMargin(),
        )
        topWrapper.setExecutable(true, false)
    }
}
