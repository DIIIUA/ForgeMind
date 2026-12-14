package com.forgemind.app.data.db

import com.forgemind.app.data.config.ConfigurationWriteGate

internal class ConfigurationMcpDao(private val raw:McpServerDao,private val gate:ConfigurationWriteGate):McpServerDao by raw {
    override suspend fun updateEnabledOnly(id:String,enabled:Boolean)=gate.write{raw.updateEnabledOnly(id,enabled)}
    override suspend fun upsert(server:McpServerEntity)=gate.write{raw.upsert(server)}
    override suspend fun deleteById(id:String)=gate.write{raw.deleteById(id)}
}
internal class ConfigurationSshDao(private val raw:SshProfileDao,private val gate:ConfigurationWriteGate):SshProfileDao by raw {
    override suspend fun upsert(profile:SshProfileEntity)=gate.write{raw.upsert(profile)}
    override suspend fun clearDefault()=gate.write{raw.clearDefault()}
    override suspend fun deleteById(id:String)=gate.write{raw.deleteById(id)}
}
