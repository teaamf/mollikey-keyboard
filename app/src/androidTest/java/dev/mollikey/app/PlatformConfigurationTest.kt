package dev.mollikey.app

import android.content.pm.ApplicationInfo
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.data.Repository
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import java.io.File

/** Inspect the installed APK and real application ownership, including the older backup contract. */
@RunWith(AndroidJUnit4::class)
class PlatformConfigurationTest {
    @get:org.junit.Rule val clipboardSafety = DeviceClipboardSafety()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val androidNs = "http://schemas.android.com/apk/res/android"

    @Test fun activityContextsUseTheApplicationOwnedRepository() {
        val app = context.applicationContext
        assertTrue("installed application owns the repository", app is MolliKeyApplication)
        app as MolliKeyApplication
        val activityContext = ContextThemeWrapper(context, android.R.style.Theme_Material)
        assertSame(app.repository, Repository.get(activityContext))
        assertSame(app.repository, Repository.get(context))
    }

    @Test fun theInstalledBackupPoliciesExcludePrivateDataOnOldAndNewAndroid() {
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        val ids = mutableMapOf<String, Int>()
        context.assets.openXmlResourceParser("AndroidManifest.xml").use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == XmlPullParser.START_TAG && xml.name == "application") {
                    for (name in listOf("fullBackupContent", "dataExtractionRules"))
                        ids[name] = xml.getAttributeResourceValue(androidNs, name, 0)
                    break
                }
            }
        }
        val domains = setOf("root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref")
        for ((attribute, sections) in mapOf("fullBackupContent" to setOf("full-backup-content"),
            "dataExtractionRules" to setOf("cloud-backup", "device-transfer"))) {
            val id = ids[attribute] ?: 0
            assertTrue("installed manifest links $attribute", id != 0)
            val excluded = sections.associateWith { mutableSetOf<String>() }
            var section: String? = null
            context.resources.getXml(id).use { xml ->
                while (xml.next() != XmlPullParser.END_DOCUMENT) {
                    if (xml.eventType == XmlPullParser.START_TAG) {
                        if (xml.name in sections) section = xml.name
                        if (xml.name == "exclude" && xml.getAttributeValue(null, "path") == ".")
                            excluded[section]?.add(xml.getAttributeValue(null, "domain"))
                    } else if (xml.eventType == XmlPullParser.END_TAG && xml.name == section) section = null
                }
            }
            excluded.forEach { (name, values) -> assertEquals("$attribute / $name excludes every data domain", domains, values) }
        }
    }

    @Test fun theLauncherLoadsAnAdaptiveIconWithAThemedVariant() {
        assertTrue("installed manifest links the app's launcher icon", context.applicationInfo.icon != 0)
        val icon = context.packageManager.getApplicationIcon(context.applicationInfo)
        assertTrue("the installed icon is adaptive", icon is AdaptiveIconDrawable)
        icon as AdaptiveIconDrawable
        assertNotNull(icon.foreground); assertNotNull(icon.background)
        if (Build.VERSION.SDK_INT >= 33) assertNotNull("themed icon", icon.monochrome)
        // Render the installed resource on Android for visual inspection, with no user content involved.
        val bitmap = Bitmap.createBitmap(216, 216, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, bitmap.width, bitmap.height)
        icon.draw(Canvas(bitmap))
        File(context.cacheDir, "launcher-preview.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
