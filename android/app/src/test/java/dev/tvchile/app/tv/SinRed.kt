package dev.tvchile.app.tv

// Las pruebas NO salen a internet (09-11): si la app alcanzaba a bajar la lista real de canales, según cuándo llegaba
// el zapping armaba su propia reserva y una prueba fallaba a veces. Se apunta la API a una dirección que rechaza al
// instante (puerto 9 de la propia máquina), así la lista llega vacía siempre y el resultado no depende de la red.
object SinRed {
    fun aplicar() {
        for ((name, v) in listOf("base" to "http://127.0.0.1:9", "key" to "prueba")) {
            Api::class.java.getDeclaredField(name).apply { isAccessible = true }.set(Api, v)
        }
        LiveSearch.offline = true // la búsqueda en vivo y las novedades tampoco salen a internet (1.9.192)
    }
}
