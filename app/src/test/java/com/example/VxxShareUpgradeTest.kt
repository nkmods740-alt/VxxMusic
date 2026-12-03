package com.example

import com.example.manager.FileManager
import com.example.manager.OfflineTransferManager
import com.example.manager.ZipArchiver
import com.example.model.FileItem
import com.example.model.TransferSessionInfo
import com.example.service.TelegramSyncWorker
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.net.Inet4Address
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

class VxxShareUpgradeTest {

  @Test
  fun zipArchiver_preservesHierarchy_and_blocksHiddenTraversalAndOutsideRoot() {
    val root = Files.createTempDirectory("vxx_zip_test").toFile()
    val allowedDir = File(root, "Downloads").apply { mkdirs() }
    val subDir = File(allowedDir, "Sub").apply { mkdirs() }
    val outsideDir = File(root, "Outside").apply { mkdirs() }

    val f1 = File(allowedDir, "a.txt").apply { writeText("alpha") }
    val f2 = File(subDir, "b.txt").apply { writeText("beta") }
    val fHidden = File(allowedDir, ".secret.txt").apply { writeText("hidden") }
    val fOutside = File(outsideDir, "leak.txt").apply { writeText("outside") }
    val symLink = File(allowedDir, "sym_leak.txt")
    val symlinkCreated = try {
      Files.createSymbolicLink(symLink.toPath(), fOutside.toPath())
      true
    } catch (_: Exception) {
      false
    }

    val items = mutableListOf(
      FileItem(f1.absolutePath, "a.txt", f1.absolutePath, null, f1.length(), 1000L, "txt", "text/plain", false, "Downloads", "Downloads/a.txt", "Downloads", allowedDir.absolutePath),
      FileItem(f2.absolutePath, "b.txt", f2.absolutePath, null, f2.length(), 1000L, "txt", "text/plain", false, "Downloads", "Downloads/Sub/b.txt", "Downloads/Sub", subDir.absolutePath),
      FileItem(fHidden.absolutePath, ".secret.txt", fHidden.absolutePath, null, fHidden.length(), 1000L, "txt", "text/plain", false, "Downloads", "Downloads/.secret.txt", "Downloads", allowedDir.absolutePath),
      FileItem(fOutside.absolutePath, "leak.txt", fOutside.absolutePath, null, fOutside.length(), 1000L, "txt", "text/plain", false, "Outside", "Outside/leak.txt", "Outside", outsideDir.absolutePath),
      FileItem("trav", "evil.txt", "trav", null, 5L, 1000L, "txt", "text/plain", false, "Downloads", "../../evil.txt", "..", allowedDir.absolutePath)
    )
    if (symlinkCreated) {
      items.add(FileItem(symLink.absolutePath, "sym_leak.txt", symLink.absolutePath, null, fOutside.length(), 1000L, "txt", "text/plain", false, "Downloads", "Downloads/sym_leak.txt", "Downloads", allowedDir.absolutePath))
    }

    val outZip = File(root, "out.zip")
    try {
      val res = ZipArchiver.writeArchiveToFile(
        outZip,
        "Downloads",
        allowedDir.canonicalFile,
        items,
        ZipArchiver.StreamProvider { item ->
          if (item.pathOrUri == "trav") ByteArrayInputStream("bad".toByteArray())
          else File(item.pathOrUri).inputStream()
        },
        AtomicBoolean(false)
      )

      assertEquals(2, res.packagedCount)
      assertTrue(res.skippedCount >= (if (symlinkCreated) 4 else 3))
      ZipFile(outZip).use { zf ->
        val names = zf.entries().toList().map { it.name }.toSet()
        assertEquals(setOf("a.txt", "Sub/b.txt"), names)
      }
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun zipArchiver_rejectsPathTraversalStringsAndHiddenEntries() {
    assertNull(ZipArchiver.sanitizeZipEntryRelativePath("../etc/passwd"))
    assertNull(ZipArchiver.sanitizeZipEntryRelativePath("a/../b.txt"))
    assertNull(ZipArchiver.sanitizeZipEntryRelativePath("folder/.env"))
    assertEquals("Music/Live/song.mp3", ZipArchiver.sanitizeZipEntryRelativePath("Music\\Live\\song.mp3"))
  }

  @Test
  fun zipArchiver_cancelsCleanlyAndDeletesIncompleteZip() {
    val root = Files.createTempDirectory("vxx_zip_cancel").toFile()
    val outZip = File(root, "cancelled.zip")
    val f1 = File(root, "data.bin").apply { writeText("payload") }
    val item = FileItem(f1.absolutePath, "data.bin", f1.absolutePath, null, f1.length(), 1000L, "bin", "application/octet-stream", false, "Root", "Root/data.bin", "Root", root.absolutePath)
    val cancel = AtomicBoolean(true)

    var threw = false
    try {
      ZipArchiver.writeArchiveToFile(
        outZip,
        "Root",
        root.canonicalFile,
        listOf(item),
        ZipArchiver.StreamProvider { File(it.pathOrUri).inputStream() },
        cancel
      )
    } catch (_: Exception) {
      threw = true
    } finally {
      assertTrue(threw)
      assertFalse(outZip.exists())
      root.deleteRecursively()
    }
  }

  @Test
  fun ecdhP256AndConnectionCodeHmac_matchesForRightCode_andRejectsWrongCode() {
    val senderKp = OfflineTransferManager.generateEcKeyPair()
    val receiverKp = OfflineTransferManager.generateEcKeyPair()
    val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }

    val senderKey = OfflineTransferManager.deriveSessionKey(senderKp, receiverKp.public.encoded, nonce, "VXX-9K2M4P")
    val receiverKey = OfflineTransferManager.deriveSessionKey(receiverKp, senderKp.public.encoded, nonce, "vxx-9k2m4p")
    val wrongKey = OfflineTransferManager.deriveSessionKey(receiverKp, senderKp.public.encoded, nonce, "VXX-WRONG0")

    assertEquals(32, senderKey.size)
    assertArrayEquals(senderKey, receiverKey)
    assertFalse(senderKey.contentEquals(wrongKey))

    val h1 = OfflineTransferManager.computeHmac(senderKey, "CLIENT_AUTH", nonce)
    val h2 = OfflineTransferManager.computeHmac(receiverKey, "CLIENT_AUTH", nonce)
    val hWrong = OfflineTransferManager.computeHmac(wrongKey, "CLIENT_AUTH", nonce)
    assertArrayEquals(h1, h2)
    assertFalse(h1.contentEquals(hWrong))
  }

  @Test
  fun networkInterfaceScoring_prefersWifiDirectAndWlanOverCellularAndVpn() {
    val p2pIp = Inet4Address.getByName("192.168.49.1") as Inet4Address
    val wlanIp = Inet4Address.getByName("192.168.1.42") as Inet4Address
    val cellIp = Inet4Address.getByName("10.24.55.12") as Inet4Address
    val tunIp = Inet4Address.getByName("100.64.0.2") as Inet4Address

    val p2pScore = OfflineTransferManager.scoreNetworkInterface("p2p-wlan0-0", p2pIp)
    val wlanScore = OfflineTransferManager.scoreNetworkInterface("wlan0", wlanIp)
    val cellScore = OfflineTransferManager.scoreNetworkInterface("rmnet_data0", cellIp)
    val tunScore = OfflineTransferManager.scoreNetworkInterface("tun0", tunIp)

    assertTrue(p2pScore > wlanScore)
    assertTrue(wlanScore > cellScore)
    assertTrue(wlanScore > tunScore)
    assertNotNull(OfflineTransferManager.getBestLocalIpAddress())
  }

  @Test
  fun fileItem_preservesHierarchyMetadata() {
    val item = FileItem("id1", "track.mp3", "/Music/track.mp3", null, 1234L, 50L, "mp3", "audio/mpeg", false, "Music", "Music/Live/track.mp3", "Music/Live", "folder-live")
    assertEquals("Music/Live/track.mp3", item.relativePath)
    assertEquals("Music/Live", item.parentPath)
    assertEquals("folder-live", item.parentId)
    assertTrue(item.isAudio)
    assertEquals("vxx_file.zip", FileManager.sanitizeFileName("vxx/file.zip"))
  }

  @Test
  fun telegramSyncWorker_refusesSyncWhenUnpaired() {
    assertFalse(TelegramSyncWorker.canSyncWithBackend(null))
  }

  @Test
  fun transferSessionInfo_validatesFieldsAndExpirationTtl() {
    val valid = TransferSessionInfo("Pixel", "192.168.49.1", 50555, "VXX-ABC123", "ECDH_P256", "")
    assertTrue(valid.isValid())
    assertFalse(valid.isExpired())

    val expired = TransferSessionInfo("Pixel", "192.168.49.1", 50555, "VXX-ABC123", "ECDH_P256", "")
    expired.expiresAt = System.currentTimeMillis() - 1000L
    assertTrue(expired.isExpired())
    assertFalse(expired.isValid())

    val badPort = TransferSessionInfo("Pixel", "192.168.49.1", 0, "VXX-ABC123", "ECDH_P256", "")
    assertFalse(badPort.isValid())
  }

  @Test
  fun fileManager_parseSafeSubdirSegments_blocksTraversalAndDotSegments() {
    assertEquals(listOf("Docs", "Sub"), FileManager.parseSafeSubdirSegments("Docs/Sub"))
    assertEquals(listOf("Docs", "Sub"), FileManager.parseSafeSubdirSegments("Docs\\Sub"))
    assertTrue(FileManager.parseSafeSubdirSegments("../etc").isEmpty())
    assertTrue(FileManager.parseSafeSubdirSegments("Docs/.hidden").isEmpty())
  }

  @Test
  fun offlineTransferManager_scoreNetworkInterface_rejectsVirtualCellularAndNonSiteLocalIps() {
    val tunIp = Inet4Address.getByName("192.168.10.2") as Inet4Address
    val cellIp = Inet4Address.getByName("192.168.10.3") as Inet4Address
    val cgnatIp = Inet4Address.getByName("100.64.0.2") as Inet4Address
    assertEquals(-1, OfflineTransferManager.scoreNetworkInterface("tun0", tunIp))
    assertEquals(-1, OfflineTransferManager.scoreNetworkInterface("rmnet0", cellIp))
    assertEquals(-1, OfflineTransferManager.scoreNetworkInterface("wlan0", cgnatIp))
  }
}
