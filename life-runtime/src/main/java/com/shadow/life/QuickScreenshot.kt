package com.shadow.life
import android.app.*
import android.content.*
import android.graphics.Bitmap
import android.os.*
import android.service.quicksettings.TileService
import android.view.Display
import android.widget.Toast
import androidx.annotation.RequiresApi
import kotlinx.coroutines.*
import org.json.*
import java.io.*
import java.time.*
import java.util.UUID

class LifeScreenshotTile:TileService(){
 override fun onStartListening(){super.onStartListening();qsTile?.let{it.state=if(Build.VERSION.SDK_INT>=30)android.service.quicksettings.Tile.STATE_ACTIVE else android.service.quicksettings.Tile.STATE_UNAVAILABLE;it.updateTile()}}
 override fun onClick(){super.onClick();if(isLocked){unlockAndRun{openCapture()}}else openCapture()}
 // The PendingIntent overload exists only on API 34 and newer.
 @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
 private fun openCapture(){val intent=Intent(this,QuickScreenshotActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);if(Build.VERSION.SDK_INT>=34)startActivityAndCollapse(PendingIntent.getActivity(this,5203,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)) else @Suppress("DEPRECATION") startActivityAndCollapse(intent)}
}
class QuickScreenshotActivity:Activity(){
 override fun onCreate(state:Bundle?){super.onCreate(state)
  val owner=(application as ShadowApp).activeCaptureSession()
  if(owner==null){Toast.makeText(this,"请先登录 Life，再使用截图收录",Toast.LENGTH_LONG).show();finish();return}
  val capture=LifeScreenCaptureService.active
  if(Build.VERSION.SDK_INT<30||capture==null){Toast.makeText(this,"请先启用 Life 屏幕内容服务，或使用系统截图后分享给 Life",Toast.LENGTH_LONG).show();finish();return}
  // Close the shade/activity before asking Android for the underlying app's display.
  finish();Handler(Looper.getMainLooper()).postDelayed({capture.captureRequestedScreenshot(owner)},700)
 }
}
// The queue consumes the encoded bytes synchronously. Avoid copying the entire PNG a second time.
internal class ScreenshotBuffer(private val limit: Int = 10_000_000) : ByteArrayOutputStream() {
    private var overflow = false

    private fun checkRemaining(length: Int) {
        if (length > limit - count) overflow = true
        if (overflow) throw IOException("截图超过大小限制")
    }

    override fun write(value: Int) {
        checkRemaining(1)
        super.write(value)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        checkRemaining(length)
        super.write(bytes, offset, length)
    }

    fun input(): InputStream {
        checkRemaining(0)
        return ByteArrayInputStream(buf, 0, count)
    }
}

@RequiresApi(30)
internal fun LifeScreenCaptureService.captureRequestedScreenshot(session:ProductSession){
 val app=application as ShadowApp;if(!app.activeCaptureSession().sameCaptureOwner(session))return
 val observedAt = Instant.now()
 val root = rootInActiveWindow
 val sourcePackage = root?.packageName?.toString()
 if (root == null || sourcePackage == "com.android.systemui" || sourcePackage == packageName) {
   root?.releaseNode()
   Toast.makeText(this, "快捷面板尚未收起，请稍后重试", Toast.LENGTH_LONG).show()
   return
 }
 val windowId = root.windowId
 val visibleText = readCapturePage(root)
 val callback=object:android.accessibilityservice.AccessibilityService.TakeScreenshotCallback{
  override fun onSuccess(result:android.accessibilityservice.AccessibilityService.ScreenshotResult){
   val matchedText: String?
   val hardware = result.hardwareBuffer
   val bitmap = try {
     val current = rootInActiveWindow
     if (current == null || current.windowId != windowId || current.packageName?.toString() != sourcePackage) {
       current?.releaseNode()
       Toast.makeText(this@captureRequestedScreenshot, "截图页面已切换，请重试", Toast.LENGTH_LONG).show()
       return
     }
     matchedText = if (visibleText == null) {
       current.releaseNode()
       null
     } else visibleText.takeIf { readCapturePage(current) == it }
     Bitmap.wrapHardwareBuffer(hardware, result.colorSpace)?.let { source ->
       try { source.copy(Bitmap.Config.ARGB_8888, false) } finally { source.recycle() }
     }
   } finally {
     hardware.close()
   }
   if(bitmap==null){Toast.makeText(this@captureRequestedScreenshot,"截图不可读取",Toast.LENGTH_LONG).show();return}
   CoroutineScope(SupervisorJob()+Dispatchers.IO).launch{
    try{
     if(!app.activeCaptureSession().sameCaptureOwner(session))return@launch
     val bytes = ScreenshotBuffer()
     check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
     val id="screenshot_${UUID.randomUUID().toString().replace("-","")}";val now=observedAt;val metadata=JSONObject().put("capability","life.capture_screenshot").put("input",JSONObject().put("title","截图 ${LocalDateTime.now()}").put("captured_at",now.toString()).put("time_zone",ZoneId.systemDefault().id))
     if(sourcePackage!=null)metadata.getJSONObject("input").put("app_package",sourcePackage)
     if(matchedText!=null)metadata.getJSONObject("input").put("text",matchedText)
     OrderCaptureSettings.apply(this@captureRequestedScreenshot,session.accountId,metadata.getJSONObject("input"))
     check(app.activeCaptureSession().sameCaptureOwner(session))
     app.queue.enqueueAttachment(session, id, "cmd_$id", "image/png", LocalDate.now().toString(),
       "截图收录", bytes.input(), File(filesDir, "attachments/$id.enc"), metadata.toString())
     SyncScheduler.schedule(this@captureRequestedScreenshot, session.accountId)
     val message=if(metadata.getJSONObject("input").getString("recognition")=="losna")
       "截图已加密保存，同步后交给 Losna 识别" else "截图已加密保存，仅同步原件"
     withContext(Dispatchers.Main){Toast.makeText(this@captureRequestedScreenshot,message,Toast.LENGTH_LONG).show()}
    }catch(e:CancellationException){throw e}catch(_:Exception){withContext(Dispatchers.Main){Toast.makeText(this@captureRequestedScreenshot,"截图未保存，请回到 Life 检查账号和存储",Toast.LENGTH_LONG).show()}}finally{bitmap.recycle()}
   }
  }
  override fun onFailure(errorCode:Int){Toast.makeText(this@captureRequestedScreenshot,"系统未允许截图，请在页面稳定后重试；受保护页面无法截取",Toast.LENGTH_LONG).show()}
 }
 if(Build.VERSION.SDK_INT>=34)takeScreenshotOfWindow(windowId,mainExecutor,callback)
 else takeScreenshot(Display.DEFAULT_DISPLAY,mainExecutor,callback)
}
