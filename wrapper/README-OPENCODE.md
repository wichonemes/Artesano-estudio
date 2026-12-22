# Artesano Estudio — proyecto Android (para OpenCode)

App: **Artesano Estudio** · paquete `com.artesanodigital.estudio` · version 1.26 (versionCode 126)

## Que es
Envoltorio WebView nativo y MINIMO: la app completa (el HTML 1.26 del
Previsualizador, ya renombrado a «Artesano Estudio» en su <title>) vive en
`app/src/main/assets/www/index.html` y corre 100% offline desde el telefono.
Sin descargas al abrir = sin velo eterno.

## Ya hecho (no rehacer)
- Nombre de la app: «Artesano Estudio» (strings.xml / AndroidManifest).
- Icono: isotipo oficial de Artesano Digital (mosaico verde/rosa) sobre fondo
  carbon #10181C — mipmap en todas las densidades, redondo y adaptive icon.
- MainActivity con JavaScript + DOM storage activados y **selector de
  archivos funcionando** (sin esto, «Subir archivo» de la app no abre nada).
- **Descargas funcionando**: puente `ArtesanoBridge.save()` que intercepta
  los clics `a[download]` con blob:/data: (PDF de cotizacion, foto PNG,
  SVG/DXF, comanda JSON, video de Cine) y los guarda en **Descargas** con
  aviso en pantalla. Sin esto, en WebView esos clics no guardan nada.
- Orientacion vertical, sin barra de titulo.

## Para compilar
1. Abrir esta carpeta en Android Studio (o pasarla a OpenCode con Android SDK).
2. Si falta el wrapper: `gradle wrapper --gradle-version 8.7` (o Android Studio lo crea solo).
3. Build > Build APK(s) — o `./gradlew assembleDebug`.
4. Instalar el APK en el telefono de Wicho.

## Al actualizar la app (flujo acordado)
Muse edita la fuente web y exporta el HTML nuevo -> reemplazar SOLO
`app/src/main/assets/www/index.html` -> subir versionCode/versionName ->
recompilar. Nada mas se toca.

## Nota honesta
El puente de descargas ya va metido (ver arriba); aun asi, al instalar,
probar «Generar PDF» una vez: debe salir el aviso «Guardado en Descargas»
y el PDF debe estar en la carpeta Descargas del telefono. Eso solo se
confirma ya instalada, en el telefono de Wicho.
