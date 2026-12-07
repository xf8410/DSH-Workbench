package io.github.jackwener.dsh

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The version in the APK must come from `version.properties`, not from a stray constant. This does not
 * prove the manifest of a built APK (CI checks that separately with apkanalyzer for the package id);
 * it proves the build wiring that feeds both.
 */
class VersionWiringTest {
    @Test fun buildConfigTakesItsVersionFromVersionProperties() {
        val file = File("../version.properties")
        assertTrue("run from the app module: ${file.absolutePath}", file.isFile)
        val props = file.readLines()
            .mapNotNull { line ->
                val cut = line.indexOf('=')
                if (cut <= 0 || line.trimStart().startsWith("#")) null else line.substring(0, cut).trim() to line.substring(cut + 1).trim()
            }
            .toMap()
        assertEquals("versionCode", props["versionCode"], BuildConfig.VERSION_CODE.toString())
        assertEquals("versionName", props["versionName"], BuildConfig.VERSION_NAME)
    }
}