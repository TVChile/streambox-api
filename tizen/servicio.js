// Entrada del servicio de la app en Samsung (Tizen «web service application»). Usa EL MISMO service.js de LG
// (cabeceras de los canales, retroceder, precarga, fuentes, torrents, Telegram); Tizen llama a onStart/onRequest/onExit.
// Solo escucha en 127.0.0.1. Consumo: 0 Worker/D1.
'use strict';
var svc = require('./service.js');
function start() { svc.listen(function () {}); }
module.exports.onStart = start;
module.exports.onRequest = start;
module.exports.onExit = function () {};
