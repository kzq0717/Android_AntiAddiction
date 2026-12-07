package com.tvguardian.antiaddiction

import android.app.Application
import com.tvguardian.antiaddiction.data.content.ContentDatabaseRepository
import com.tvguardian.antiaddiction.data.local.UserDatabase
import com.tvguardian.antiaddiction.platform.boot.BootGuardPreferences
import com.tvguardian.antiaddiction.platform.capability.AndroidDeviceCapabilityService
import com.tvguardian.antiaddiction.security.license.LicenseManager
import com.tvguardian.antiaddiction.security.pin.PinManager

class TvGuardianApp : Application() {
    lateinit var userDatabase: UserDatabase
        private set
    lateinit var contentRepository: ContentDatabaseRepository
        private set
    lateinit var capabilityService: AndroidDeviceCapabilityService
        private set
    lateinit var pinManager: PinManager
        private set
    lateinit var licenseManager: LicenseManager
        private set
    lateinit var bootPreferences: BootGuardPreferences
        private set

    override fun onCreate() {
        super.onCreate()
        userDatabase = UserDatabase.getInstance(this)
        contentRepository = ContentDatabaseRepository(this)
        capabilityService = AndroidDeviceCapabilityService(this)
        pinManager = PinManager()
        licenseManager = LicenseManager(this)
        bootPreferences = BootGuardPreferences(this)
    }
}
