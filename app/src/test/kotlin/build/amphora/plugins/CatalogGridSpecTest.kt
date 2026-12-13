package build.amphora.plugins

import androidx.compose.ui.unit.dp
import build.amphora.shell.ScreenLayout
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogGridSpecTest {
    @Test
    fun `the tablet store grid is four across with wide gaps`() {
        // 1120dp content minus two 28dp gutters: the reference tablet on its side.
        assertEquals(CatalogGridSpec(columns = 4, spacing = 16.dp), catalogGridSpec(ScreenLayout(1064.dp)))
    }

    @Test
    fun `the phone store grid is two across with tight gaps`() {
        assertEquals(CatalogGridSpec(columns = 2, spacing = 12.dp), catalogGridSpec(ScreenLayout(336.dp)))
        assertEquals(CatalogGridSpec(columns = 3, spacing = 12.dp), catalogGridSpec(ScreenLayout(616.dp)))
    }

    @Test
    fun `columns step up exactly where one more card fits`() {
        // Wide cards are 236dp with 16dp gaps: three need 740dp, four need 992dp.
        assertEquals(3, catalogGridSpec(ScreenLayout(991.dp)).columns)
        assertEquals(4, catalogGridSpec(ScreenLayout(992.dp)).columns)
        assertEquals(2, catalogGridSpec(ScreenLayout(720.dp)).columns)
        assertEquals(3, catalogGridSpec(ScreenLayout(740.dp)).columns)
    }
}
