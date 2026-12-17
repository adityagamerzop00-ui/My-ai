package com.localagent.data.db

import androidx.room.TypeConverter
import com.localagent.data.entity.*

class Converters {
    @TypeConverter fun valueType(v: ValueType) = v.name
    @TypeConverter fun toValueType(s: String) = ValueType.valueOf(s)
    @TypeConverter fun prefSource(v: PrefSource) = v.name
    @TypeConverter fun toPrefSource(s: String) = PrefSource.valueOf(s)
    @TypeConverter fun trigger(v: TriggerType) = v.name
    @TypeConverter fun toTrigger(s: String) = TriggerType.valueOf(s)
    @TypeConverter fun edge(v: EdgeRelation) = v.name
    @TypeConverter fun toEdge(s: String) = EdgeRelation.valueOf(s)
    @TypeConverter fun status(v: TaskStatus) = v.name
    @TypeConverter fun toStatus(s: String) = TaskStatus.valueOf(s)
    @TypeConverter fun blocker(v: BlockerType) = v.name
    @TypeConverter fun toBlocker(s: String) = BlockerType.valueOf(s)
}
