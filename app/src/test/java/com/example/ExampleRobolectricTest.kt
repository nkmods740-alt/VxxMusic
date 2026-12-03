package com.example

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import com.example.manager.FileManager
import com.example.manager.OfflineTransferManager
import com.example.manager.OnlineTransferManager
import com.example.manager.ThemeManager
import com.example.manager.TransferHistoryManager
import com.example.manager.ZipArchiver
import com.example.model.FileItem
import com.example.model.PeerDevice
import com.example.model.TransferSessionInfo
import com.example.network.ApiClient
import com.example.service.TelegramSyncWorker
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun readAppNameFromContext() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("Vxx Share", appName)
  }

  @Test
  fun themeManagerPersistsAllThreeModes() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val tm = ThemeManager(context)
    tm.setThemeMode(ThemeManager.MODE_LIGHT)
    assertEquals(ThemeManager.MODE_LIGHT, tm.themeMode)
    tm.setThemeMode(ThemeManager.MODE_DARK)
    assertEquals(ThemeManager.MODE_DARK, tm.themeMode)
    tm.setThemeMode(ThemeManager.MODE_SYSTEM)
    assertEquals(ThemeManager.MODE_SYSTEM, tm.themeMode)
  }

  @Test
  fun transferHistoryPersistsAndClears() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val hm = TransferHistoryManager(context)
    hm.clearHistory()
    hm.addRecord("demo.mp4", 1024L, "Wi-Fi Direct", "Sent", "Pixel", "Success", "SHA-256 verified")
    assertEquals(1, hm.history.size)
    assertEquals("demo.mp4", hm.history[0].fileName)
    hm.clearHistory()
    assertTrue(hm.history.isEmpty())
  }

  @Test
  fun apiClientEnforcesHttpsAndRefusesPlaintextJwtStorage() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val client = ApiClient(context)
    assertFalse(client.setBackendUrl("http://insecure.example.com"))
    assertTrue(client.setBackendUrl("https://secure.example.com"))
    assertEquals("https://secure.example.com/", client.backendUrl)

    client.savePairingSession("secret-jwt-123", "@nawab")
    assertEquals("secret-jwt-123", client.authToken)

    val rawPrefs = context.getSharedPreferences(ThemeManager.PREFS_NAME, Context.MODE_PRIVATE)
    val stored = rawPrefs.getString("backend_jwt_token_enc", "") ?: ""
    assertFalse(stored.startsWith("PLAIN:"))
    assertFalse(stored.contains("secret-jwt-123"))

    // Legacy PLAIN: entries must be purged instead of accepted
    rawPrefs.edit().putString("backend_jwt_token_enc", "PLAIN:bGVnYWN5").apply()
    assertEquals("", client.authToken)
  }

  @Test
  fun fileManagerSanitizesFileNamesAndPreservesReceivedSubdirs() {
    assertEquals("my_file.mp4", FileManager.sanitizeFileName("my/file.mp4"))
    assertEquals("mp4", FileManager.getExtension("video.MP4"))

    val context = ApplicationProvider.getApplicationContext<Context>()
    val fm = FileManager(context)
    val saved = arrayOf("")
    fm.openReceivedOutputStream("Docs/Reports", "summary.txt", "text/plain", saved).use {
      it.write("hello".toByteArray())
    }
    assertTrue(saved[0].endsWith("Received/Docs/Reports/summary.txt") || saved[0].endsWith("Received\\Docs\\Reports\\summary.txt"))
    File(saved[0]).delete()
  }

  @Test
  fun telegramSyncWorkerReportsConfigurationErrorWhenBackendUrlMissing() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val client = ApiClient(context)
    client.setBackendUrl("")
    val res = TelegramSyncWorker.executeWork(context)
    assertEquals(ListenableWorker.Result.failure(), res)
    assertTrue(OnlineTransferManager.getCurrentStatusText().contains("Configuration Error"))
  }

  @Test
  fun zipArchiverCleanupRemovesOnlyStaleTempZips() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dir = File(context.cacheDir, "vxx_temp_zips").apply { mkdirs() }
    val stale = File(dir, "stale.zip").apply {
      writeText("old")
      setLastModified(System.currentTimeMillis() - 7_200_000L)
    }
    val fresh = File(dir, "fresh.zip").apply {
      writeText("new")
      setLastModified(System.currentTimeMillis())
    }
    val removed = ZipArchiver.cleanupStaleTempZips(context, 3_600_000L)
    assertEquals(1, removed)
    assertFalse(stale.exists())
    assertTrue(fresh.exists())
    fresh.delete()
  }

  @Test
  fun offlineTransferLoopback_transfersEncryptedFileWithHierarchyAndIntegrity() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val fm = FileManager(context)
    val hm = TransferHistoryManager(context)
    hm.clearHistory()

    val tempSrcDir = Files.createTempDirectory("vxx_loopback_src").toFile()
    val payload = "VxxShare-Encrypted-Loopback-Payload-0123456789".repeat(128).toByteArray()
    val srcFile = File(tempSrcDir, "hello_vxx.txt").apply { writeBytes(payload) }
    val item = FileItem(
      srcFile.absolutePath,
      "hello_vxx.txt",
      srcFile.absolutePath,
      null,
      srcFile.length(),
      System.currentTimeMillis(),
      "txt",
      "text/plain",
      false,
      "Docs",
      "Docs/Sub/hello_vxx.txt",
      "Docs/Sub",
      tempSrcDir.absolutePath
    )

    val senderSummary = AtomicReference("")
    val receiverSummary = AtomicReference("")
    val verifiedOk = AtomicBoolean(false)

    val sender = OfflineTransferManager(context, fm, hm, noopEvents { s -> senderSummary.set(s) })
    val receiver = OfflineTransferManager(
      context,
      fm,
      hm,
      object : OfflineTransferManager.TransferEvents {
        override fun onSessionStarted(info: TransferSessionInfo, qrBitmap: Bitmap) {}
        override fun onSessionStopped() {}
        override fun onPeerConnected(peerName: String, transportLabel: String) {}
        override fun onIncomingConsentRequested(
          senderName: String,
          transportLabel: String,
          files: MutableList<OfflineTransferManager.IncomingFileOffer>,
          callback: OfflineTransferManager.ConsentCallback
        ) {
          files.forEach { it.accepted = true }
          callback.onAcceptSelected(files)
        }
        override fun onProgress(fileName: String, transferredBytes: Long, totalBytes: Long, speedMBps: Double, paused: Boolean) {}
        override fun onFileIntegrityVerified(fileName: String, valid: Boolean) {
          verifiedOk.set(valid)
        }
        override fun onTransferCompleted(summary: String) {
          receiverSummary.set(summary)
        }
        override fun onTransferError(message: String) {
          receiverSummary.set("ERR:$message")
        }
        override fun onLocalPeersDiscovered(peers: MutableList<PeerDevice>) {}
      }
    )

    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { srv ->
      val code = "VXX-LOOP99"
      val senderThread = Thread {
        srv.accept().use { sock ->
          sock.soTimeout = 10000
          sender.runSenderSessionForTest(sock.getInputStream(), sock.getOutputStream(), listOf(item), code)
        }
      }
      val receiverThread = Thread {
        Socket("127.0.0.1", srv.localPort).use { sock ->
          sock.soTimeout = 10000
          receiver.runReceiverSessionForTest(sock.getInputStream(), sock.getOutputStream(), code)
        }
      }
      senderThread.start()
      receiverThread.start()

      val deadline = System.currentTimeMillis() + 8000L
      while ((senderThread.isAlive || receiverThread.isAlive) && System.currentTimeMillis() < deadline) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(20)
      }
      senderThread.join(1000)
      receiverThread.join(1000)
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    assertTrue("Expected integrity verified, receiverSummary=${receiverSummary.get()}", verifiedOk.get())
    assertTrue(receiverSummary.get().contains("Received 1 file"))
    val expectedOut = File(fm.defaultReceivedDir, "Docs/Sub/hello_vxx.txt")
    assertTrue("Expected preserved subfolder output at ${expectedOut.absolutePath}", expectedOut.exists())
    assertEquals(payload.toList(), expectedOut.readBytes().toList())

    expectedOut.delete()
    tempSrcDir.deleteRecursively()
  }

  @Test
  fun offlineTransferLoopback_rejectsWrongCode_and_resumesPartialFile() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val fm = FileManager(context)
    val hm = TransferHistoryManager(context)
    val tempSrcDir = Files.createTempDirectory("vxx_resume_src").toFile()
    val payload = "ResumeChunkData-ABCDEFGHIJKLMNOPQRSTUVWXYZ-0123456789".repeat(60).toByteArray()
    val srcFile = File(tempSrcDir, "resume_test.bin").apply { writeBytes(payload) }
    val item = FileItem(
      srcFile.absolutePath, "resume_test.bin", srcFile.absolutePath, null,
      srcFile.length(), System.currentTimeMillis(), "bin", "application/octet-stream", false, "Downloads"
    )
    val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }

    // 1. Wrong code test
    val wrongError = AtomicReference("")
    val sender1 = OfflineTransferManager(context, fm, hm, noopEvents {})
    val receiver1 = OfflineTransferManager(context, fm, hm, noopEvents({}, onErr = { wrongError.set(it) }))
    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { srv ->
      val t1 = Thread { srv.accept().use { s -> sender1.runSenderSessionForTest(s.getInputStream(), s.getOutputStream(), listOf(item), "VXX-RIGHT1") } }
      val t2 = Thread { Socket("127.0.0.1", srv.localPort).use { s -> receiver1.runReceiverSessionForTest(s.getInputStream(), s.getOutputStream(), "VXX-WRONG2") } }
      t1.start(); t2.start()
      val dl = System.currentTimeMillis() + 5000L
      while ((t1.isAlive || t2.isAlive) && System.currentTimeMillis() < dl) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(20)
      }
      t1.join(500); t2.join(500)
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
    assertTrue(wrongError.get().contains("Invalid connection code"))

    // 2. Partial file resume test (seed first half in .vxxpart)
    val partDir = File(fm.defaultReceivedDir, ".vxxpart").apply { mkdirs() }
    val partFile = File(partDir, "resume_test.bin.${expectedSha.substring(0, 12)}.part")
    val half = payload.size / 2
    partFile.writeBytes(payload.copyOfRange(0, half))

    val resumeOk = AtomicBoolean(false)
    val sender2 = OfflineTransferManager(context, fm, hm, noopEvents {})
    val receiver2 = OfflineTransferManager(
      context, fm, hm,
      object : OfflineTransferManager.TransferEvents {
        override fun onSessionStarted(info: TransferSessionInfo, qrBitmap: Bitmap) {}
        override fun onSessionStopped() {}
        override fun onPeerConnected(peerName: String, transportLabel: String) {}
        override fun onIncomingConsentRequested(
          senderName: String,
          transportLabel: String,
          files: MutableList<OfflineTransferManager.IncomingFileOffer>,
          callback: OfflineTransferManager.ConsentCallback
        ) {
          files.forEach { it.accepted = true }
          callback.onAcceptSelected(files)
        }
        override fun onProgress(fileName: String, transferredBytes: Long, totalBytes: Long, speedMBps: Double, paused: Boolean) {}
        override fun onFileIntegrityVerified(fileName: String, valid: Boolean) { resumeOk.set(valid) }
        override fun onTransferCompleted(summary: String) {}
        override fun onTransferError(message: String) {}
        override fun onLocalPeersDiscovered(peers: MutableList<PeerDevice>) {}
      }
    )
    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { srv ->
      val t1 = Thread { srv.accept().use { s -> sender2.runSenderSessionForTest(s.getInputStream(), s.getOutputStream(), listOf(item), "VXX-RES123") } }
      val t2 = Thread { Socket("127.0.0.1", srv.localPort).use { s -> receiver2.runReceiverSessionForTest(s.getInputStream(), s.getOutputStream(), "VXX-RES123") } }
      t1.start(); t2.start()
      val dl = System.currentTimeMillis() + 6000L
      while ((t1.isAlive || t2.isAlive) && System.currentTimeMillis() < dl) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(20)
      }
      t1.join(500); t2.join(500)
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    assertTrue(resumeOk.get())
    val restored = File(fm.defaultReceivedDir, "Downloads/resume_test.bin")
    assertTrue(restored.exists())
    assertEquals(payload.toList(), restored.readBytes().toList())

    restored.delete()
    tempSrcDir.deleteRecursively()
  }

  @Test
  fun simplifiedUi_hasOnlyFiveMainSections_andExcludesBackendTelegramProxyUi() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.setTheme(R.style.Theme_VxxShare)
    val inflater = LayoutInflater.from(context)

    // 1. Verify 5-tab bottom navigation menu matches simplified sections
    val nav = BottomNavigationView(context)
    nav.inflateMenu(R.menu.bottom_nav_menu)
    assertEquals(5, nav.menu.size())
    assertNotNull(nav.menu.findItem(R.id.nav_home))
    assertNotNull(nav.menu.findItem(R.id.nav_transfer))
    assertNotNull(nav.menu.findItem(R.id.nav_files))
    assertNotNull(nav.menu.findItem(R.id.nav_history))
    assertNotNull(nav.menu.findItem(R.id.nav_settings))

    // 2. Verify Home dashboard has Offline Share, File Manager, History, Settings only
    val dash = inflater.inflate(R.layout.fragment_dashboard, FrameLayout(context), false)
    assertNotNull(dash.findViewById<View>(R.id.card_dash_offline_share))
    assertNotNull(dash.findViewById<View>(R.id.card_dash_file_manager))
    assertNotNull(dash.findViewById<View>(R.id.card_dash_history))
    assertNotNull(dash.findViewById<View>(R.id.card_dash_settings))
    assertEquals(0, context.resources.getIdentifier("card_dash_online_share", "id", context.packageName))
    assertEquals(0, context.resources.getIdentifier("card_dash_telegram_status", "id", context.packageName))
    assertEquals(0, context.resources.getIdentifier("card_dash_paired_devices", "id", context.packageName))

    // 3. Verify Transfer screen is purely Offline Share
    val transfer = inflater.inflate(R.layout.fragment_transfer, FrameLayout(context), false)
    assertNotNull(transfer.findViewById<View>(R.id.card_offline_send))
    assertNotNull(transfer.findViewById<View>(R.id.card_offline_receive))
    assertEquals(0, context.resources.getIdentifier("toggle_transfer_mode", "id", context.packageName))
    assertEquals(0, context.resources.getIdentifier("panel_online", "id", context.packageName))

    // 4. Verify History layout exists cleanly
    val history = inflater.inflate(R.layout.fragment_history, FrameLayout(context), false)
    assertNotNull(history.findViewById<View>(R.id.rv_transfer_history))
    assertNotNull(history.findViewById<View>(R.id.btn_clear_history))

    // 5. Verify Settings contains only normal app preferences
    val settings = inflater.inflate(R.layout.fragment_settings, FrameLayout(context), false)
    assertNotNull(settings.findViewById<View>(R.id.toggle_theme))
    assertNotNull(settings.findViewById<View>(R.id.card_notifications_settings))
    assertNotNull(settings.findViewById<View>(R.id.card_storage_access_status))
    assertNotNull(settings.findViewById<View>(R.id.card_about_app))
    assertEquals(0, context.resources.getIdentifier("et_backend_url", "id", context.packageName))
    assertEquals(0, context.resources.getIdentifier("card_telegram_status", "id", context.packageName))
    assertEquals(0, context.resources.getIdentifier("card_paired_devices", "id", context.packageName))
    assertEquals(0, context.resources.getIdentifier("btn_configure_proxy", "id", context.packageName))
    assertEquals(0, context.resources.getIdentifier("btn_pair_telegram_code", "id", context.packageName))

    // 6. Verify background online transfer worker remains scheduled
    TelegramSyncWorker.schedule(context)
    val infos = WorkManager.getInstance(context).getWorkInfosByTag("vxx_telegram_sync").get()
    assertTrue(infos.isNotEmpty())

    // 7. Verify manual IP UI & strings are completely removed while empty discovery hint exists
    assertEquals(0, context.resources.getIdentifier("btn_connect_manual", "id", context.packageName))
    assertEquals(0, context.resources.getIdentifier("btn_connect_code", "string", context.packageName))
    assertNull(transfer.findViewById<View>(context.resources.getIdentifier("btn_connect_manual", "id", context.packageName)))
    assertNotNull(transfer.findViewById<View>(R.id.tv_peers_empty))
  }

  private fun setAllFilesAccessGranted(context: Context, granted: Boolean) {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
    val mode = if (granted) android.app.AppOpsManager.MODE_ALLOWED else android.app.AppOpsManager.MODE_ERRORED
    Shadows.shadowOf(appOps).setMode(92, context.applicationInfo.uid, context.packageName, mode)
    Shadows.shadowOf(appOps).setMode(
      "android:manage_external_storage",
      context.applicationInfo.uid,
      context.packageName,
      mode
    )
  }

  @Test
  fun permissionManager_verifiesRealAllFilesAccess_andReflectsRevocationWithoutFakeBooleans() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val pm = com.example.manager.PermissionManager(context)

    setAllFilesAccessGranted(context, false)
    assertFalse(pm.isAllFilesManagerGranted)
    assertFalse(pm.hasDirectSharedStorageAccess())
    assertFalse(pm.hasAllFilesAccess())

    setAllFilesAccessGranted(context, true)
    assertTrue(pm.isAllFilesManagerGranted)
    assertTrue(pm.hasDirectSharedStorageAccess())
    assertTrue(pm.hasAllFilesAccess())
    assertTrue(pm.hasStoragePermission())

    // Simulate user revoking All Files Access in Android Settings
    setAllFilesAccessGranted(context, false)
    assertFalse(pm.isAllFilesManagerGranted)
    assertFalse(pm.hasAllFilesAccess())

    val settingsIntent = com.example.manager.PermissionManager.createAllFilesAccessSettingsIntent(context)
    assertNotNull(settingsIntent.action)
    assertTrue(
      settingsIntent.action == android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
        || settingsIntent.action == android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION
        || settingsIntent.action == android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
    )

    val pkgInfo = context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
    assertTrue(pkgInfo.requestedPermissions?.contains(android.Manifest.permission.MANAGE_EXTERNAL_STORAGE) == true)
  }

  @Test
  fun fileManager_browsesPermittedSharedStorage_skipsProtectedAndroidDirs_andHandlesRevocation() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val fm = FileManager(context)
    val sharedRoot = Files.createTempDirectory("vxx_shared_storage").toFile()
    try {
      fm.setSharedStorageRootForTest(sharedRoot)

      val downloadDir = File(sharedRoot, "Download").apply { mkdirs() }
      val publicFile = File(downloadDir, "movie.mp4").apply { writeText("video-bytes") }
      val hiddenFile = File(downloadDir, ".secret_token").apply { writeText("hidden") }
      val androidDataDir = File(sharedRoot, "Android/data/com.other.app/files").apply { mkdirs() }
      val androidObbDir = File(sharedRoot, "Android/obb/com.other.game").apply { mkdirs() }
      val privateDataFile = File(androidDataDir, "private.db").apply { writeText("private") }
      val privateObbFile = File(androidObbDir, "main.obb").apply { writeText("obb") }

      // Denied state: shared storage files must NOT be indexed
      setAllFilesAccessGranted(context, false)
      val deniedItems = fm.loadFiles(FileItem.Category.ALL, null)
      assertTrue(fm.wasLastSharedStorageDenied())
      assertFalse(deniedItems.any { it.pathOrUri == publicFile.absolutePath })

      // Granted state: public shared storage files ARE indexed, private Android/data & hidden skipped
      setAllFilesAccessGranted(context, true)
      val grantedItems = fm.loadFiles(FileItem.Category.ALL, null)
      assertFalse(fm.wasLastSharedStorageDenied())
      assertTrue(grantedItems.any { it.pathOrUri == publicFile.absolutePath })
      assertFalse(grantedItems.any { it.pathOrUri == hiddenFile.absolutePath })
      assertFalse(grantedItems.any { it.pathOrUri == privateDataFile.absolutePath })
      assertFalse(grantedItems.any { it.pathOrUri == privateObbFile.absolutePath })

      // Browsing specific shared folder works when granted
      val folderItems = fm.loadFiles(FileItem.Category.ALL, android.net.Uri.fromFile(downloadDir))
      assertTrue(folderItems.any { it.pathOrUri == publicFile.absolutePath })

      // Revocation mid-session handles folder access safely without crashing
      setAllFilesAccessGranted(context, false)
      val revokedFolderItems = fm.loadFiles(FileItem.Category.ALL, android.net.Uri.fromFile(downloadDir))
      assertTrue(fm.wasLastSharedStorageDenied())
      assertTrue(revokedFolderItems.isEmpty())
    } finally {
      setAllFilesAccessGranted(context, false)
      sharedRoot.deleteRecursively()
    }
  }

  private fun noopEvents(
    onComplete: (String) -> Unit = {},
    onErr: (String) -> Unit = {}
  ): OfflineTransferManager.TransferEvents = object : OfflineTransferManager.TransferEvents {
    override fun onSessionStarted(info: TransferSessionInfo, qrBitmap: Bitmap) {}
    override fun onSessionStopped() {}
    override fun onPeerConnected(peerName: String, transportLabel: String) {}
    override fun onIncomingConsentRequested(
      senderName: String,
      transportLabel: String,
      files: MutableList<OfflineTransferManager.IncomingFileOffer>,
      callback: OfflineTransferManager.ConsentCallback
    ) {}
    override fun onProgress(fileName: String, transferredBytes: Long, totalBytes: Long, speedMBps: Double, paused: Boolean) {}
    override fun onFileIntegrityVerified(fileName: String, valid: Boolean) {}
    override fun onTransferCompleted(summary: String) { onComplete(summary) }
    override fun onTransferError(message: String) { onErr(message) }
    override fun onLocalPeersDiscovered(peers: MutableList<PeerDevice>) {}
  }
}
