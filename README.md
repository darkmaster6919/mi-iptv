# Mi IPTV - Prototipo 1

Objetivo: reproducir un canal y comparar la imagen con y sin AISR y con el filtro de la app.

Estado: el código NO se ha compilado ni probado todavía.

## Compilar
- Android Studio: abrir esta carpeta, esperar la sincronización y usar Run, o Build > Build APK(s).
- GitHub Actions: subir el contenido a un repositorio privado (incluida la carpeta .github)
  y descargar el artefacto "mi-iptv-prototipo-1" desde la pestaña Actions.

APK generado: app/build/outputs/apk/debug/app-debug.apk

## Uso
1. Escribir el enlace de un canal y pulsar Reproducir.
2. Con el panel oculto: Arriba cambia el modo, Abajo muestra u oculta los datos, OK abre el panel.

## Xtream Codes
Botón "Xtream" del panel: escribir servidor, usuario y clave y pulsar Conectar. Se cargan los canales en vivo;
"Categoría" cambia el filtro, "Buscar canal" filtra por nombre y al elegir un canal se reproduce.
Back cierra la lista. Se usa m3u8 si la cuenta lo permite; si no, ts.

## Modos
- Original: sin filtros de la app.
- Nítido: filtro de nitidez (solo hasta 1080p y sin HDR).
- Auto: igual que Nítido, pero se apaga 3 minutos si el estado térmico llega a moderado
  o si se pierden más de 15 cuadros en 10 segundos.

Cada cambio de modo reinicia la reproducción y los contadores.

## Prueba (mismo canal, 30 minutos cada caso)
| Caso | AISR (ajustes del equipo) | Modo | Cuadros perdidos | Estado térmico | Imagen |
|---|---|---|---|---|---|
| 1 | Desactivado | Original | | | |
| 2 | Activado | Original | | | |
| 3 | Desactivado | Nítido | | | |
| 4 | Activado | Nítido | | | |

## Aviso
El enlace se guarda sin cifrar en el equipo y suele incluir usuario y clave.
No subirlo al repositorio ni compartirlo en capturas.
