package dev.tvchile.lgprueba

/** Puente a Node (nodestart.cpp). node::Start bloquea mientras el servicio corra y solo puede llamarse una vez por proceso. */
object NodeBridge {
    init { System.loadLibrary("node"); System.loadLibrary("nodestart") }
    @JvmStatic external fun start(args: Array<String>): Int
}
