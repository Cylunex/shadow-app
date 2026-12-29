package com.shadow.life

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.*
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import org.json.JSONObject

private fun Bitmap.copyOrderPixels(gap:OrderOcrGap?):Bitmap? {
 if(gap==null)return copy(Bitmap.Config.ARGB_8888,false)
 if(width!=gap.screenWidth || height!=gap.screenHeight)return null
 val crop=Bitmap.createBitmap(this,gap.left,gap.top,gap.width,gap.height)
 return try{crop.copy(Bitmap.Config.ARGB_8888,false)}finally{crop.recycle()}
}
private suspend fun AccessibilityService.orderScreenshot(window:Int,gap:OrderOcrGap?=null):Bitmap=suspendCancellableCoroutine{continuation->
 if(Build.VERSION.SDK_INT<30){continuation.resumeWithException(IllegalStateException("自动长页采集需要 Android 11，请分享系统长截图"));return@suspendCancellableCoroutine}
 val callback=object:AccessibilityService.TakeScreenshotCallback{
  override fun onSuccess(result:AccessibilityService.ScreenshotResult){
   val buffer=result.hardwareBuffer
   val bitmap=try{
    if(!continuation.isActive)return
    Bitmap.wrapHardwareBuffer(buffer,result.colorSpace)?.let{try{it.copyOrderPixels(gap)}finally{it.recycle()}}
   }catch(_:RuntimeException){null}finally{buffer.close()}
   if(bitmap==null){if(continuation.isActive)continuation.resumeWithException(IllegalStateException("截图不可读取"))}
   else continuation.resume(bitmap){_,image,_->image.recycle()}
  }
  override fun onFailure(errorCode:Int){android.util.Log.w("LifeShake","Screenshot unavailable; code=$errorCode");if(continuation.isActive)continuation.resumeWithException(IllegalStateException("页面暂不可截图，请稍后重试或分享系统长截图"))}
 }
 if(Build.VERSION.SDK_INT>=34) takeScreenshotOfWindow(window,mainExecutor,callback)
 else { check(gap==null);takeScreenshot(Display.DEFAULT_DISPLAY,mainExecutor,callback) }
}
private suspend fun AccessibilityService.orderSwipeForward(width:Int,height:Int,shortFirstPage:Boolean):Boolean=suspendCancellableCoroutine{c->
 val (startY,endY)=takeoutForwardSwipeY(height,shortFirstPage)
 val path=Path().apply{moveTo(width*.5f,startY);lineTo(width*.5f,endY)}
 val gesture=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,650)).build()
 val submitted=dispatchGesture(gesture,object:AccessibilityService.GestureResultCallback(){override fun onCompleted(g:GestureDescription){if(c.isActive)c.resume(true)};override fun onCancelled(g:GestureDescription){if(c.isActive)c.resume(false)}},null)
 if(!submitted&&c.isActive)c.resume(false)
}
/** An intentional shake starts a bounded session. Only explicit finish enqueues the captured material. */
internal suspend fun LifeScreenCaptureService.collectTakeoutOrder(owner:ProductSession,pkg:String,originalWindow:Int)=withContext(Dispatchers.Main){
 val account=owner.accountId
 val app=application as ShadowApp
 val initial = rootInActiveWindow ?: error("当前页面不可读取")
 val window = initial.windowId
 initial.releaseNode()
 check(originalWindow==window){"订单窗口已切换，请重新摇动"}
 val bounds=if(Build.VERSION.SDK_INT>=30)getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds else Rect(0,0,resources.displayMetrics.widthPixels,resources.displayMetrics.heightPixels)
 val width=bounds.width();val screenHeight=bounds.height()
 fun sourceRoot():AccessibilityNodeInfo {
  // Touching our overlay must not redirect reads to its buttons. The underlying
  // focused application window must still be exactly the original source window.
  val available=windows
  val root=try{
   val focused=available.firstOrNull{it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION&&it.isFocused}
   if(focused!=null){check(focused.id==window){"订单页面已切换，采集已停止"};focused.root}
   else rootInActiveWindow
  }finally{available.forEach{it.recycle()}}
  checkNotNull(root){"当前页面不可读取"}
  if (root.packageName?.toString() != pkg || root.windowId != window) {
   root.releaseNode()
   error("订单页面已切换，采集已停止")
  }
  return root
 }
 fun checkPage(){
  check(app.activeCaptureSession().sameCaptureOwner(owner)){"账号已切换，采集已停止"}
  check(CaptureAppPermissions.shake(this@collectTakeoutOrder,owner,pkg)){"摇一摇已关闭"}
  val power=getSystemService(android.os.PowerManager::class.java);val lock=getSystemService(android.app.KeyguardManager::class.java)
  check(power.isInteractive&&!lock.isKeyguardLocked){"锁屏后停止采集"}
  sourceRoot().releaseNode()
 }
 val platform=takeoutPackages.getValue(pkg)
 val orderPlatform=platform.takeIf{pkg in takeoutApps}
 suspend fun nativeFrame(refreshTree:Boolean=false,keepAccess:Boolean=false):List<OrderTextBox>?{
  checkPage()
  val refresh=takeoutContainer(pkg,orderActivity(pkg,window))
  // Opening, paging and gap verification each own their retry budget.
  if(refresh && !orderAccess.ensure(owner,pkg,window,shake=true))return null
  try{
   var restricted=false
   val result=orderReader.read{
    if(refreshTree && Build.VERSION.SDK_INT>=33 && isCacheEnabled){
     // The window can stay focused while its virtual children are replaced. Invalidate
     // only this order's subtree, never the service-wide cache or another window.
     val root=sourceRoot()
     try{if(!clearCachedSubtree(root))return@read null}finally{root.releaseNode()}
    }
    readTakeoutNodeBoxes(sourceRoot(),width,screenHeight,orderPlatform){restricted=true}
   }
   checkPage()
   check(!restricted){"当前页面含敏感信息或输入框，停止读取"}
   return result.takeIf{!refresh || orderAccess.fresh(pkg,window)}
  }finally{if(refresh && !keepAccess)orderAccess.close()}
 }
 val activity=orderActivity(pkg,window)
 val platformName=when(platform){"meituan"->"美团";"jd"->"京东外卖";else->"淘宝闪购／饿了么"}
 check(!isTakeoutPaymentWindow(activity)){"请返回已下单的订单详情"}
 val candidate=attemptsNativeOrderText(pkg,activity)
 val firstNative=if(candidate)readOrderStart(pkg,activity){refresh->
  if(refresh){
   check(orderActivity(pkg,window)==activity){"订单页面已切换，采集已停止"}
   android.util.Log.i("LifeShake","Order opening recheck")
  }
  nativeFrame(refreshTree=refresh)
 } else emptyList()
 val native=firstNative.isNotEmpty()
 if(pkg in takeoutApps && !native)error("未读到单笔外卖订单，未截屏。请打开已下单的订单详情，显示商品和费用后再摇动")
 android.util.Log.i("LifeShake","Order route=${if(native)"accessibility" else "long_screenshot"}; activity=$activity; native_boxes=${firstNative.size}")
 val gap=if(native && platform=="eleme" && Build.VERSION.SDK_INT>=34 && takeoutContainer(pkg,activity))
  orderOcrGap(firstNative,width,screenHeight) else null
 val control=OrderCaptureControl();val overlay=OrderCaptureOverlay(this@collectTakeoutOrder,control,!native,offerOcr=gap!=null)
 var supplement:OrderSupplement?=null
 var attemptedOcr=false
 val frames=mutableListOf<ByteArray>()
 lateinit var imageProgress:OrderImageProgress
 var imageWidth=width;var imageHeight=screenHeight
 var imageMode=OrderImageCaptureMode.SingleScreen
 var previousImage:OrderImageSample?=null
 var pendingSample:OrderImageSample?=null
 var stalled=0
 var combined=firstNative;var previous=firstNative;var offset=0;var pages=1;var stopNote:String?=null;var nextAllowed=true
 val aliPages=native && platform=="eleme"
 var reread=false
 // The overlay wakes every 800 ms. Re-evaluate the order only when its text changes.
 var ended=false
 var itemStatus=AliItemStatus.Present
 var output=combined
 fun updateOrderStatus(){
  output=supplement?.merge(combined)?:combined
  if(output===combined)supplement=null
  ended=takeoutEnded(combined,platform)
  if(aliPages)itemStatus=aliItemStatus(output)
 }
 suspend fun readGap(region:OrderOcrGap):OrderSupplement? {
  fun active()=control.terminal==null && orderActivity(pkg,window)==activity
  val crop=try{
   captureCheckedGap(pkg,firstNative,region,active=::active,
    read={refresh->nativeFrame(refreshTree=refresh,keepAccess=true)},
    capture={orderScreenshot(window,region)},release=Bitmap::recycle)
  }finally{orderAccess.close()} ?: return null
  return try{
   if(!active())return null
   val lines=OrderOcrEngine.read(crop){assets.open("order-ocr/$it")}
   checkPage()
   if(active())readOrderSupplement(region,lines) else null
  }finally{crop.recycle()}
 }
 var lastScreenshotAt=0L
 suspend fun imageFrame():Bitmap{
  delay((550L-(android.os.SystemClock.elapsedRealtime()-lastScreenshotAt)).coerceAtLeast(0L))
  checkPage();if(Build.VERSION.SDK_INT<34)overlay.visible(false)
  try{if(Build.VERSION.SDK_INT<34)delay(180);checkPage();lastScreenshotAt=android.os.SystemClock.elapsedRealtime();val bitmap=orderScreenshot(window);try{checkPage();check(frames.isEmpty() || bitmap.width==imageWidth&&bitmap.height==imageHeight){"屏幕尺寸已变化，请重新开始采集"};return bitmap}catch(e:Throwable){bitmap.recycle();throw e}}finally{overlay.visible(true)}
 }
 suspend fun captureViewport(waitForStill:Boolean=false):Boolean {
  check(pkg !in takeoutApps)
  val bitmap=imageFrame()
  try {
   return withContext(Dispatchers.Default) {
    val sample=orderImageSample(bitmap)
    val previousSample=previousImage
    if(previousSample==null){
     imageWidth=bitmap.width;imageHeight=bitmap.height
     check(imageHeight<=18000 && imageWidth.toLong()*imageHeight<=24_000_000){"当前屏幕超过截图大小限制"}
     imageProgress=OrderImageProgress(imageWidth,imageHeight)
    } else {
     if(orderImageStill(previousSample,sample)){pendingSample=null;return@withContext false}
     if(waitForStill){
      val pending=pendingSample
      pendingSample=sample
      if(pending==null || !orderImageStill(pending,sample))return@withContext false
     }
     // Changed pixels with an apparent zero shift may be an expanding row.
     // Keep that viewport as a new segment instead of dropping its evidence.
     val delta=orderImageOffset(previousSample,sample,imageHeight)
     if(!imageProgress.add(delta?.takeIf{it>=16}))return@withContext false
    }
    frames.add(bitmap.orderImageBytes())
    previousImage=sample;pendingSample=null;pages=frames.size
    true
   }
  } finally { bitmap.recycle() }
 }
 try{
  if(native)updateOrderStatus() else captureViewport()
  val deadline=android.os.SystemClock.elapsedRealtime()+300_000
  while(true){
   checkPage()
   nextAllowed=nextAllowed && (if(native) pages<12 else imageProgress.canReadNext && frames.sumOf{it.size.toLong()}<32_000_000)
   val note=if(!nextAllowed && (!native || pages>=12))"已到采集上限，请完成保存或取消" else stopNote
   val mode=if(native)"${platformName}无障碍文字" else when(imageMode){
    OrderImageCaptureMode.SingleScreen->"已截当前一屏"
    OrderImageCaptureMode.Automatic->"自动滚动"
    OrderImageCaptureMode.Manual->"手动慢滑，停稳收录"
   }
   val canRead=gap!=null && pages==1 && !reread && itemStatus==AliItemStatus.Missing
   val tip=note?:when{
    canRead->"疑似漏菜。点本机识别截取订单窗口，只读缺行，图片不上传"
    itemStatus==AliItemStatus.AwaitingFees->"请继续翻页，读到费用后核对餐品"
    itemStatus==AliItemStatus.Missing->"餐品明细可能不全，完成只保存可读文字"
    ended->"已读到合计，可完成"
    else->null
   }
   val preview=supplement?.let{"\n补读 ${it.name} ×${it.units} ${it.price}"+if(it.omittedOptions)"（规格未完整读取）" else ""}.orEmpty()
   overlay.status("$mode · $pages 屏"+preview+tip?.let{"\n$it"}.orEmpty(),nextAllowed=nextAllowed,mode=imageMode,
    canRead=canRead,supplemented=supplement!=null,reread=reread)
   check(android.os.SystemClock.elapsedRealtime()<deadline){"采集等待超时，未保存"}
   val action=withTimeoutOrNull(800){control.awaitAction()}
   if(control.terminal==OrderCaptureAction.Cancel)throw CancellationException("用户取消采集")
   if(control.terminal==OrderCaptureAction.Finish){
    if(!native && imageMode==OrderImageCaptureMode.Manual && nextAllowed)captureViewport()
    break
   }
   if(action==OrderCaptureAction.UndoGap){
    supplement=null;stopNote=null;updateOrderStatus();continue
   }
   if(action==OrderCaptureAction.ReadGap && canRead){
    overlay.status("正在本机识别缺行，图片不上传…",canRead=true,recognizing=true)
    attemptedOcr=true
    supplement=try{withTimeoutOrNull(8_000){readGap(gap)}}
     catch(e:CancellationException){throw e}
     catch(_:Exception){null}
     catch(_:LinkageError){null}
    checkPage()
    updateOrderStatus()
    stopNote=if(supplement==null)"缺行未能可靠核对，保留原文字。请保持页面不动或重新摇动" else null
    continue
   }
   if(!nextAllowed)continue
   if(action==OrderCaptureAction.Manual || action==OrderCaptureAction.Automatic){
    imageMode=if(action==OrderCaptureAction.Manual)OrderImageCaptureMode.Manual else OrderImageCaptureMode.Automatic
    pendingSample=null;stalled=0;stopNote=null;continue
   }
   if(native && action!=OrderCaptureAction.Next)continue
   if(!native && imageMode==OrderImageCaptureMode.SingleScreen)continue
   if(!native && imageMode==OrderImageCaptureMode.Manual){
    captureViewport(waitForStill=true)
    continue
   }
   stopNote=null
   overlay.status(if(reread)"正在重读本屏…" else "正在读取下一屏…",busy=true,reread=reread)
   checkPage()
   if(!reread){
    // Leave more shared product rows on the first swipe, where a late banner can move the list.
    if(!orderSwipeForward(width,screenHeight,shortFirstPage=aliPages && pages==1)){
     if(native){
      reread=aliPages
      stopNote=if(reread)"滚动被中断，请重读本屏" else "滚动被中断，可重试"
      continue
     }
     imageMode=OrderImageCaptureMode.Manual;stopNote="滑动被中断，可手动慢滑或完成";continue
    }
    delay(700)
   }
   if(control.terminal==OrderCaptureAction.Cancel)throw CancellationException("用户取消采集")
   if(native){
    val result=readTakeoutPage(previous,screenHeight,allowRecheck=aliPages && !reread,read={nativeFrame()}){
     if(control.terminal!=null)return@readTakeoutPage false
     delay(260)
     control.terminal==null
    }
    if(control.terminal==OrderCaptureAction.Cancel)throw CancellationException("用户取消采集")
    if(result !is TakeoutPageRead.Aligned){
     reread=aliPages && result!=TakeoutPageRead.Stationary
     stopNote=when{
      result==TakeoutPageRead.Stationary->"画面未移动，可重试下一屏或完成保存"
      reread && result==TakeoutPageRead.Unreadable->"文字暂不可读，请停稳后重读本屏"
      reread->"未对齐，请往回滑一点，再点重读本屏"
      result==TakeoutPageRead.Unreadable->"后续文字暂不可读，可重试下一屏或完成已有范围"
      else->{nextAllowed=false;"文字未可靠对齐，请完成已有范围后补充采集"}
     }
     continue
    }
    reread=false
    val next=result.boxes
    val newOffset=offset+result.delta
    if(newOffset+screenHeight>18000){stopNote="已到文字高度上限，请完成保存或取消";nextAllowed=false;continue}
    combined=mergeTakeoutBoxes(combined,next,newOffset,offset,screenHeight);offset=newOffset;previous=next
    updateOrderStatus()
    pages++
   }else{
    if(captureViewport())stalled=0 else stalled++
    if(stalled>=2){imageMode=OrderImageCaptureMode.Manual;stopNote="画面已停止，可完成或手动慢滑"}
   }
   // Finish during a swipe includes the resulting viewport; no subsequent swipe is submitted.
   if(control.terminal==OrderCaptureAction.Finish)break
  }
  checkPage();if(control.terminal==OrderCaptureAction.Cancel)throw CancellationException("用户取消采集")
  control.requireFinish()
  android.util.Log.i("LifeShake","Order finish selected; pages=$pages; route=${if(native)"accessibility" else "long_screenshot"}")
  val now=Instant.now();val id="order_${UUID.randomUUID().toString().replace("-","")}"
  if(native){
   val complete=ended && itemStatus==AliItemStatus.Present
   val text=takeoutEnvelope(platform,width,offset+screenHeight,output,complete)
   val source=if(supplement!=null)"无障碍＋本机 OCR" else "无障碍"
   val title="${platformName}订单 · "+if(complete)source else "部分${source}文字"
   val item=JSONObject().put("source_id",id).put("kind","screen_text").put("title",title).put("text",text).put("app_package",pkg).put("started_at",now.toString()).put("ended_at",now.toString()).put("time_zone",ZoneId.systemDefault().id)
   app.enqueueActivities(this@collectTakeoutOrder,org.json.JSONArray().put(item),account,expectedOwner=owner)
   BillShakeStatus.message=when{
    !complete->"已保存所选范围的订单文字，商品或订单信息可能不完整"
    supplement!=null->"订单文字已保存，含本机补读的餐品，图片未上传"
    attemptedOcr->"订单文字已保存，未采用本机识别结果"
    else->"${platformName}订单文字已保存，未使用截图或 OCR"
   }+(stopNote?.let{"；$it"}?:"")
  }else{
   val encoded=withContext(Dispatchers.Default){encodeOrderSegments(frames,imageProgress.segments,imageWidth,imageHeight)}
   checkPage();control.requireFinish()
   val input=OrderCaptureSettings.apply(this@collectTakeoutOrder,account,JSONObject().put("captured_at",now.toString()).put("time_zone",ZoneId.systemDefault().id).put("app_package",pkg).put("batch_id",id))
   withContext(Dispatchers.IO){
    val capturedOn=now.atZone(ZoneId.systemDefault()).toLocalDate().toString()
    val attachments=encoded.mapIndexed{i,bytes->
     val attachmentId=if(encoded.size==1)id else "${id}_${i+1}"
     val title=if(encoded.size>1)"订单长截图 · 第 ${i+1}/${encoded.size} 段（含重叠）" else "订单长截图 · $pages 屏"
     val metadata=JSONObject().put("capability","life.capture_screenshot").put("input",JSONObject(input.toString()).put("title",title))
     CaptureAttachment(attachmentId,bytes,File(filesDir,"attachments/$attachmentId.enc"),capturedOn,title,metadata.toString())
    }
    app.queue.enqueueAttachmentBatch(owner,attachments) {
     check(app.activeCaptureSession().sameCaptureOwner(owner) && CaptureAppPermissions.shake(this@collectTakeoutOrder,owner,pkg)){"采集授权已变化"}
    }
    android.util.Log.i("LifeShake","Order saved at ${Instant.now()}; batch=$id; parts=${encoded.size}")
    SyncScheduler.schedule(this@collectTakeoutOrder,account,expedited=true)
   }
   val route=if(input.getString("recognition")=="save")"仅保存原件，不自动识别" else "同步后交给 Losna 识别"
   BillShakeStatus.message="本地已保存 $pages 屏${if(encoded.size>1)"，共 ${encoded.size} 段" else "长截图"}，等待上传。$route。可在 Life 订单查看进度"
  }
 }catch(e:CancellationException){if(control.terminal==OrderCaptureAction.Cancel)BillShakeStatus.message="本次采集已取消，未保存";throw e}
 finally{overlay.close()}
}
