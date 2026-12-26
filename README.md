<h1 align="center">
	<img src="fastlane/metadata/android/en-US/images/icon.png" width="25%" /> <br>
	YTDLnis
</h1>

<div align="center">
	English
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-sq.md">Shqip</a>
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-az.md">Azərbaycanca</a>
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-tr.md">Türkçe</a>
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-id.md">Indonesia</a>
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-pt.md">Português</a>
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-es.md">Español</a>
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-ja.md">Japanese</a>
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-zh_CN.md">简体中文</a>
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-ro.md">Română</a>
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-ar.md">العربية</a>
	&nbsp;&nbsp;| &nbsp;&nbsp;
	<a href="https://github.com/deniscerri/ytdlnis/blob/main/docs/README-ru.md">Русский</a>
</div>

<h3 align="center">
	YTDLnis is a free and open source video/audio downloader using yt-dlp for Android 7.0 and above.
</h3>
<h4 align="center">
	Created by Denis Çerri
</h4>

<div align="center">

[![GitHub Releases](https://custom-icon-badges.herokuapp.com/badge/Download-blue?style=for-the-badge&logo=download&logoColor=white)](https://github.com/deniscerri/ytdlnis/releases/latest)
[![F-Droid](https://custom-icon-badges.herokuapp.com/badge/FDroid-violet?style=for-the-badge&logo=download&logoColor=white)](https://f-droid.org/en/packages/com.deniscerri.ytdl)
[![IzzyOnDroid repository](https://custom-icon-badges.herokuapp.com/badge/IzzyOnDroid%20Repo-red?style=for-the-badge&logo=download&logoColor=white)](https://apt.izzysoft.de/packages/com.deniscerri.ytdl)
[![Uptodown](https://custom-icon-badges.herokuapp.com/badge/UpToDown-green?style=for-the-badge&logo=download&logoColor=white)](https://ytdlnis.en.uptodown.com/android/download)

![CI](https://github.com/deniscerri/ytdlnis/actions/workflows/android.yml/badge.svg?branch=main&event=pull)
[![Preview release](https://img.shields.io/github/release/deniscerri/ytdlnis.svg?maxAge=3600&include_prereleases&label=preview)](https://github.com/deniscerri/ytdlnis/releases) 
[![Downloads](https://img.shields.io/github/downloads/deniscerri/ytdlnis/total?style=flat-square)](https://github.com/deniscerri/ytdlnis/releases) 
[![Translation status](https://hosted.weblate.org/widgets/ytdlnis/-/svg-badge.svg)](https://hosted.weblate.org/engage/ytdlnis/?utm_source=widget) 
[![community](https://img.shields.io/badge/Discord-YTDLnis-blueviolet?style=flat-square&logo=discord)](https://discord.gg/WW3KYWxAPm) 
[![community](https://img.shields.io/badge/Telegram-YTDLnis-blue?style=flat-square&logo=telegram)](https://t.me/ytdlnis)
[![community](https://img.shields.io/badge/Telegram-Updates-red?style=flat-square&logo=telegram)](https://t.me/ytdlnis_updates)
[![website](https://img.shields.io/badge/Website-orange?style=flat-square&logo=youtube)](https://ytdlnis.org)
![GitHub Sponsor](https://img.shields.io/github/sponsors/deniscerri?label=Sponsor&logo=GitHub)

### Only the links above are the only trusted sources of YTDLnis. Everything else is not related to me.

</div>

## 💡 Features

### ⬇️ Downloading
- Download audio, video or run custom yt-dlp commands on [1000+ websites](https://github.com/yt-dlp/yt-dlp/blob/master/supportedsites.md)
- Share a link to the app and download straight from the bottom card, no need to open the app
- Quick download mode to start instantly without waiting for data to load, plus an optional share menu entry that downloads right away
- Playlists and bulk downloads: edit every item separately or bulk edit type, format, path and filename template for all of them, sort by author, duration, title or date
- Feed a `.txt` file of links, playlists or search queries and the app processes them all
- Queue, schedule by date and time, and run multiple downloads at the same time, then search through what's queued
- Pause / resume, re-download failed or cancelled items with swipe gestures
- Observe sources: watch playlists and channels and automatically download new uploads, with optional sync
- Duplicate checking, failed data fetches are saved so you can retry them later
- Uploads to cloud providers (e.g. Nextcloud) when your download path is an external storage provider
- Android 16 live notifications for every running download
- Recently used download folders are remembered for quick access

### ✂️ Editing your files
- Cut videos by timestamps or chapters with unlimited cuts, and optionally merge the cuts into one file
- Crop videos right from the download card
- Split items into separate files by chapters
- Remove or mark SponsorBlock segments as chapters
- Embed subtitles, metadata, chapters and thumbnails
- Full metadata editor for audio and video: title, artist, album, album artist, track, disc, genre, composer and more, with autofill or the option to leave any tag out
- Replace clickbait YouTube titles with community titles from [DeArrow](https://dearrow.ajay.app)
- Burn subtitles into the video
- Search lyrics from lrc.red, YouTube Music, KuGou, LRCLIB, Musixmatch and NetEase as plain, line-by-line or word-by-word synced, preview and adjust their timing, then embed them or save them as `.lrc`
- Compatible mode to re-encode into widely supported formats
- Filename templates with live preview, or simple subfolders by playlist, website or download type

### 🧑‍💻 For power users
- Full terminal with bash, where yt-dlp, Python, pip, FFmpeg and the other bundled tools are ready to use
- Command templates with syntax highlighting that you can back up and share. `--exec` commands can call the bundled tools (ffmpeg, python...) by name
- Cookies support: log in through the built-in browser and download private or premium content
- Generate YouTube PO tokens automatically with the built-in BGUtils or NewPipe WebView providers
- Choose NewPipe or yt-dlp as the data fetching extractor
- Python with curl-cffi bundled, plus JS runtimes (QuickJS, Deno, NodeJS) for website challenges
- Custom yt-dlp sources and automatic yt-dlp updates
- Stable, beta and nightly app update channels, with optional background checks for app, package and yt-dlp updates
- Install app and package updates with the system installer, Shizuku or an installer app of your choice
- Intents for automation with apps like Tasker

### 🎨 App
- Material 3 Expressive design with Material You theming and a customizable bottom navigation
- Incognito mode so no history or logs are saved
- Download logs, search history and a detailed download history with different card layouts
- Drag to select multiple items in lists
- Open results in an external video player
- Backup and restore almost everything, right from the welcome screen too, where you can also pick the app language
- Files manager to clear caches and leftovers

## 🧩 Plugin Support

YTDLnis orchestrates plugins so users can freely upgrade and downgrade components such as:
- Python
- JS Runtimes (NodeJS, Deno)
- FFmpeg
- Aria2c

By default the app uses the newer of the bundled and downloaded version of each package.
You can install ytdlnis packages from this repository [ytdlnis-packages](https://github.com/deniscerri/ytdlnis-packages/) or through the updating section in the application.
<br>For more information refer to the repo's README.

## 📲 Screenshots

<div>
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/01.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/02.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/03.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/04.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/05.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/06.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/07.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/08.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/09.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/10.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/11.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/12.png" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/13.png" width="90%" />
</div>

## 💬 Contact

Join our [Discord](https://discord.gg/WW3KYWxAPm) or [Telegram channel](https://t.me/ytdlnis) for announcements, discussion and releases.

## 😇 Contributing

Please read the [contributing](CONTRIBUTING.MD) section if you would like to contribute.

## 📝 Help translate on Weblate
<a href="https://hosted.weblate.org/engage/ytdlnis/">
<img src="https://hosted.weblate.org/widgets/ytdlnis/-/strings/open-graph.png" alt="Translation status" />
</a>


<a href="https://hosted.weblate.org/engage/ytdlnis/">
<img src="https://hosted.weblate.org/widgets/ytdlnis/-/multi-auto.svg" alt="Translation status" />
</a>

## 🔑 Connect with third-party apps using the package name

The app's package name is "com.deniscerri.ytdl".

## 🔍 Verify application signature

The app should contain the signature below. The github workflow action uses it, and the releases are based on it to make it a reproducible build.
If the signature is different, your third party distributor has modified the application. Please use the app with the original signature.
```
Signer #1 certificate DN: CN=Denis Cerri, OU=Personal, O=Personal, L=Albania, ST=Albania, C=AL
Signer #1 certificate SHA-256 digest: 263645cb5272eb290759fe1f59149ae24df6ce171e9f6666eead981d3fc64c95
Signer #1 certificate SHA-1 digest: 2fec9c2fcef68d29a60857e185c795fec5f56fb6
Signer #1 certificate MD5 digest: 429d0c6315d2f99650f66cc44cf5a794
```


## 🤖 Connect with third-party apps using intents

You can use intents to push commands to the app to run downloads without user interaction.
Accepted variables:

<b>TYPE</b> -> it can be: audio,video,command <br/>
<b>BACKGROUND</b> -> it can be: true,false. If its true the app won't show the download card no matter what and run the download in the background <br/>

### An example of downloading an audio item in the background with Tasker
1. Create Send Intent task
2. Action: android.intent.action.SEND
3. Cat: Default
4. Mime Type: text/*
5. Extra: android.intent.extra.TEXT:url (instead of "url" write the URL of the video you want to download)
6. Extra: TYPE:audio
7. Extra: BACKGROUND:true

## 📄 License

[GNU GPL v3.0](https://github.com/deniscerri/ytdlnis/blob/main/LICENSE)

Except for the source code licensed under the GPLv3 license, all other parties are prohibited from using the "YTDLnis" name as a downloader app, and the same is true for its derivatives. Derivatives include but are not limited to forks and unofficial builds.

## 😁 Donate


[<img src="https://raw.githubusercontent.com/WSTxda/WSTxda/main/images/BMC.svg"
alt='Donate with BMC'
height="80">](https://www.buymeacoffee.com/deniscerri)

## 🙏 Thanks

- [decipher3114](https://github.com/decipher3114) for the app's icon
- [dvd](https://github.com/yausername/dvd) for being an example youtubedl-android implementation
- [seal](https://github.com/JunkFood02/Seal) for certain design elements and features I wanted to have in this app when I started developing it
- [youtubedl-android](https://github.com/yausername/youtubedl-android) for porting yt-dlp to Android
- [yt-dlp](https://github.com/yt-dlp/yt-dlp) and its contributors for making this tool possible. Without it this app wouldn't exist


and to a lot of other people, such as contributors.

## Telegram compatible con wdFotos (1.9.2.2)

Pestaña Telegram a la derecha de Cola con galería/tarjetas, filtro
Todo/Imágenes/Vídeos/Audio, búsqueda por nombre original y etiquetas o
texto locales por archivo (nunca en el pie de Telegram). Desde
Descargas, la hoja de cada archivo añade Play y «Subir a Telegram»
entre Quitar y Volver a descargar. La subida es como en wdFotos:
cuenta propia con TDLib (bot de respaldo), selector de destino,
nombres opacos `.bin` sin texto, preview primero e índice local con
previews. En Más → Ajustes de Telegram están la cuenta, el destino,
el bot, el cifrado y exportar/importar la copia `.wdfotos` totalmente
compatible: al importar una copia de wdFotos solo se rellena lo de
Telegram, sin tocar los ajustes de ytdltel.

### Streaming cifrado WDF2 (1.9.2.2)

Las subidas nuevas de vídeo y audio a Telegram van cifradas en WDF2,
el formato común con wdFotos pensado para streaming: cabecera de 44
bytes (`WDF2` + sal + prefijo de nonce + tamaño de bloque 1048576 +
tamaño en claro + 4 bytes de reserva a cero), clave PBKDF2-HMAC-SHA256 de 120.000 iteraciones y
bloques independientes de 1 MB con AES-256-GCM (nonce y AAD por
bloque, tag de 16 bytes). Imágenes y previews siguen en WDF1, la
lectura de los WDF1 antiguos queda intacta (descarga completa) y la
copia `.wdfotos` sigue siendo WDF1. El índice marca
`format`/`streaming` en claves extra que wdFotos ignora al importar,
y el formato también se detecta por la cabecera al abrir o al
reconstruir el índice, así que las entradas que vengan de wdFotos se
reconocen igual.

En la pestaña Telegram, un vídeo o audio WDF2 se reproduce sin
descargarlo entero: Media3 lee de un DataSource propio que pide a
TDLib solo los rangos cifrados necesarios (`downloadFile` con
offset/limit), descifra los bloques de 1 MB bajo demanda con una
caché pequeña y permite buscar (seek). Descargar completo, compartir,
borrar, etiquetas y búsqueda funcionan igual que antes también con
WDF2 (pulsación larga sobre la tarjeta).

Límites honestos: TDLib mantiene una sola ventana contigua de
descarga por archivo, así que buscar lejos reapunta la ventana a ese
punto y puede tardar un poco en rellenarse (la caché de bloques ya
descifrados ayuda al volver); el streaming necesita la sesión de
cuenta TDLib iniciada y la contraseña de cifrado, y un contenedor con
el índice al final (moov) pide primero el bloque del final y luego
vuelve al principio. Si algo falla, el reproductor ofrece descargar
el archivo completo como hasta ahora.
Autor: Ángel.

### 1.9.2.3

- Nombre visible «ytdltel», icono azul e identificador propio para instalarse junto a YTDLnis sin sustituirla.
- La pestaña Telegram sustituye a Terminal en la navegación principal, a la derecha de Cola; Terminal sigue accesible desde Más.

### 1.9.2.4

- Streaming de vídeo y audio de Telegram también sin cifrar: si la
  subida va en claro, la pestaña Telegram lo reproduce pidiendo a
  TDLib rangos de 1 MiB, con seek y sin descargar el archivo entero,
  igual que el WDF2 cifrado troceado en bloques de 1 MiB. Antes, sin
  cifrar, al abrirlo se descargaba completo.
- Detección de vídeo/audio por extensión ampliada (ts, m2ts, mts,
  mpg, mpeg, wmv, flv, ogv, f4v, vob, asf, rm, rmvb, divx, 3g2 y
  audio oga, mka, wma, aif, aiff, amr, awb) y, si la extensión no
  dice nada, manda el tipo de descarga: esos vídeos ya no caen en
  WDF1 entero al subir cifrados, van troceados en WDF2.
- La cabecera del archivo manda al reproducir (WDF2, claro o WDF1
  antiguo) aunque el índice dijera otra cosa, y el índice se corrige.
  Los vídeos antiguos en WDF1 siguen descargándose completos; para
  verlos en streaming hay que volver a subirlos.
- Nombre de la APK generada según la versión (ytdltel-1.9.2.4-…).

Autor: Ángel.

### 1.9.2.5

- **Troceo real al subir a Telegram**: nuevo ajuste en Ajustes de
  Telegram, «Tamaño de troceo (MB)», por defecto **1** ya preescrito.
  Si el archivo supera ese tamaño se parte y cada trozo se sube como
  mensaje/archivo separado en el destino: con 1 MB un archivo de
  12 MB se ve en el canal como 12 trozos (el último puede ser
  menor), no como el archivo completo. Si pones 10 serán trozos de
  10 MB, si pones 100, de 100 MB (mínimo 1, máximo 1900). Si el
  archivo no supera el tamaño, se sube en un solo archivo como
  hasta ahora.
- Cifrado: cada trozo con nombre opaco `.bin` y sin texto (vídeo y
  audio en WDF2, el resto en WDF1). En claro: `nombre.mp4.part001`,
  `.part002`… para que en el canal se vea el troceo. La preview va
  primero como siempre y el índice local guarda la lista de trozos
  en orden (mensaje, tamaño, formato); el JSON de metadatos nunca se
  sube a Telegram. Si un trozo falla a mitad, se borran los ya
  subidos y no queda entrada en el índice.
- Reproducción en la pestaña Telegram como un solo archivo, pidiendo
  a cada trozo solo el rango que toca, con seek adelante y atrás
  cruzando trozos, cifrado y sin cifrar, sin descargar el total.
  Descargar completo reconstruye el original uniendo los trozos en
  orden y descifrando; borrar la entrada borra también sus trozos.
- Compatibilidad: los archivos ya subidos en un solo mensaje
  (WDF2, claro o WDF1 antiguo) se siguen leyendo igual.

Autor: Ángel.

### 1.9.2.6

- **wdcat.bin, el catálogo cifrado en el propio destino de
  Telegram**: cada vez que se sube un archivo (vídeo, audio, imagen
  u otro), además de los trozos y la preview, se actualiza en el
  timeline un archivo llamado exactamente `wdcat.bin`. Dentro, cifrado
  con la misma contraseña y sistema que los archivos, va una ficha
  por archivo con su título, artista y duración si constan, tamaño,
  fecha, si va cifrado, tamaño de troceo usado, la lista ordenada de
  mensajes donde están sus trozos, el mensaje de preview y **dos
  portadas embebidas**: una imagen pequeña (WebP ~320 px, para la
  galería) y una imagen normal (WebP ~720 px, para el detalle),
  sacadas del fotograma o la portada embebida del vídeo, de la
  carátula del audio o de la propia imagen. Si no se puede sacar
  imagen, la ficha va sin portada y la subida no se rompe.
- **Al abrir la pestaña Telegram, lo primero es cargar wdcat.bin**:
  la aplicación lo localiza en el timeline, lo descarga, lo descifra
  y pinta portadas y títulos desde él, aunque el índice local esté
  vacío (instalación nueva u otra aplicación, como la futura
  videotel de solo consumir contenido; ytdltel sigue siendo la que
  descarga con yt-dlp y sube). Cada ficha apunta a los mensajes de
  sus trozos en el timeline, así que al tocar un videoclip se
  reproduce en streaming desde esos trozos sin descargar el total.
- Queda **una sola versión vigente** de wdcat.bin: al actualizar se
  sube la nueva y se borra la anterior; si quedaran varias, manda la
  de mayor revisión interna. Borrar una entrada quita también su
  ficha del catálogo (si no se puede en ese momento, queda como
  borrado pendiente y se reintenta en la siguiente sincronización),
  y cambiar etiquetas o texto actualiza su ficha conservando las
  portadas. Si actualizar wdcat.bin falla tras una subida, el
  archivo subido no se pierde: se avisa en pantalla y se reintenta
  al conectar o en la siguiente subida.
- **Multiselección para borrar**: en la pestaña Telegram, botón
  «Seleccionar», tocar varias fichas (vídeos, audios o archivos) con
  contador, «Borrar seleccionados» con confirmación o «Cancelar».
  Por cada seleccionado se borran en Telegram todos sus trozos, su
  imagen preview y el mensaje original, y su ficha completa de
  wdcat (ruta a los trozos y portadas embebidas incluidas);
  wdcat.bin se actualiza y resube una sola vez al terminar el lote.
  Al final se informa de cuántos se borraron; si alguno falla, ese
  queda en el índice y en wdcat y los demás sí se borran, sin fichas
  ni trozos huérfanos conocidos.
- Es la única excepción a «el JSON de metadatos nunca se sube a
  Telegram»: solo viaja este catálogo, cifrado entero; en el canal
  se ve un `wdcat.bin` más, sin títulos ni imágenes legibles.
  Límites honestos: con muchas fichas el catálogo crece (cada
  portada pequeña ocupa unos 10-20 KB y la normal más), y si dos
  aplicaciones suben a la vez al mismo destino, la última versión
  del catálogo puede pisar la ficha de la otra hasta la siguiente
  sincronización; los trozos no se pierden. Con solo bot (sin sesión
  de cliente) el catálogo se construye desde el índice local y no
  se pueden retirar versiones anteriores del timeline.

#### Especificación wdcat (formato neutro, versión 1)

Para que videotel u otra aplicación lo implemente igual:

- Nombre visible en el destino: `wdcat.bin`.
- Contenedor: cabecera de reconocimiento en claro `WDCAT` (5 bytes)
  + 1 byte de versión de formato (`1`) + 2 bytes de reserva a cero,
  seguida del catálogo JSON cifrado en **WDF1** (cabecera `WDF1` +
  sal 16 + nonce 12 + AES-256-GCM con tag de 16, AAD fija
  `wdFotos-telegram-v1`, clave PBKDF2-HMAC-SHA256 con 120.000
  iteraciones y 32 bytes, desde la misma contraseña de cifrado).
- JSON descifrado: `{format:"wdcat", version:1, revision:N,
  updatedAt:"ISO-8601 UTC", entries:[ficha…]}`. `revision` sube en
  cada cambio; entre varias copias manda la mayor revisión y, a
  igual revisión, el `updatedAt` más reciente.
- Ficha: `id` estable, `title`, `artist`, `type`
  (`video`/`audio`/`image`/`other`), `durationSec`, `size` (bytes en
  claro), `uploadedAt`, `encrypted`, `chunkMb`, `mimeType`, `chatId`,
  `viaClient`, `format` (`PARTS`/`WDF2`/`WDF1`/null), `streaming`,
  `originalMessageId`, `previewMessageId`, `tags`, `userText`,
  `parts` (lista ordenada de trozos: `messageId`, `fileId`,
  `fileUniqueId`, `remoteName`, `size`, `remoteSize`, `format`) y
  portadas en base64 `coverSmall` (WebP ~320 px) y `coverNormal`
  (WebP ~720 px), o null si no hay imagen.
- Al conectar, la aplicación busca `wdcat.bin` en el historial del
  destino, lo descifra, pinta la galería desde las fichas y, al
  tocar una, reproduce desde los mensajes de `parts` en orden
  (streaming por rangos, descifrando cada trozo según su formato).

### 1.9.2.8

- **Botones ovalados en la sección Telegram**: barra inferior
  (Subir, Seleccionar, Vista, Sincronizar), herramientas,
  multiselección y botones de Ajustes de Telegram con forma de
  píldora, buen contraste y el mismo comportamiento.
- **Varios canales de destino guardados**: en Más → Ajustes de
  Telegram → «Canales de destino» se añaden canales uno a uno
  (primero, segundo, tercero… los que se deseen) desde la lista
  de chats y quedan guardados en los ajustes. El primero es el
  canal por defecto; tocando un canal guardado se puede usar
  ahora, hacerlo primero o quitarlo de la lista (sin borrar nada
  en Telegram). En la pestaña Telegram, el botón «Canal: …»
  cambia entre los guardados al instante, y las subidas —desde
  «Subir» y desde Descargas— van al canal activo. Cada canal es
  independiente: su galería, su `wdcat.bin`, su sincronizar en
  abierto, grupos, listas y borrado actúan sobre el canal
  activo, sin mezclar fichas entre canales. El destino único
  anterior pasa a ser el primer canal, conservando índice y
  wdcat. La copia WebDAV del primer canal sigue siendo
  `wdcat.bin`; la de los demás, `wdcat-<chatId>.bin`.
- **Captura de preview en el segundo configurado**: si un vídeo
  no tiene imagen oficial de previsualización ni portada
  embebida, se toma una captura en el segundo predefinido en
  Ajustes de Telegram → «Previsualización de vídeo» (por defecto
  **30 segundos**, ya escrito y persistente) y eso será su
  preview. Si el vídeo dura menos, la captura se hace en un
  punto válido cercano al final/mitad. Aplica a «Descargar
  previsualización», «Completar portadas» y a la portada al
  subir.

### 1.9.2.7

- **Tres modos de vista en la pestaña Telegram**, con selector
  «Vista: …» y elección guardada: **Lista** (filas, lo que antes se
  llamaba «Galería»), **Galería** (rejilla de tres, lo que antes se
  llamaba «Tarjetas») y **Tarjeta** (nuevo: una ficha por fila con
  la previsualización ocupando todo el ancho de la pantalla en
  16:9, como las viñetas de YouTube en el móvil, con el título
  debajo y duración/tipo si constan). Tarjeta usa la portada
  normal de wdcat (~720 px, guardada también en local al subir o
  al sincronizar el catálogo) y, si no está, la pequeña/preview.
  La preferencia anterior se migra: quien tenía «Galería» sigue
  viendo lo mismo en Lista y quien tenía «Tarjetas», en Galería.
  Multiselección, filtros, búsqueda, streaming, wdcat y borrado
  funcionan igual en los tres modos.
- **Botón «Subir» en la pestaña Telegram**, junto a «Seleccionar»:
  abre el selector de archivos del sistema para elegir cualquier
  tipo de archivo (vídeo, imagen, audio o lo que sea, varios a la
  vez si el selector lo permite) y lo sube con el mismo flujo que
  «Subir a Telegram» desde Descargas: destino y cifrado
  configurados, troceo según el ajuste, preview, ficha en el
  índice y en wdcat con sus portadas, con progreso y errores
  visibles. Si Telegram no está configurado, avisa y ofrece ir a
  Más → Ajustes de Telegram. El flujo desde Descargas se mantiene.
- **Buscador solo arriba y barra inferior**: la parte superior de
  la pestaña Telegram es solo el buscador a todo el ancho; «Subir»,
  «Seleccionar», el selector de vista y «Sincronizar» van en la
  barra inferior, y en multiselección también el contador, «A
  lista», «Borrar seleccionados» y «Cancelar», sin tapar contenido.
- **Pulsación larga completa**: Reproducir, **Descargar** (ya
  existía como descarga completa: reconstruye el original uniendo
  trozos y descifrando), Compartir, **Cambiar título** (visible en
  galería y wdcat, sin tocar el archivo en Telegram),
  **Descargar previsualización** (del mensaje preview o de la
  miniatura de Telegram, sin bajar el archivo entero si se puede;
  guarda portada pequeña+normal en índice y wdcat), ★ Favorito,
  Añadir a lista, **Descargar grupo** si pertenece a un grupo,
  Etiquetas y texto y Eliminar.
- **Continuar viendo**: la posición de cada vídeo/audio se guarda
  en el índice y en su ficha wdcat al pausar, cerrar y cada 30 s
  si cambió (sin resubir el catálogo cada pocos segundos); al
  abrir retoma ahí, la ficha muestra barra de progreso y al
  terminar la posición se limpia.
- **Listas de reproducción en wdcat**: crear, renombrar y borrar
  listas, añadir/quitar fichas desde pulsación larga y
  multiselección, ver una lista filtrada en su orden y
  reproducirla en orden con siguiente automático. «★ Favoritos»
  es la lista especial del favorito de cada ficha.
- **Ordenar y filtrar**: por fecha, título, duración o tamaño,
  ascendente o descendente, filtro de favoritos y estrella en la
  ficha, todo persistente (favorito en wdcat).
- **Completar portadas**: botón que trae de golpe las
  previsualizaciones de todas las fichas sin imagen, con progreso
  y resumen de éxitos/fallos, actualizando wdcat una vez al final.
- **Copia wdcat en WebDAV**: si en Más → Ajustes de Telegram se
  configura URL/usuario/contraseña WebDAV, cada actualización
  guarda también el wdcat.bin cifrado allí, y hay botón para
  restaurar desde esa copia si en Telegram no aparece wdcat. Sin
  configurar, no molesta.
- **Aviso de duplicados al subir**: antes de trocear, si ya hay
  en el catálogo un archivo con el mismo nombre y tamaño, avisa y
  deja subir igualmente o cancelar (vale para «Subir» y para
  Descargas).
- **Sincronizar en abierto**: botón «Sincronizar» que recorre el
  destino y cataloga en wdcat los archivos **sin cifrar** que ya
  estén y no estén catalogados (título del nombre o del texto,
  tipo, tamaño, duración y portada de su miniatura), sin duplicar
  por mensaje y sin tocar cifrados .bin, trozos ni wdcat.bin,
  resubiendo el catálogo una vez con resumen. Con la opción
  **«La primera imagen es la portada»**, una imagen agrupa todo lo
  que viene a continuación hasta la siguiente imagen-portada:
  película o capítulos de una serie, canciones de un disco,
  PDFs/ebooks de un libro o cualquier documento; comparten esa
  portada en Lista/Galería/Tarjeta y quedan agrupados en wdcat
  sin perder su ficha individual. Desactivada, cada archivo entra
  suelto con su propia imagen.
- **Descargar grupo**: crea un directorio con el nombre del grupo
  en Descargas y dentro deja la imagen de portada y todos los
  archivos del grupo reconstruidos/descifrados, con progreso y
  resumen. La descarga individual sigue como estaba.
- Especificación wdcat ampliada (compatible, campos extra): la
  ficha lleva además `favorite`, `positionSec`, `playlists` (ids),
  `groupId` y `groupTitle`; el catálogo lleva
  `playlists:[{id,name,entryIds}]` en orden de reproducción.
  «Favoritos» es el campo `favorite`, sin lista propia.

Autor: Ángel.
