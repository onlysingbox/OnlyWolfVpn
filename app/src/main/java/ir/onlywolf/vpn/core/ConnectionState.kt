package ir.onlywolf.vpn.core

/** Connection state machine. Stages advance only on real traffic tests. */
sealed interface ConnectionState {
    val labelFa: String

    data object Idle : ConnectionState {
        override val labelFa = "قطع"
    }
    data object StartingAether : ConnectionState {
        override val labelFa = "در حال اتصال Aether…"
    }
    data object StartingXray : ConnectionState {
        override val labelFa = "در حال اتصال Xray…"
    }
    data object StartingPsiphon : ConnectionState {
        override val labelFa = "در حال اتصال سایفون…"
    }
    data object StartingTor : ConnectionState {
        override val labelFa = "در حال اتصال تور…"
    }
    data object StartingWireGuard : ConnectionState {
        override val labelFa = "در حال اتصال وایرگارد…"
    }
    data object StartingOpenVpn : ConnectionState {
        override val labelFa = "در حال اتصال OpenVPN…"
    }
    data object StartingProxy : ConnectionState {
        override val labelFa = "در حال اتصال پروکسی اول…"
    }
    data object StartingTun : ConnectionState {
        override val labelFa = "در حال فعال‌کردن TUN…"
    }
    data object Connected : ConnectionState {
        override val labelFa = "متصل"
    }
    /** Tunnel dropped; auto-reconnecting while TUN is held (no leak). */
    data class Recovering(val reason: String) : ConnectionState {
        override val labelFa = "در حال بازیابی اتصال…"
    }
    /** A core died while connected: TUN stays up, traffic is blackholed. */
    data class KillSwitch(val reason: String) : ConnectionState {
        override val labelFa = "Kill switch فعال — ترافیک بلاک شده"
    }
    data class Error(val stage: String, val message: String) : ConnectionState {
        override val labelFa = "خطا در مرحله $stage"
    }

    val isBusy: Boolean
        get() = this is StartingAether || this is StartingXray || this is StartingTun ||
            this is StartingPsiphon || this is StartingTor || this is StartingProxy ||
            this is StartingWireGuard || this is StartingOpenVpn
    val isUp: Boolean
        get() = this is Connected || this is KillSwitch || this is Recovering
}
