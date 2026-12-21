package com.macedonga.visor.data.assistant.svc15

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.Exchange
import com.macedonga.visor.data.assistant.ModelConversation
import com.macedonga.visor.domain.model.assistant.TurnProblem
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.assistant.TurnSource
import java.io.File
import java.time.LocalDate
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Each turn in the diary, with its photo, audio and the day's lines; and how long the glasses give a turn. */
internal class TurnBook(
    private val context: Context,
    private val diary: DefaultDiaryRepository,
    private val store: DefaultAssistantConfigRepository,
    private val brain: ModelConversation,
    /** How long the glasses wait for an answer (assistant_on_sn.default_processing_timeout_s), when known. */
    private val processingTimeoutS: () -> Long?,
    /** The svc15 link now, if any. */
    private val link: () -> Svc15Link?,
    /** The app's language. */
    private val appLocale: () -> Locale,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) {
    private val photos: File get() = diary.photos
    private val audioDir: File get() = diary.audio

    // Days whose lines are being written, and the last turn each failed for, so a failure is not retried until there is more.
    private val writing: MutableSet<LocalDate> = Collections.newSetFromMap(ConcurrentHashMap())
    private val linesFailed = ConcurrentHashMap<LocalDate, Long>()

    /** The glasses give up after their processing timeout; speech and streaming need the last seconds of it. */
    fun budgetMs(): Long = (processingTimeoutS() ?: FACTORY_PROCESSING_S) * 1000 - DELIVERY_MS

    /** Into the diary, in the open conversation unless it names its own. */
    fun record(turn: TurnRecord) {
        if (turn.conversation.isNotEmpty()) return diary.record(turn)
        // A follow-up continues the open conversation; a new "Hey Meta" only if it comes right after the last turn.
        val window = if (link()?.fresh?.contains(turn.interactionId) == true) minOf(
            windowMs(),
            FRESH_WINDOW_MS
        ) else windowMs()
        diary.record(turn.copy(conversation = diary.conversationAt(turn.at, window)))
    }

    fun update(interaction: String, change: (TurnRecord) -> TurnRecord) =
        diary.update(interaction, change)

    /** [jpeg] as [turn]'s photo, in the diary once it is on disk. */
    fun keepPhoto(turn: String, jpeg: ByteArray) {
        val file = File(photos, "$turn.jpg")
        if (runCatching { photos.mkdirs(); file.writeBytes(jpeg) }.isSuccess) update(turn) {
            it.copy(
                image = file.path
            )
        }
    }

    /** [wav] as [turn]'s question audio, in the diary once it is on disk. */
    fun keepAudio(turn: String, wav: ByteArray) {
        val file = File(audioDir, "$turn.wav")
        if (runCatching { audioDir.mkdirs(); file.writeBytes(wav) }.isSuccess) update(turn) {
            it.copy(
                audio = file.path
            )
        }
    }

    /** What the model has heard of [id]'s conversation before it. */
    fun pastOf(id: String): List<Exchange> {
        val conversation = diary.turn(id)?.conversation ?: return emptyList()
        return diary.past(conversation, before = id).map {
            // A silent camera turn keeps the actions' names as its diary answer; the model gets only Visor's note of them.
            Exchange(it.question, if (it.onlyActed) "" else it.answer, it.actions)
        }
    }

    fun windowMs(): Long = store.config.value.memoryMinutes * 60_000L

    /** A day's lines are written again once its latest conversation has closed. */
    suspend fun keepLinesWritten() {
        diary.turns.map { list -> list.lastOrNull()?.let { it.date to it.at } }
            .distinctUntilChanged().collectLatest { last ->
                val (date, at) = last ?: return@collectLatest
                val closes = at + windowMs() - System.currentTimeMillis()
                if (closes > 0) delay(closes + LINES_GRACE_MS)
                writeLines(date)
            }
    }

    fun writeLines(date: LocalDate) {
        val turns =
            diary.turns.value.filter {
                // An answer too late for the glasses was still given.
                it.date == date && it.answer.isNotBlank() && when (it.problem) {
                    TurnProblem.None, TurnProblem.TooLate -> true
                    TurnProblem.OnGlasses, is TurnProblem.Failed -> false
                }
            }
        if (turns.isEmpty()) return
        val lastAt = turns.maxOf { it.at }
        val written = diary.lines.value[date]
        if (written != null && written.writtenAt > lastAt) return
        if (System.currentTimeMillis() - lastAt < windowMs() || linesFailed[date] == lastAt || !store.config.value.hasModel) return
        if (!writing.add(date)) return
        scope.launch {
            try {
                val text = turns.joinToString("\n\n") { t ->
                    val how = when (t.source) {
                        TurnSource.PHONE -> " (written in the app)"
                        TurnSource.LIVE_AI -> " (during Live AI, showing the camera)"
                        TurnSource.GLASSES -> if (t.image.isNotEmpty()) " (with a photo of what they were looking at)" else ""
                    }
                    "Q$how: ${t.question.ifBlank { "(spoken audio)" }}\nA: ${t.answer}"
                }
                diary.setLines(date, brain.dayLines(text, appLocale()))
                linesFailed.remove(date)
            } catch (error: Exception) {
                linesFailed[date] = lastAt
                say("The day's lines for $date were not written: ${error.message}")
            } finally {
                writing.remove(date)
            }
        }
    }

    /** What the glasses say when there is no model, or it failed. */
    fun fallback(locale: Locale): String {
        val (none, sorry) = FALLBACKS[locale.toLanguageTag().substringBefore('-')]
            ?: FALLBACKS.getValue("en")
        return if (store.config.value.hasModel) sorry else none
    }

    /** Why a home-network model can't be reached on Android 17 without the local network permission (#184), or "". */
    fun lanHint(error: Throwable): String {
        if (Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED) return ""
        val words = generateSequence(error) { it.cause }.joinToString(" ") { it.message.orEmpty() }
        return if (HOME_ADDRESS.containsMatchIn(words)) ". Visor may not use the local network: allow it in Settings > Meta AI" else ""
    }

    companion object {
        private const val FACTORY_PROCESSING_S = 20L
        private const val DELIVERY_MS = 4_000L
        private const val FRESH_WINDOW_MS = 2 * 60_000L

        // After a conversation closes, a moment before its day's lines are written.
        private const val LINES_GRACE_MS = 2_000L

        // The private IPv4 address a connect error names as the server ("to host/192.168.1.2"). Not the phone's own address
        // after "from", which is private on any home Wi-Fi.
        private val HOME_ADDRESS =
            Regex("to \\S*/(10|192\\.168|172\\.(1[6-9]|2\\d|3[01])|169\\.254)\\.\\d+\\.\\d+")
        private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        // What the glasses say when there is no model, and when the model fails, in each language the wearer can speak.
        private val FALLBACKS = mapOf(
            "en" to ("Visor is connected, but no AI model is set up yet. Add an API key in the app." to "Sorry, I couldn't get an answer."),
            "it" to ("Visor è collegato, ma non c'è ancora un modello. Aggiungi una chiave API nell'app." to "Scusa, non sono riuscito a ottenere una risposta."),
            "es" to ("Visor está conectado, pero aún no hay ningún modelo configurado. Añade una clave de API en la app." to "Lo siento, no he podido obtener una respuesta."),
            "fr" to ("Visor est connecté, mais aucun modèle n'est encore configuré. Ajoutez une clé API dans l'application." to "Désolé, je n'ai pas pu obtenir de réponse."),
            "de" to ("Visor ist verbunden, aber es ist noch kein Modell eingerichtet. Füge in der App einen API-Schlüssel hinzu." to "Entschuldigung, ich konnte keine Antwort bekommen."),
            "pt" to ("O Visor está conectado, mas ainda não há um modelo configurado. Adicione uma chave de API no app." to "Desculpe, não consegui obter uma resposta."),
            "nl" to ("Visor is verbonden, maar er is nog geen model ingesteld. Voeg een API-sleutel toe in de app." to "Sorry, ik kon geen antwoord krijgen."),
            "tr" to ("Visor bağlı, ancak henüz bir model ayarlanmadı. Uygulamada bir API anahtarı ekleyin." to "Üzgünüm, bir yanıt alamadım."),
            "hi" to ("Visor कनेक्ट है, लेकिन अभी कोई मॉडल सेट नहीं है। ऐप में एक API कुंजी जोड़ें।" to "माफ़ कीजिए, मुझे जवाब नहीं मिल सका।"),
            "ja" to ("Visorは接続されていますが、まだモデルが設定されていません。アプリでAPIキーを追加してください。" to "すみません、回答を取得できませんでした。"),
            "ko" to ("Visor가 연결되었지만 아직 모델이 설정되지 않았습니다. 앱에서 API 키를 추가하세요." to "죄송합니다. 답변을 받지 못했습니다."),
            "zh" to ("Visor 已连接，但还没有设置模型。请在应用中添加 API 密钥。" to "抱歉，我没能获得回答。"),
            "vi" to ("Visor đã kết nối, nhưng chưa có model AI. Hãy thêm API key trong ứng dụng." to "Xin lỗi, tôi không lấy được câu trả lời."),
            "ru" to ("Visor подключён, но модель ИИ ещё не настроена. Добавьте ключ API в приложении." to "Извините, не удалось получить ответ."),
            "uk" to ("Visor підключено, але модель ШІ ще не налаштовано. Додайте ключ API в застосунку." to "Вибачте, не вдалося отримати відповідь."),
            "pl" to ("Visor jest połączony, ale nie ma jeszcze skonfigurowanego modelu AI. Dodaj klucz API w aplikacji." to "Przepraszam, nie udało mi się uzyskać odpowiedzi."),
            "cs" to ("Visor je připojený, ale zatím není nastavený žádný model AI. Přidejte klíč API v aplikaci." to "Promiňte, nepodařilo se mi získat odpověď."),
            "ro" to ("Visor este conectat, dar încă nu este configurat niciun model AI. Adaugă o cheie API în aplicație." to "Îmi pare rău, nu am putut obține un răspuns."),
            "hu" to ("A Visor csatlakoztatva van, de még nincs beállítva AI-modell. Adj hozzá egy API-kulcsot az alkalmazásban." to "Sajnálom, nem sikerült választ kapnom."),
            "el" to ("Το Visor είναι συνδεδεμένο, αλλά δεν έχει ρυθμιστεί ακόμα μοντέλο AI. Προσθέστε ένα κλειδί API στην εφαρμογή." to "Συγγνώμη, δεν μπόρεσα να λάβω απάντηση."),
            "sv" to ("Visor är anslutet, men ingen AI-modell är inställd ännu. Lägg till en API-nyckel i appen." to "Tyvärr, jag kunde inte få något svar."),
            "da" to ("Visor er forbundet, men der er endnu ikke sat nogen AI-model op. Tilføj en API-nøgle i appen." to "Beklager, jeg kunne ikke få et svar."),
            "nb" to ("Visor er tilkoblet, men ingen AI-modell er satt opp ennå. Legg til en API-nøkkel i appen." to "Beklager, jeg fikk ikke noe svar."),
            "fi" to ("Visor on yhdistetty, mutta tekoälymallia ei ole vielä määritetty. Lisää API-avain sovelluksessa." to "Valitettavasti en saanut vastausta."),
            "he" to ("Visor מחובר, אבל עדיין לא הוגדר מודל AI. יש להוסיף מפתח API באפליקציה." to "סליחה, לא הצלחתי לקבל תשובה."),
            "ar" to ("Visor متصل، لكن لم يتم إعداد نموذج ذكاء اصطناعي بعد. أضف مفتاح API في التطبيق." to "عذرًا، لم أتمكن من الحصول على إجابة."),
            "id" to ("Visor sudah terhubung, tetapi belum ada model AI yang disiapkan. Tambahkan kunci API di aplikasi." to "Maaf, saya tidak bisa mendapatkan jawaban."),
            "th" to ("Visor เชื่อมต่อแล้ว แต่ยังไม่ได้ตั้งค่าโมเดล AI โปรดเพิ่มคีย์ API ในแอป" to "ขออภัย ไม่สามารถรับคำตอบได้"),
        )
    }
}
