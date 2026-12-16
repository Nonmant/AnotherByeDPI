package com.asterlike.zapret2ui.proxy

import java.util.Base64

/** Public Telegram seed, fetched 2026-12-16; never the device's client secret. */
internal object MiddleProxySeed {
    val bootstrap: ByteArray get() = Base64.getDecoder().decode(SEED)
    private const val SEED = "xPn6ypZ45rtIrWx+LOXA0kQwZF1VSt3rVUGeA02mJyHQRuqrblKrFKlaRD7Ps0Y+eaBaZmEq35yu2ovpqA2mmG+wpv84evhNiO86ZBNxPlwzd/bho9R9mfXgxW7s6PBcVMSQsHnjG++C/w7o8rCjJ1bSScXyEmmBbLcGGyZdshI="
    const val config = "# force_probability 10 10\ndefault 2;\nproxy_for 1 149.154.175.50:8888;\nproxy_for -1 149.154.175.50:8888;\nproxy_for 2 149.154.161.144:8888;\nproxy_for -2 149.154.161.184:8888;\nproxy_for 203 91.105.192.110:443;\nproxy_for -203 91.105.192.110:443;\nproxy_for 3 149.154.175.100:8888;\nproxy_for -3 149.154.175.100:8888;\nproxy_for 4 91.108.4.221:8888;\nproxy_for 4 91.108.4.192:8888;\nproxy_for 4 91.108.4.163:8888;\nproxy_for 4 91.108.4.180:8888;\nproxy_for 4 91.108.4.201:8888;\nproxy_for 4 91.108.4.227:8888;\nproxy_for 4 91.108.4.218:8888;\nproxy_for 4 91.108.4.146:8888;\nproxy_for 4 91.108.4.211:8888;\nproxy_for 4 91.108.4.187:8888;\nproxy_for -4 149.154.166.120:8888;\nproxy_for -4 149.154.164.250:8888;\nproxy_for 5 91.108.56.182:8888;\nproxy_for 5 91.108.56.148:8888;\nproxy_for -5 91.108.56.182:8888;\nproxy_for -5 91.108.56.148:8888;\n"
}
