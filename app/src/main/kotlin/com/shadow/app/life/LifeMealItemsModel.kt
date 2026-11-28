package com.shadow.app.life

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal class MealItemsModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val life = app as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    val mealId: String? = saved["mealId"]
    private val day = saved.get<String>("day") ?: LocalDate.now().toString()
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
    var visible by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var receipt by mutableStateOf<JournalSubmission?>(null)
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

    private fun newId() = journalCommandId(UUID.randomUUID().toString()).also { saved["command"] = it }
    private fun initialDraft(): JSONObject {
        val names = saved.get<ArrayList<String>>("names").orEmpty()
        val rows = if (names.isEmpty()) JSONArray().put(JSONObject()) else JSONArray(names.map { JSONObject().put("name", it) })
        return JSONObject().put("date", day).put("zone", ZoneId.systemDefault().id).put("type", saved.get<String>("initialType") ?: "lunch")
            .put("note", saved.get<String>("initialNote").orEmpty()).put("paymentDate", day).put("photoDate", day).put("foods", rows)
    }

    fun resume() {
        visible = false
        ready = false
        owner = null
        createdMealId = null
        details = null
        reading?.cancel()
        observing?.cancel()
        message = null
        reading = viewModelScope.launch {
            try {
                val account = withContext(Dispatchers.IO) { store.active() }
                check(account != null && account.accountId == saved.get<String>("owner") && account.subjectId == saved.get<String>("subject")
                    && account.generation == saved.get<Long>("generation")) { "生活账号已切换，请从当前账号重新打开。" }
                owner = account
                visible = true
                if (mode != null) observe(account) else loadDetails(account)
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { message = publicError(failure) }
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
            store.submission(account, commandId).catch { message = "无法读取同步状态，请重试。"; ready = false }.collect {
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
        persistDraft(next)
        observe(account)
    }

    private fun persistDraft(value: JSONObject) {
        draft = value
        saved["draft"] = value.toString()
        message = null
    }

    fun change(key: String, value: Any) = persistDraft(JSONObject(draft.toString()).put(key, value))
    fun changeFood(index: Int, key: String, value: Any) {
        val copy = JSONObject(draft.toString())
        copy.getJSONArray("foods").getJSONObject(index).put(key, value)
        persistDraft(copy)
    }
    fun addFood() {
        val copy = JSONObject(draft.toString())
        if (copy.getJSONArray("foods").length() >= 100) { message = "每餐最多 100 个菜品。"; return }
        copy.getJSONArray("foods").put(JSONObject())
        persistDraft(copy)
    }
    fun removeDraftFood(index: Int) {
        val copy = JSONObject(draft.toString())
        val foods = copy.getJSONArray("foods")
        if (foods.length() > 1) foods.remove(index)
        persistDraft(copy)
    }
    fun submit() {
        val account = owner ?: return
        val action = mode ?: return
        if (busy || !ready || receipt != null) return
        val built = try { mealItemsCommand(action, draft) } catch (failure: Exception) {
            message = (failure as? IllegalArgumentException)?.message ?: "请补齐餐食信息。"
            return
        }
        busy = true
        message = null
        viewModelScope.launch {
            try {
                store.enqueue(account, commandId, built)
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
            try { store.retry(account, commandId); message = null }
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
        receipt = null
        resume()
    }

    fun revise() {
        if (receipt?.let { it.canCorrect || it.conflict } != true) return
        if (mealId != null) { returnToMeal(); return }
        // The stale expense selection is invalid after a revision conflict. Select it again explicitly.
        if (receipt?.conflict == true) {
            val next = JSONObject(draft.toString())
            for (key in listOf("recordId","recordRevision","recordLabel","asset","assetLabel")) next.remove(key)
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
        val label = listOfNotNull(entry.mealText("occurred_on"), entry.mealText("counterparty"), lifeMoneyText(entry.getString("amount"), entry.getString("currency"), entry.getInt("source_scale"))).joinToString(" · ")
        persistDraft(JSONObject(draft.toString()).put("recordId", mealIdValue(json.getString("record_id"))).put("recordRevision", json.getInt("revision")).put("recordLabel", label))
    }

    suspend fun images(row: CollectionRow): List<LifeOriginal> {
        val account = checkNotNull(owner)
        val link = LifeLibraryLink(mealIdValue(row.id), null)
        return readLifeApi(life, account, "/api/library/items/${link.id}") { link.resolve(it.readLifeJson()).originals.filter { asset -> asset.mime.startsWith("image/") } }
    }
    fun chooseImage(row: CollectionRow, image: LifeOriginal) =
        persistDraft(JSONObject(draft.toString()).put("asset", mealIdValue(image.id)).put("assetLabel", row.title))
    fun clearImage() {
        val next = JSONObject(draft.toString())
        next.remove("asset")
        next.remove("assetLabel")
        persistDraft(next)
    }
    suspend fun preview(imageId: String): android.graphics.Bitmap {
        val account = checkNotNull(owner)
        check(details?.sources?.any { it.imageId == imageId } == true)
        return readLifeApi(life, account, "/api/assets/${mealIdValue(imageId)}/preview") { stream ->
            val path = java.io.File.createTempFile("meal-preview-", ".part", life.cacheDir)
            try {
                java.io.RandomAccessFile(path, "rw").use { file ->
                    check(path.delete()) { "无法打开图片预览。" }
                    val buffer = ByteArray(8192)
                    while (true) {
                        val size = stream.read(buffer)
                        if (size < 0) break
                        check(file.length() + size <= 32L * 1024 * 1024) { "此图片超过本机预览大小。" }
                        file.write(buffer, 0, size)
                    }
                    file.seek(0)
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFileDescriptor(file.fd, null, bounds)
                    check(bounds.outWidth > 0 && bounds.outHeight > 0) { "此原件无法作为图片预览。" }
                    var factor = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / factor > 2048) factor *= 2
                    file.seek(0)
                    val display = android.graphics.BitmapFactory.Options().apply { inSampleSize = factor }
                    checkNotNull(android.graphics.BitmapFactory.decodeFileDescriptor(file.fd, null, display)) { "无法显示此图片。" }
                }
            } finally { path.delete() }
        }
    }
    private fun publicError(error: Exception) = (error as? IllegalStateException)?.message ?: "暂时无法读取餐食记录。"
}
