package com.freeutils.dualroute.data.db

import androidx.room.TypeConverter
import com.freeutils.dualroute.data.model.MatchType
import com.freeutils.dualroute.data.model.NetworkType

class Converters {
    @TypeConverter fun fromNetworkType(v: NetworkType): String = v.name
    @TypeConverter fun toNetworkType(v: String): NetworkType = runCatching { NetworkType.valueOf(v) }.getOrDefault(NetworkType.DEFAULT)

    @TypeConverter fun fromMatchType(v: MatchType): String = v.name
    @TypeConverter fun toMatchType(v: String): MatchType = runCatching { MatchType.valueOf(v) }.getOrDefault(MatchType.DOMAIN_AND_SUBDOMAINS)
}
