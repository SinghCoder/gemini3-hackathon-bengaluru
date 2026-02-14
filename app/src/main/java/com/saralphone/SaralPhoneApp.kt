package com.saralphone

import android.app.Application

class SaralPhoneApp : Application() {
    companion object {
        lateinit var instance: SaralPhoneApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }
}
