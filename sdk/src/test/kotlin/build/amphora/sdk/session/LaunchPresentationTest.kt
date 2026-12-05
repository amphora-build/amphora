package build.amphora.sdk.session

import android.app.Activity
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LaunchPresentationTest {
    @Test
    fun `no host means a standalone session task`() {
        assertNull(LaunchPresentation().hostActivity)
    }

    @Test
    fun `a live host is used and a finishing one is not`() {
        val live = object : Activity() {}
        assertSame(live, LaunchPresentation(hostActivity = live).hostActivity)

        val finishing =
            object : Activity() {
                override fun isFinishing(): Boolean = true
            }
        assertNull(LaunchPresentation(hostActivity = finishing).hostActivity)
    }
}
