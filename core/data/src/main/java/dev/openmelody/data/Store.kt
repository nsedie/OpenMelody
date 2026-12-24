package dev.openmelody.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

@Entity
data class Sample(@PrimaryKey val time: Long, val source: String, val l: Int?, val r: Int?, val box: Int?)

@Entity
data class Preset(@PrimaryKey val name: String, val json: String)

@Entity
data class LogEntry(@PrimaryKey(autoGenerate = true) val id: Long = 0, val time: Long, val text: String)

@Entity
data class Rule(@PrimaryKey val event: String, val command: String)

@Dao
interface StoreDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun sample(sample: Sample)
    @Query("SELECT * FROM Sample WHERE source=:source ORDER BY time DESC LIMIT 96")
    fun history(source: String): Flow<List<Sample>>
    @Query("DELETE FROM Sample WHERE time < :before")
    suspend fun prune(before: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun preset(preset: Preset)
    @Query("SELECT * FROM Preset ORDER BY name")
    fun presets(): Flow<List<Preset>>
    @Query("DELETE FROM Preset WHERE name=:name")
    suspend fun deletePreset(name: String)
    @Insert
    suspend fun log(entry: LogEntry)
    @Query("DELETE FROM LogEntry WHERE id NOT IN (SELECT id FROM LogEntry ORDER BY id DESC LIMIT 200)")
    suspend fun pruneLog()
    @Query("SELECT * FROM LogEntry ORDER BY id DESC LIMIT 30")
    fun logs(): Flow<List<LogEntry>>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun rule(rule: Rule)
    @Query("DELETE FROM Rule WHERE event=:event")
    suspend fun deleteRule(event: String)
    @Query("SELECT * FROM Rule ORDER BY event")
    fun rules(): Flow<List<Rule>>
    @Query("DELETE FROM Rule")
    suspend fun clearRules()
    @Query("DELETE FROM Preset")
    suspend fun clearPresets()
    @Transaction
    suspend fun replace(presets: List<Preset>, rules: List<Rule>) {
        clearRules()
        clearPresets()
        presets.forEach { preset(it) }
        rules.forEach { rule(it) }
    }
}

@Database(entities = [Sample::class, Preset::class, LogEntry::class, Rule::class], version = 1)
abstract class LocalDatabase : RoomDatabase() {
    abstract fun dao(): StoreDao
}

private val Context.preferences by preferencesDataStore("options")
private val key = stringPreferencesKey("audio")

object Backup {
    val events = listOf("Connected", "Both in ear", "Both in case", "Battery low")
    val commands = listOf("ANC", "OFF", "TRANSPARENCY", "DSP_ON", "DSP_OFF", "GAME_ON", "GAME_OFF")

    data class Snapshot(val audio: String, val presets: List<Preset>, val rules: List<Rule>)

    fun encode(snapshot: Snapshot) = JSONObject().apply {
        put("openmelody", 1)
        put("audio", JSONObject(snapshot.audio))
        put("presets", JSONArray().apply {
            snapshot.presets.forEach { put(JSONObject().put("name", it.name).put("audio", JSONObject(it.json))) }
        })
        put("rules", JSONArray().apply {
            snapshot.rules.forEach { put(JSONObject().put("event", it.event).put("command", it.command)) }
        })
    }.toString(2)

    fun decode(text: String): Snapshot {
        require(text.length <= 2_000_000)
        val root = JSONObject(text)
        require(root.getInt("openmelody") == 1)
        val presets = root.getJSONArray("presets")
        val rules = root.getJSONArray("rules")
        require(presets.length() <= 100 && rules.length() <= events.size)
        return Snapshot(root.getJSONObject("audio").toString(), List(presets.length()) { i ->
            val item = presets.getJSONObject(i)
            val name = item.getString("name")
            require(name.isNotBlank() && name.length <= 48)
            Preset(name, item.getJSONObject("audio").toString())
        }, List(rules.length()) { i ->
            val item = rules.getJSONObject(i)
            Rule(item.getString("event"), item.getString("command")).also {
                require(it.event in events && it.command in commands)
            }
        })
    }
}

class Store(private val context: Context) {
    private val db = Room.databaseBuilder(context, LocalDatabase::class.java, "openmelody.db").build()
    val dao = db.dao()
    suspend fun savedAudio() = context.preferences.data.first()[key]
    suspend fun saveAudio(json: String) { context.preferences.edit { it[key] = json } }
    suspend fun record(text: String) {
        dao.log(LogEntry(time = System.currentTimeMillis(), text = text))
        dao.pruneLog()
    }
    suspend fun export(audio: String) = Backup.encode(Backup.Snapshot(audio, dao.presets().first(), dao.rules().first()))
}
