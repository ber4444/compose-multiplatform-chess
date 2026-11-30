package com.example.ondeviceai

/** No on-device model ships on desktop; see [VendorRouteExecutor]. */
actual suspend fun probeAvailableLocalVendors(): List<VendorRoute> = emptyList()
