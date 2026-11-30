package com.forgemind.app.data.config

import android.content.Context
import androidx.room.withTransaction
import com.forgemind.app.data.credentials.CredentialVault
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.data.skills.SkillRepository

class RoomConfigurationTarget(context:Context,private val db:ForgeMindDatabase,
    settings:SettingsRepository,credentials:CredentialVault,skills:SkillRepository):
    ApplicationConfigurationTarget(context,settings,credentials,skills) {
    override suspend fun snapshot():ConfigurationDocument=db.withTransaction{super.snapshot()}
    override suspend fun connections()=db.withTransaction{db.mcpServerDao().getAll() to db.sshProfileDao().getAll()}
    override suspend fun replaceConnections(document:ConfigurationDocument)=db.withTransaction {
        db.mcpServerDao().getAll().forEach{db.mcpServerDao().deleteById(it.id)}
        db.sshProfileDao().getAll().forEach{db.sshProfileDao().deleteById(it.id)}
        document.mcpServers.forEach{db.mcpServerDao().upsert(it)}
        document.sshProfiles.forEach{db.sshProfileDao().upsert(it)}
    }
}
