package com.sesameware.smartyard_oem

import com.sesameware.domain.model.response.CCTVData
import com.sesameware.smartyard_oem.ui.common.player.CCTVPreview
import org.junit.Assert.*
import org.junit.Test

class CCTVPreviewTest {
    private val camera = CCTVData(5, "Camera", null, null, "secret", "https://host:80/camera?id=1", "forpost", true, previewCacheTimestamp = 123)
    @Test fun identityIsLogicalStableAndOpaque() {
        val preview = CCTVPreview(camera)
        assertEquals(preview, CCTVPreview(camera.copy(name = "Renamed")))
        assertEquals(preview.cacheKey, CCTVPreview(camera).cacheKey)
        assertFalse(preview.toString().contains("secret"))
        assertFalse(preview.toString().contains("host"))
        assertNotEquals(preview.cacheKey, CCTVPreview(camera.copy(url = "https://host:81/camera?id=1")).cacheKey)
        assertNotEquals(preview.cacheKey, CCTVPreview(camera.copy(url = "https://host:80/camera?id=2")).cacheKey)
        assertNotEquals(preview.cacheKey, CCTVPreview(camera.copy(token = "new")).cacheKey)
        assertNotEquals(preview.cacheKey, CCTVPreview(camera.copy(previewCacheTimestamp = 124)).cacheKey)
        assertNotEquals(preview.cacheKey, CCTVPreview(camera, 1000).cacheKey)
    }
}
