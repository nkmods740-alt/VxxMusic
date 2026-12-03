package com.example

import com.example.manager.FileManager
import com.example.model.FileItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

  @Test
  fun addition_isCorrect() {
    assertEquals(4, 2 + 2)
  }

  @Test
  fun fileManagerSanitizesAndDetectsExtensions() {
    assertEquals("my_file.mp4", FileManager.sanitizeFileName("my/file.mp4"))
    assertEquals("mp4", FileManager.getExtension("movie.MP4"))
    assertEquals("apk", FileManager.getExtension("app_release.apk"))
    assertEquals("xml", FileManager.getExtension("AndroidManifest.xml"))
  }

  @Test
  fun fileItemCategorizationWorks() {
    val apk = FileItem("1", "vxx.apk", "/vxx.apk", null, 1024L, 0L, "apk", "application/vnd.android.package-archive", false, "Downloads")
    assertTrue(apk.isApk)
    assertFalse(apk.isXml)

    val xml = FileItem("2", "config.xml", "/config.xml", null, 512L, 0L, "xml", "text/xml", false, "Docs")
    assertTrue(xml.isXml)
    assertFalse(xml.isApk)

    val mp4 = FileItem("3", "clip.mp4", "/clip.mp4", null, 2048L, 0L, "mp4", "video/mp4", false, "Movies")
    assertTrue(mp4.isVideo)
  }
}
