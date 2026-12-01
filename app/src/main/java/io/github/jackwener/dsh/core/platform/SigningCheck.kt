package io.github.jackwener.dsh.core.platform

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import io.github.jackwener.dsh.BuildConfig
import java.security.MessageDigest

/**
 * 签名固定自检：装到手机上的这个 APK，是不是用仓库那张证书签的。
 *
 * 构建时 `app/build.gradle.kts` 从 `signing/release.keystore` 现算证书 SHA-256 写进
 * [BuildConfig.SIGNING_CERT_SHA256]；这里在运行期从 PackageManager 取"本 APK 实际签名"的
 * 证书摘要对比。一致 = 覆盖升级不会丢数据；不一致 = 这个包被别处重签过（或换了 keystore），
 * 以后从 CI 出的包就再也装不上去，需要先卸载。
 *
 * 只读、不阻塞启动，任何异常都吞掉（签名查询失败不影响 App 运行）。
 */
object SigningCheck {
    private const val TAG = "SigningCheck"

    /** `AA:BB:CC:…`（与 keytool / apksigner 的 SHA-256 digest 同形），读不到为 null。 */
    fun installedCertSha256(context: Context): String? = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val cert = info.signingInfo?.apkContentsSigners?.firstOrNull() ?: return@runCatching null
        sha256(cert.toByteArray())
    }.getOrNull()

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(":") { "%02X".format(it) }

    /** 构建时写死的期望值；没有 keystore 的构建是 "unset"。 */
    val expected: String get() = BuildConfig.SIGNING_CERT_SHA256

    /** 上一次 [verify] 的结论：null = 还没查，或者没有固定值可比。 */
    @Volatile
    var matches: Boolean? = null
        private set

    /** true = 证书与构建时一致；false = 被重签（已写日志）；null = 无从比较。 */
    fun verify(context: Context): Boolean? {
        val actual = installedCertSha256(context) ?: return null
        val want = expected
        if (want.isBlank() || want == "unset") return null
        val ok = actual.equals(want, ignoreCase = true)
        matches = ok
        if (!ok) Log.w(TAG, "APK 证书 $actual ≠ 固定证书 $want：这个包被重签过，覆盖安装会失败")
        return ok
    }
}
