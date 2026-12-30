package dev.pocketagent

import android.app.Activity
import android.app.Application
import android.os.Bundle

class App : Application() {
    lateinit var agent: Agent
        private set

    /** True while any of our screens is showing, so we only notify when the user is elsewhere. */
    val visible get() = started > 0
    private var started = 0

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { started++ }
            override fun onActivityStopped(a: Activity) { started-- }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        agent = Agent(this)
    }
}
