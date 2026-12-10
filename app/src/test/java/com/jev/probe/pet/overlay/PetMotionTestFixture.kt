package com.jev.probe.pet.overlay

internal class PetMotionTestFixture {
    val clock = TimedOverlayScheduler()
    val pet = FakePetWindowSurface()
    val content = FakeContentWindowSurface()
    val panel = ReplyPanelController(content, clock)
    val saved = mutableListOf<PetAnchor>()
    val failures = mutableListOf<String>()
    var area = AvailableBounds(0, 24, 400, 800)
    val host = PetOverlayHost(pet, panel, OverlayBoundsResolver(8, 40, 1f),
        AvailableBoundsProvider { area }, object : PetPositionStore {
            override fun load(): PetAnchor? = saved.lastOrNull()
            override fun save(anchor: PetAnchor) { saved += anchor }
        }, 64, clock, { clock.nowMs }, { failures += it })
    init { panel.onInteractionChanged = host::onPanelInteractionChanged }
}
