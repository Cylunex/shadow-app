package com.shadow.app.life

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.*
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.catch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal enum class MealCurrencySupport(val available: Boolean = false) {
    Checking, Supported(true), Cached(true), Unavailable, Unsupported
}

internal fun mealPaymentScope(account: ProductSession, capability: String, command: String) =
    JSONArray(listOf(account.accountId, account.subjectId, account.generation, account.apiBase, capability, command)).toString()

internal suspend fun readMealCurrencySupport(life: ShadowApp, account: ProductSession, capability: String): Boolean? = try {
    readLifeApi(life, account, "/api/capabilities/$capability", readTimeoutMillis = 5000) { stream ->
        val info = stream.readLifeJson()
        info.optString("name") == capability && info.optJSONObject("input_schema")
            ?.optJSONObject("properties")?.optJSONObject("payment")?.optJSONArray("anyOf")
            ?.mealRows()?.any { it.optJSONObject("properties")?.has("source_scale") == true } == true
    }
} catch (cancel: CancellationException) { throw cancel }
catch (failure: Exception) {
    if (failure.isTemporaryLifeReadFailure()) null else false
}

internal class MealItemsModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val life = app as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    private val photos = MealPhotoVault(life)
    private var readingPhoto: Job? = null
    val mealId: String? = saved["mealId"]
    private val day = saved.get<String>("day") ?: LocalDate.now().toString()
    private val initialMealType = saved.get<String>("initialType") ?: saved.get<String>("defaultMealType")
        ?: suggestedMeal(java.time.LocalTime.now().hour).also { saved["defaultMealType"] = it }
    private var commandId = saved.get<String>("command") ?: newId()
    private var owner: ProductSession? = null
    private var reading: Job? = null
    private var observing: Job? = null
    var details by mutableStateOf<MealDetails?>(null)
        private set
    var mode by mutableStateOf(saved.get<String>("mode")?.let(MealAction::valueOf) ?: MealAction.Create.takeIf { mealId == null })
        private set
    var draft by mutableStateOf(saved.get<String>("draft")?.let(::JSONObject) ?: initialDraft().also { saved["draft"] = it.toString() })
        private set
    val draftChanged: Boolean
        get() = mode != null && draft.toString() != (saved.get<String>("initialDraft") ?: initialDraft().toString())
    var visible by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var receipt by mutableStateOf<JournalSubmission?>(null)
        private set
    var invalidFood by mutableStateOf<MealFoodError?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var createdMealId by mutableStateOf<String?>(null)
        private set
    fun createdMealIntent(context: android.content.Context): android.content.Intent? {
        val account = owner ?: return null
        return createdMealId?.let { LifeWorkspaceActivity.mealIntent(context, LocalDate.parse(draft.getString("date")), it, account) }
    }
    fun paymentIntent(context: android.content.Context, payment: MealPayment): android.content.Intent? = owner?.let {
        LifeDayDetailActivity.intent(context, it, DayRecordTarget("money", "money_entry", payment.recordId, null))
    }
    fun templateIntent(context: android.content.Context): android.content.Intent? {
        val account = owner ?: return null
        val source = details?.meal ?: return null
        return LifeMealTemplatesActivity.intent(context, account, source.date, source.id)
    }

    private fun newId() = journalCommandId(UUID.randomUUID().toString()).also { saved["command"] = it }
    private fun initialDraft(): JSONObject {
        val names = saved.get<ArrayList<String>>("names").orEmpty()
        val rows = if (names.isEmpty()) JSONArray().put(JSONObject()) else JSONArray(names.map { JSONObject().put("name", it) })
        saved.get<String>("initialFood")?.takeIf { names.size == 1 }?.let { id ->
            val food=mealIdValue(id)
            val source=saved.get<String>("initialFoodSnapshot")?.let(::JSONObject)
            if(source?.mealText("food_ref_id")==food && source.mealText("name")==names.single()) rows.put(0,source)
            else rows.getJSONObject(0).put("food_ref_id",food)
        }
        return JSONObject().put("date", day).put("zone", ZoneId.systemDefault().id).put("type", initialMealType)
            .put("note", saved.get<String>("initialNote").orEmpty()).put("paymentDate", day).put("photoDate", day).put("foods", rows)
    }

    fun resume() {
        reading?.cancel()
        message = null
        reading = viewModelScope.launch {
            try {
                val account = withContext(Dispatchers.IO) { store.active() }
                if (account == null || account.accountId != saved.get<String>("owner") || account.subjectId != saved.get<String>("subject")
                    || account.generation != saved.get<Long>("generation")) {
                    observing?.cancel(); readingPhoto?.cancel()
                    saved.remove<String>("verifiedPayment")
                    owner = null; visible = false; ready = false
                    details = null; receipt = null; createdMealId = null
                    error("生活账号已切换，请从当前账号重新打开。")
                }
                owner = account
                val repeat = saved.get<String>("repeatMeal")
                if (repeat != null && !draft.optBoolean("repeated")) {
                    check(mealId == null && mode == MealAction.Create)
                    val id = mealIdValue(repeat)
                    val source = readLifeApi(life,account,"/api/life/records/$id") { MealDetails.read(id,it.readLifeJson()) }
                    val value = repeatMealDraft(source, LocalDate.parse(day), ZoneId.systemDefault())
                    persistDraft(value)
                    saved["initialDraft"] = value.toString()
                }
                val handoff = saved.get<String>("handoffDraft")
                if (handoff != null && saved.get<Boolean>("handoffApplied") != true) {
                    val (group,sourceMeal) = withContext(Dispatchers.IO) {
                        val candidate=resumedHandoff(life,account,handoff)
                        val source=recoveredTarget(candidate.scope)?.let { target ->
                            readLifeApi(life,account,requireNotNull(target.path)){input->MealDetails.read(target.id,input.readLifeJson())}
                        }
                        candidate to source
                    }
                    life.checkLifeAccount(account)
                    commandId = group.command(account)
                    saved["command"] = commandId
                    persistDraft(group.mealDraft(initialDraft(),sourceMeal))
                    saved["handoffApplied"] = true
                }
                val orderExpense=saved.get<String>("orderExpense")
                if(orderExpense!=null && saved.get<Boolean>("orderApplied")!=true) {
                    val id=mealIdValue(orderExpense)
                    val record=readLifeApi(life,account,"/api/life/records/$id?sections=money"){it.readLifeJson()}
                    val existing=if(mealId!=null)loadDetails(account) else null
                    life.checkLifeAccount(account)
                    if(existing!=null && existing.payments.any { it.recordId==id }) {
                        saved["orderApplied"]=true
                        message="这笔付款已关联本餐。"
                    }else{
                        val base=if(existing==null)initialDraft() else initialDraft().put("meal",existing.meal.id)
                            .put("revision",existing.meal.revision).put("date",existing.meal.date.toString()).put("zone",existing.meal.zone)
                        val value=withOrderExpense(base,id,record)
                        if(existing!=null){
                            mode=MealAction.LinkPayment
                            saved["mode"]=MealAction.LinkPayment.name
                            commandId=newId()
                        }
                        persistDraft(value)
                        saved["initialDraft"]=value.toString()
                        saved["orderApplied"]=true
                    }
                }
                withContext(Dispatchers.IO) { photos.recover(account) }
                visible = true
                consumePhoto()
                if (mode == null) { if(orderExpense==null || details==null)loadDetails(account) }
                else if (observing?.isActive != true) observe(account)
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                if (owner == null) clearCamera()
                message = publicError(failure)
            }
        }
    }

    private suspend fun loadDetails(account: ProductSession): MealDetails {
        val id = mealIdValue(checkNotNull(mealId))
        return readLifeApi(life, account, "/api/life/records/$id") { MealDetails.read(id, it.readLifeJson()) }
            .also { details = it; ready = true }
    }

    private fun observe(account: ProductSession) {
        observing?.cancel()
        ready = false
        receipt = null
        observing = viewModelScope.launch {
            val id = commandId
            val rows = store.submission(account,id)
            val statuses = if (draft.mealText("localPhoto") == null) rows else rows.combine(
                WorkManager.getInstance(life).getWorkInfosForUniqueWorkFlow(mealPhotoWorkName(id, account.generation)).onStart { emit(emptyList()) }
            ) { row, jobs ->
                row ?: if (withContext(Dispatchers.IO) { photos.staged(account,id) }) {
                    val failed = jobs.any { it.state == WorkInfo.State.FAILED } && jobs.none { !it.state.isFinished }
                    JournalSubmission(id,if (failed) JournalStatus.FAILED else JournalStatus.QUEUED,
                        if (failed) "餐照仍在手机加密队列中，可重试上传。" else "餐照与表单已加密保存，联网后按本次提交同步。")
                } else null
            }
            statuses.catch { message = "无法读取同步状态，请重试。"; ready = false }.collect {
                receipt = it
                ready = true
                if (it?.status == JournalStatus.COMMITTED && mode == MealAction.Create) {
                    createdMealId = try { withContext(Dispatchers.IO) {
                        life.checkLifeAccount(account)
                        val row = life.database.commands().command(commandId)
                        if (row == null || row.accountId != account.accountId || row.subjectId != account.subjectId ||
                            row.state != "committed" || row.capability != "life.record_meal") return@withContext null
                        val result = runCatching { JSONObject(life.queue.receiptBody(row)) }.getOrNull() ?: return@withContext null
                        if (result.optString("command_id") != commandId || result.optString("status") != "committed" ||
                            result.optString("capability") != row.capability) return@withContext null
                        val id = result.optJSONObject("actual_values")?.mealText("meal_id") ?: return@withContext null
                        id.takeIf { candidate -> result.optJSONArray("resources")?.mealRows()?.any { ref ->
                            ref.optString("type") == "meal" && ref.optString("id") == candidate
                        } == true }
                    } } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
                }
            }
        }
    }

    fun begin(action: MealAction, selected: MealItemData? = null) {
        val account = owner ?: return
        val data = details ?: return
        val next = initialDraft().put("meal", data.meal.id).put("revision", data.meal.revision)
            .put("date", data.meal.date.toString()).put("zone", data.meal.zone)
            .put("paymentDate", data.meal.date.toString()).put("photoDate", data.meal.date.toString())
        if (selected != null) next.put("itemId", selected.id).put("itemRevision", selected.revision)
            .put("originalFood", selected.input).put("foods", JSONArray().put(JSONObject(selected.input)))
        mode = action
        saved["mode"] = action.name
        commandId = newId()
        saved["initialDraft"] = next.toString()
        persistDraft(next)
        observe(account)
    }

    private fun persistDraft(value: JSONObject) {
        invalidFood = null
        draft = value
        saved["draft"] = value.toString()
        message = null
    }

    fun change(key: String, value: Any) = persistDraft(JSONObject(draft.toString()).put(key, value))
    fun changeFood(index: Int, key: String, value: Any) {
        val copy = JSONObject(draft.toString())
        val foods=copy.getJSONArray("foods")
        val row=foods.getJSONObject(index)
        updateMealDraftFood(row, key, value)
        persistDraft(copy)
    }
    fun addFood() {
        val copy = JSONObject(draft.toString())
        if (copy.getJSONArray("foods").length() >= 100) { message = "每餐最多 100 个菜品。"; return }
        copy.getJSONArray("foods").put(JSONObject())
        persistDraft(copy)
    }
    suspend fun foodOptions(query:String,cursor:String?):MealFoodOptions {
        val account = requireNotNull(owner)
        return mealFoodOptions(query,LocalDate.parse(draft.getString("date")),draft.getString("zone"),cursor) { path ->
            readLifeApi(life,account,path) { it.readLifeJson() }
        }
    }

    suspend fun addSelectedFoods(selected:List<JSONObject>) {
        val account=requireNotNull(owner)
        check(ready && !busy && receipt==null && mode in setOf(MealAction.AddFood,MealAction.Create))
        val rows=selected.map { choice ->
            val foodId=choice.mealText("id")
            choice.optJSONObject("snapshot") ?: if(foodId==null) JSONObject().put("name",choice.getString("name"))
            else {
                val result=diningPage("dish",foodId,"","",LocalDate.parse(draft.getString("date")),emptyMap()) { path ->
                    readLifeApi(life,account,path) { it.readLifeJson() }
                }
                profileFood(result.getJSONArray("items").getJSONObject(0))
            }
        }
        life.checkLifeAccount(account)
        check(ready && !busy && receipt==null && owner==account)
        val foods=mergeMealFoods(draft.getJSONArray("foods"),rows)
        require(mode==MealAction.Create || mode==MealAction.AddFood && foods.length()==1)
        persistDraft(JSONObject(draft.toString()).put("foods",foods))
    }

    fun removeDraftFood(index: Int) {
        val copy = JSONObject(draft.toString())
        val foods = copy.getJSONArray("foods")
        if (foods.length() > 1) foods.remove(index)
        persistDraft(copy)
    }
    suspend fun paymentSupport(action: MealAction): MealCurrencySupport {
        val account = owner ?: return MealCurrencySupport.Unavailable
        val capability = if (action == MealAction.Create) "life.record_meal" else "life.add_meal_payment"
        val command = commandId
        // Only reuse a successful check for this very draft, after a temporary read failure.
        val scope = mealPaymentScope(account, capability, command)
        val supported = readMealCurrencySupport(life, account, capability)
        if (owner != account || mode != action || commandId != command) return MealCurrencySupport.Unavailable
        return when (supported) {
            true -> {
                saved["verifiedPayment"] = scope
                MealCurrencySupport.Supported
            }
            false -> {
                saved.remove<String>("verifiedPayment")
                MealCurrencySupport.Unsupported
            }
            null -> if (saved.get<String>("verifiedPayment") == scope) MealCurrencySupport.Cached
                else MealCurrencySupport.Unavailable
        }
    }

    fun submit() {
        val account = owner ?: return
        val action = mode ?: return
        if (busy || !ready || receipt != null) return
        val local = draft.mealText("localPhoto")
        val frozen = JSONObject(draft.toString())
        if (local != null) frozen.put("asset","assetv_pending_photo")
        val built = try { mealItemsCommand(action, frozen) } catch (failure: Exception) {
            invalidFood = (failure as? MealFoodError)?.takeIf { it.row != null }
            message = (failure as? IllegalArgumentException)?.message ?: "请补齐餐食信息。"
            return
        }
        busy = true
        message = null
        viewModelScope.launch {
            try {
                if (local == null) store.enqueue(account, commandId, built)
                else withContext(Dispatchers.IO) {
                    photos.prepare(account,commandId,local,built)
                    MealPhotoVault.schedule(life,account,commandId)
                }
                if (account == owner) observe(account)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { message = "未能存入本机，请重试。" }
            finally { busy = false }
        }
    }

    fun retry() {
        val account = owner ?: return
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                if (withContext(Dispatchers.IO) { photos.staged(account,commandId) }) MealPhotoVault.schedule(life,account,commandId)
                else store.retry(account, commandId)
                message = null
            }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { message = "暂时无法重新同步。" }
            finally { busy = false }
        }
    }

    fun returnToMeal() {
        observing?.cancel()
        mode = null
        saved.remove<String>("mode")
        saved.remove<String>("draft")
        saved.remove<String>("initialDraft")
        receipt = null
        resume()
    }

    fun revise() {
        if (receipt?.let { it.canCorrect || it.conflict } != true) return
        if (mealId != null) { returnToMeal(); return }
        // The stale expense selection is invalid after a revision conflict. Select it again explicitly.
        if (receipt?.conflict == true) {
            val next = JSONObject(draft.toString())
            for (key in listOf("recordId","recordRevision","recordLabel","asset","assetLabel","localPhoto")) next.remove(key)
            persistDraft(next)
        }
        commandId = newId()
        owner?.let(::observe)
    }

    suspend fun choices(photo: Boolean, query: String, cursor: String?): CollectionPage {
        val account = checkNotNull(owner)
        val domain = if (photo) LifeCollection.Library else LifeCollection.Money
        return readLifeApi(life, account, domain.path(query, cursor)) { input ->
            val json = input.readLifeJson()
            val valid = json.getJSONArray("items").mealRows().filter {
                if (photo) it.optString("kind") == "library_item"
                else it.optString("kind") == "money_entry" && it.optString("entry_type") == "expense"
            }.map { it.getString("id") }.toSet()
            val page = domain.page(json, query)
            page.copy(rows = page.rows.filter { it.id in valid })
        }
    }

    suspend fun selectPayment(row: CollectionRow) {
        val account = checkNotNull(owner)
        val entryId = mealIdValue(row.id)
        val json = readLifeApi(life, account, "/api/life/records/$entryId?sections=money") { it.readLifeJson() }
        val entry = json.getJSONObject("money_entry")
        check(json.getString("state") == "confirmed" && entry.getString("id") == entryId && entry.getString("entry_type") == "expense")
        val label = listOfNotNull(entry.mealText("occurred_on"), entry.mealText("counterparty"), lifeMoneyText(entry.getString("amount"), entry.getString("currency"))).joinToString(" · ")
        persistDraft(JSONObject(draft.toString()).put("recordId", mealIdValue(json.getString("record_id"))).put("recordRevision", json.getInt("revision")).put("recordLabel", label))
    }

    suspend fun images(row: CollectionRow): List<LifeOriginal> {
        val account = checkNotNull(owner)
        val link = LifeLibraryLink(mealIdValue(row.id), null)
        return readLifeApi(life, account, "/api/library/items/${link.id}") { link.resolve(it.readLifeJson()).originals.filter { asset -> asset.mime.startsWith("image/") } }
    }
    fun chooseImage(row: CollectionRow, image: LifeOriginal) {
        clearImage()
        persistDraft(JSONObject(draft.toString()).put("asset", mealIdValue(image.id)).put("assetLabel", row.title))
    }
    fun cameraUri(): Uri {
        val o = requireNotNull(owner)
        life.checkLifeAccount(o); clearCamera()
        val name = UUID.randomUUID().toString();saved["camera"]=name
        return MealPhotoVault.camera(life,name)
    }
    fun cameraResult(success:Boolean){
        if (!success) { clearCamera();return }
        val name=saved.get<String>("camera") ?: return
        saved["selectedCamera"]=name;consumePhoto()
    }
    fun galleryResult(uri: Uri?) {
        if (uri?.scheme != "content") return
        try {
            life.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Some document providers only grant temporary access.
        }
        saved["selectedImage"]=uri.toString();consumePhoto()
    }
    fun cameraUnavailable() {clearCamera();message="无法打开相机，请从相册选择照片。"}
    private fun clearCamera(){ saved.remove<String>("camera")?.let { name -> viewModelScope.launch(Dispatchers.IO) { MealPhotoVault.cameraFile(life,name).delete() } };saved.remove<String>("selectedCamera") }
    private fun consumePhoto() {
        val o=owner ?: return
        val cam = saved.get<String>("selectedCamera")
        val image = saved.get<String>("selectedImage")?.toUri()
        if ((cam==null && image==null) || readingPhoto?.isActive==true) return
        val id=commandId
        busy=true
        readingPhoto=viewModelScope.launch {
            try {
                val local=withContext(Dispatchers.IO){
                    life.checkLifeAccount(o)
                    val data=if(cam!=null) MealPhotoVault.cameraFile(life,cam).inputStream()
                        else requireNotNull(life.contentResolver.openInputStream(requireNotNull(image)))
                    photos.store(o,data)
                }
                if(owner==o && commandId==id && receipt==null && mode in setOf(MealAction.Create,MealAction.Photo)){
                    clearImage();persistDraft(JSONObject(draft.toString()).put("localPhoto",local).put("assetLabel",if(cam!=null)"刚拍摄的餐照" else "相册中的餐照"))
                }else withContext(Dispatchers.IO) { photos.removeDraft(o,local) }
            }catch(c:CancellationException){throw c}
            catch(e:Exception){message=(e as? IllegalArgumentException)?.message ?: (e as? IllegalStateException)?.message ?: "无法读取所选餐照，请重新选择。"}
            finally{
                if(cam!=null) clearCamera()
                if (image != null) {
                    saved.remove<String>("selectedImage")
                    try {
                        life.contentResolver.releasePersistableUriPermission(image, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        // The temporary grant may already have expired.
                    }
                }
                busy=false
            }
        }
    }
    fun clearImage() {
        val next = JSONObject(draft.toString())
        next.remove("asset")
        next.remove("assetLabel")
        val local=next.mealText("localPhoto")
        if(local!=null) owner?.let { account ->
            val id = commandId
            viewModelScope.launch(Dispatchers.IO) {
                if (!photos.staged(account,id)) photos.removeDraft(account,local)
            }
        }
        next.remove("localPhoto")
        persistDraft(next)
    }
    suspend fun preview(imageId: String, maxEdge: Int): android.graphics.Bitmap {
        val account = checkNotNull(owner)
        check(details?.sources?.any { it.imageId == imageId } == true)
        return readMealPhoto(life, account, imageId, maxEdge)
    }
    private fun publicError(error: Exception) = (error as? IllegalStateException)?.message ?: "暂时无法读取餐食记录。"
}
