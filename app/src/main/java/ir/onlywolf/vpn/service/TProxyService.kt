package ir.onlywolf.vpn.service

/**
 * JNI bridge to hev-socks5-tunnel. The native library is built in CI with
 * -DPKGNAME=ir/onlywolf/vpn/service so JNI_OnLoad registers these methods
 * on exactly this class.
 */
class TProxyService {
    external fun TProxyStartService(configPath: String, fd: Int): Boolean
    external fun TProxyStopService(): Boolean
    external fun TProxyIsRunning(): Boolean
    external fun TProxyGetStats(): LongArray

    companion object {
        init {
            System.loadLibrary("hev-socks5-tunnel")
        }
    }
}
