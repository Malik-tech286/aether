package com.aether.app.engineeringlab.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestAnalyzerTest {

    private val analyzer = ManifestAnalyzer()

    private val manifest = """
        <manifest xmlns:android="http://schemas.android.com/apk/res/android">
            <uses-permission android:name="android.permission.CAMERA" />
            <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />
            <application android:debuggable="true" android:allowBackup="true" android:usesCleartextTraffic="true">
                <activity android:name=".MainActivity" android:exported="true">
                    <intent-filter>
                        <action android:name="android.intent.action.MAIN" />
                    </intent-filter>
                </activity>
                <service android:name=".SyncService" android:exported="true" android:permission="com.aether.permission.SYNC" />
                <receiver android:name=".BootReceiver">
                    <intent-filter>
                        <action android:name="android.intent.action.BOOT_COMPLETED" />
                    </intent-filter>
                </receiver>
                <provider android:name=".FilesProvider" android:exported="true"
                    android:grantUriPermissions="true" android:permission="com.aether.permission.FILES" />
            </application>
        </manifest>
    """.trimIndent()

    private fun findings(path: String = "app/src/main/AndroidManifest.xml", text: String = manifest) =
        analyzer.analyze(path, text)

    @Test
    fun `debuggable application is critical`() {
        val hit = findings().first { it.ruleId == "manifest.debuggable" }
        assertEquals(Severity.CRITICAL, hit.severity)
        assertEquals(4, hit.line)
    }

    @Test
    fun `cleartext traffic is a high network finding`() {
        val hit = findings().first { it.ruleId == "manifest.cleartext_traffic" }
        assertEquals(Severity.HIGH, hit.severity)
        assertEquals(SecurityCategory.NETWORK, hit.category)
    }

    @Test
    fun `exported activity without a permission is high`() {
        val hit = findings().first { it.ruleId == "manifest.exported_without_permission" }
        assertEquals(Severity.HIGH, hit.severity)
        assertTrue(hit.evidence.contains(".MainActivity"))
        assertEquals(5, hit.line)
    }

    @Test
    fun `exported service with its own permission is not flagged`() {
        val flagged = findings().filter {
            it.ruleId == "manifest.exported_without_permission" && it.evidence.contains(".SyncService")
        }
        assertTrue("a signature-level permission guard is acceptable", flagged.isEmpty())
    }

    @Test
    fun `component with an intent filter and no exported attribute needs review`() {
        val hit = findings().first { it.ruleId == "manifest.exported_not_declared" }
        assertTrue(hit.evidence.contains(".BootReceiver"))
        assertEquals(Severity.INFORMATIONAL, hit.severity)
    }

    @Test
    fun `exported provider that grants uri permissions is high`() {
        val hit = findings().first { it.ruleId == "manifest.provider_uri_grants" }
        assertEquals(Severity.HIGH, hit.severity)
        assertTrue(hit.evidence.contains(".FilesProvider"))
    }

    @Test
    fun `dangerous permissions take their severity from the catalog`() {
        val camera = findings().first { it.ruleId == "permission.CAMERA" }
        val storage = findings().first { it.ruleId == "permission.MANAGE_EXTERNAL_STORAGE" }
        assertEquals(Severity.MEDIUM, camera.severity)
        assertEquals(Severity.HIGH, storage.severity)
        assertEquals(2, camera.line)
    }

    @Test
    fun `harmless permissions are not reported`() {
        val text = manifest.replace(
            "<uses-permission android:name=\"android.permission.CAMERA\" />",
            "<uses-permission android:name=\"android.permission.INTERNET\" />",
        )
        val internet = findings(text = text).filter { it.ruleId == "permission.INTERNET" }
        assertTrue(internet.isEmpty())
    }

    @Test
    fun `a manifest without a network security config says so once`() {
        val text = """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application android:allowBackup="false">
                    <activity android:name=".Main" android:exported="false" />
                </application>
            </manifest>
        """.trimIndent()

        val report = findings(text = text)
        val hint = report.filter { it.ruleId == "manifest.no_network_security_config" }
        assertEquals(1, hint.size)
        assertEquals(Severity.INFORMATIONAL, hint.first().severity)
        assertNull(report.firstOrNull { it.ruleId == "manifest.allow_backup" })
    }

    @Test
    fun `a blank manifest returns nothing`() {
        assertTrue(findings(text = "   ").isEmpty())
    }

    @Test
    fun `an explicit network security config removes the hint`() {
        val text = manifest.replace(
            "<application ",
            "<application android:networkSecurityConfig=\"@xml/network_security_config\" ",
        )
        val hint = findings(text = text).filter { it.ruleId == "manifest.no_network_security_config" }
        assertTrue(hint.isEmpty())
    }

    @Test
    fun `a documents provider guarded by MANAGE_DOCUMENTS is not a high finding`() {
        val text = """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application android:allowBackup="false">
                    <provider android:name=".workspace.WorkspaceDocumentsProvider"
                        android:authorities="com.aether.app.workspace.documents"
                        android:exported="true"
                        android:grantUriPermissions="true"
                        android:permission="android.permission.MANAGE_DOCUMENTS">
                        <intent-filter>
                            <action android:name="android.content.action.DOCUMENTS_PROVIDER" />
                        </intent-filter>
                    </provider>
                </application>
            </manifest>
        """.trimIndent()

        val finding = findings(text = text).first { it.ruleId == "manifest.provider_uri_grants" }

        assertEquals("only the system holds MANAGE_DOCUMENTS", Severity.INFORMATIONAL, finding.severity)
        assertTrue(finding.title.contains("system-guarded"))
        assertTrue(finding.remediation.contains("DocumentsProvider"))
    }

    @Test
    fun `an exported component guarded by a signature permission is not reported as unguarded`() {
        val text = """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application android:allowBackup="false">
                    <service android:name=".SyncService" android:exported="true"
                        android:permission="com.aether.permission.SYNC" />
                    <receiver android:name=".AdminReceiver" android:exported="true"
                        android:permission="android.permission.BIND_DEVICE_ADMIN" />
                </application>
            </manifest>
        """.trimIndent()

        val unguarded = findings(text = text).filter { it.ruleId == "manifest.exported_without_permission" }
        assertTrue("a permission guard is a guard: ${unguarded.map { it.evidence }}", unguarded.isEmpty())
    }

    @Test
    fun `every finding carries a file and a remediation`() {
        val all = findings()
        assertNotNull(all)
        assertTrue(all.isNotEmpty())
        all.forEach { finding ->
            assertEquals("app/src/main/AndroidManifest.xml", finding.file)
            assertTrue(finding.line > 0)
            assertTrue(finding.remediation.isNotBlank())
        }
    }
}
