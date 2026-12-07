package com.firetvoslight.launcher.core

import com.firetvoslight.launcher.core.SystemStart.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SystemStartTest {
    private val live = "12-06 22:00:17.585 I/ActivityManager(  525): START u0 {act=android.intent.action.VIEW (has data) flg=0x10000000 cmp=com.amazon.tv.livetv/.GuideWrapperActivity (has extras)} from uid 1000"
    private val home = "12-06 21:55:54.800 I/ActivityManager(  525): START u0 {act=android.intent.action.MAIN cat=[android.intent.category.HOME] flg=0x10200000 cmp=com.amazon.tv.launcher/.ui.HomeActivity_vNext (has extras)} from uid 1000"

    @Test fun liveButton() = assertEquals(Kind.LIVE_TV, SystemStart.parse(live))
    @Test fun homeButton() = assertEquals(Kind.HOME, SystemStart.parse(home))

    @Test fun ignoresOtherApps() {
        assertNull(SystemStart.parse(live.replace("from uid 1000", "from uid 10038")))
        assertNull(SystemStart.parse(home.replace("from uid 1000", "from uid 10038")))
        assertNull(SystemStart.parse("I/ActivityManager(  525): START u0 {act=android.intent.action.MAIN cmp=com.amazon.firetv.youtube/dev.cobalt.app.MainActivity} from uid 1000"))
        assertNull(SystemStart.parse("I/ActivityManager(  525): START u0 {(has data) cmp=com.amazon.tv.livetv/.guide.GuideActivity (has extras)} from uid 10028"))
        assertNull(SystemStart.parse(""))
    }

    @Test fun guideShown() =
        assertEquals(Kind.LIVE_TV_SHOWN, SystemStart.parse("12-06 23:33:15.274 I/ActivityManager(  523): Displayed com.amazon.tv.livetv/.guide.GuideActivity: +1s10ms (total +989ms)"))

    // 07/12 08:37: botão Ao vivo com o guia da Amazon desativado (pm disable-user). Nada abre; só esta linha.
    private val liveNoGuide = "12-07 08:37:30.113 I/ActivityManager(  523): START u0 {act=android.intent.action.VIEW (has data) flg=0x10000000 (has extras)} from uid 1000"

    @Test fun liveButtonWithGuideDisabled() = assertEquals(Kind.LIVE_TV, SystemStart.parse(liveNoGuide))

    @Test fun guideDisabledFormOnlyFromSystemAndWithoutComponent() {
        assertNull(SystemStart.parse(liveNoGuide.replace("from uid 1000", "from uid 10038")))
        assertNull(SystemStart.parse(liveNoGuide.replace("(has extras)}", "cmp=com.exemplo/.Main (has extras)}")))
    }
}
