# CallLab

Laboratorio de llamadas para Android. Haz llamadas en las que el otro lado oye **audios y voz sintética en vez de tu micrófono**, detecta las **teclas que pulsa** y monta **reglas tipo centralita** (IVR, bots de teclas, encuestas, contestadores…).

## Modos de llamada

| Modo | Qué necesitas | Audio y voz | Detecta teclas |
|---|---|---|---|
| **Cuenta SIP** | Una cuenta de un operador VoIP (Zadarma, Netelip, Vozelia…) o de tu centralita | ✅ | ✅ |
| **IP directa** | Nada: otro móvil con CallLab en la misma WiFi | ✅ | ✅ |
| **SIM (experimental)** | Nada | ⚠️ por el altavoz | ❌ |

Android no deja que una app meta audio en una llamada normal de la SIM ni que oiga al otro lado (eso solo lo pueden hacer las apps del sistema o con root). Por eso el modo completo va por VoIP. El modo SIM es un apaño: llama con tu SIM y reproduce el guion por el altavoz para que lo coja el micro.

## Guiones

Se escriben en español, una orden por línea:

```
voz: es-ES
espera: 8

[inicio]
decir: Hola, son las {hora}. Pulsa 1 para dedicar una canción o 2 para salir.
1 -> dedica
2 -> adios
nada -> inicio

[dedica]
audio: sintonia
decir: Marca el número de la canción y pulsa almohadilla.
recoger: 3
decir: Has elegido la {teclas}. ¡Gracias!
ir: adios

[adios]
decir: ¡Hasta pronto!
colgar
```

| Orden | Qué hace |
|---|---|
| `decir: texto` | Voz sintética (motor del móvil) |
| `audio: nombre` | Reproduce un audio importado (mp3, m4a, wav, ogg… se convierten solos) |
| `pausa: 2` | Silencio en segundos |
| `enviar: 123#` | Manda tonos DTMF |
| `recoger: 4` | Recoge 4 teclas (o hasta `#`) en `{teclas}` |
| `ir: nodo` / `colgar` | Saltar / terminar |
| `1 -> nodo`, `123 -> nodo` | Reglas de teclas (funcionan aunque esté sonando algo) |
| `cualquiera ->`, `otra ->`, `nada ->` | Cualquier tecla, tecla sin regla, sin respuesta |

Variables: `{tecla}` `{teclas}` `{numero}` `{hora}` `{fecha}`.

Cada guion se puede **probar en el propio móvil** con un teclado en pantalla, sin llamar a nadie.

## Más cosas

- **Contestador automático**: contesta las llamadas SIP o IP que te entren y ejecuta un guion.
- **Control manual en la llamada**: botonera con tus audios, escribir texto para que lo diga la voz, enviar teclas, lanzar o parar guiones.
- **Grabación** opcional de las llamadas (se guardan en Música/CallLab).
- Opción de usar también el micrófono.

## Instalar

Descarga `CallLab.apk` de **Releases**. Requiere Android 10 o superior.

## Licencia

Usa [Linphone SDK](https://www.linphone.org/) (GPLv3), así que CallLab también se distribuye bajo GPLv3.
