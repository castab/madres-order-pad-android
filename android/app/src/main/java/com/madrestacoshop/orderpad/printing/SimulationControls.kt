package com.madrestacoshop.orderpad.printing

/** Failure rehearsal offered only by the simulated build. */
enum class SimulatedMode(val label: String) {
    READY("Ready"),
    PAPER_LOW("Paper low"),
    PAPER_OUT("Paper out"),
    COVER_OPEN("Cover open"),
    DISCONNECTED("Unplugged"),
    FAILS_BEFORE_SEND("Fails before sending"),
    DIES_MID_SEND("Breaks mid-send"),
    SLOW("Slow (8 s)"),
}

interface SimulationControls {
    var mode: SimulatedMode
}
