# 📖 Manual de Usuario — SylverOptimizer (Windows & Android)

> 🌐 **Idioma / Language:** **🇪🇸 Español** | [🇺🇸 English](./USER_MANUAL.en.md)

Bienvenido al manual oficial de usuario de **SylverOptimizer**, una suite nativa de monitoreo de hardware en tiempo real, liberación de memoria RAM y limpieza de archivos temporales para **Windows 10 / 11 (x64)** y **Android 8.0+**.

---

## 📑 Índice de Contenidos

1. [Introducción y Seguridad del Sistema](#1-introducción-y-seguridad-del-sistema)
2. [Instalación y Modos de Ejecución (Windows y Android)](#2-instalación-y-modos-de-ejecución-windows-y-android)
3. [Barra Superior y Navegación Global](#3-barra-superior-y-navegación-global)
4. [Banner de Estado del Sistema y Optimización 1-Clic](#4-banner-de-estado-del-sistema-y-optimización-1-clic)
5. [Módulo de Memoria RAM Física y Caché](#5-módulo-de-memoria-ram-física-y-caché)
6. [Módulo de Procesador (CPU / SoC) y Caché](#6-módulo-de-procesador-cpu--soc-y-caché)
7. [Panel de Procesos (Windows) y Apps Usadas Recientemente (Android)](#7-panel-de-procesos-windows-y-apps-usadas-recientemente-android)
8. [Registro de Optimización y Eventos (Log)](#8-registro-de-optimización-y-eventos-log)
9. [Sección de Configuración y Temas de Color](#9-sección-de-configuración-y-temas-de-color)
10. [Preguntas Frecuentes y Consejos de Uso (FAQ)](#10-preguntas-frecuentes-y-consejos-de-uso-faq)

---

## 1. Introducción y Seguridad del Sistema

**SylverOptimizer** muestra en todo momento el consumo de memoria y procesador de tu PC o dispositivo móvil, permite liberar memoria de otros procesos donde el sistema lo permite y limpia archivos temporales antiguos.

### Antes de empezar: qué esperar
Windows y Android ya administran la memoria por su cuenta. La memoria "en caché" o "en espera" cuenta como disponible y se reutiliza en cuanto una app la necesita, así que liberarla rara vez hace más rápido el equipo. SylverOptimizer muestra **mediciones reales**: si una acción no libera memoria medible, lo dice; si algo no se puede medir, muestra `N/D`.

### ¿Cómo funciona sin poner en riesgo tu dispositivo?
SylverOptimizer usa solo las APIs oficiales de cada sistema operativo:

- **🖥️ En Windows (`Win32` y `NT Native API`):**
  - **`EmptyWorkingSet` (`psapi.dll`)**: pide a Windows recortar las páginas de memoria de un proceso. No cierra aplicaciones ni borra datos; las páginas vuelven a cargarse cuando el programa las necesita. Como Administrador, la app usa una sola llamada al kernel que recorta todos los procesos.
  - **`NtSetSystemInformation` (`ntdll.dll`)**: vacía la *Standby List* y la *Modified Page List*. Solo con permisos de Administrador y solo si lo pides.
  - **Limpieza segura de temporales**: solo borra archivos con más de 7 días, respeta los archivos en uso y de solo lectura, no entra en junctions ni symlinks y no toca `C:\Windows\Prefetch`.

- **📱 En Android (`ActivityManager`, `UsageStatsManager` y `/proc`):**
  - **`ActivityManager.killBackgroundProcesses`**: en Android 13 o anterior, pide al sistema que cierre procesos en segundo plano. Desde Android 14 el sistema no permite que una app cierre procesos de otras, así que esas funciones no aparecen.
  - **Telemetría sin root (`/proc/meminfo` y `sysfs`)**: lee la memoria (*Cached*, *Buffers*, *Swap / ZRAM*) y las frecuencias de los núcleos del procesador.

---

## 2. Instalación y Modos de Ejecución (Windows y Android)

### 🖥️ En Windows 10 / 11 (x64)
1. **Mediante el instalador**: descarga `SylverOptimizer_Setup.exe` (la última versión) desde *GitHub Releases* para instalar la aplicación con accesos directos en el Menú Inicio y el Escritorio.
2. **Modo portable (sin instalación)**: tras ejecutar `windows/Crear_Instalador.bat`, el ejecutable autocontenido queda en `windows/publish/SylverOptimizer.exe` (incluye el entorno de `.NET 10`).
3. **Acceso rápido de desarrollo**: haz doble clic sobre `windows/Ejecutar_SylverOptimizer.bat`.

La app se abre una sola vez por sesión: si la ejecutas de nuevo, trae al frente la ventana que ya está abierta.

| Función en Windows | Usuario Estándar | Administrador (`🛡️`) |
| :--- | :---: | :---: |
| Monitoreo en tiempo real de RAM, CPU, procesos, hilos y *handles* | ✅ Sí | ✅ Sí |
| Liberación de RAM (`Working Sets`) de los procesos del usuario | ✅ Sí | ✅ Sí (todos los procesos, vía kernel) |
| Limpieza de `%TEMP%` y caché de miniaturas (archivos con más de 7 días) | ✅ Sí | ✅ Sí |
| Vaciado de caché DNS (`ipconfig /flushdns`) | ✅ Sí | ✅ Sí |
| Limpieza de `C:\Windows\Temp` (archivos con más de 7 días) | ❌ Sin acceso | ✅ Sí |
| Purga de la *Standby List* del kernel (no recomendada) | ❌ Requiere Admin | ✅ Sí |

### 📱 En Android 8.0 o superior
1. **Instalación directa (APK)**: descarga `SylverOptimizer_Android.apk` (la última versión) desde *GitHub Releases* en tu teléfono o tablet y ábrelo para instalarlo (acepta la instalación desde el navegador o el gestor de archivos si es la primera vez).
2. **Desde Android Studio**: abre la carpeta `android/` en Android Studio y pulsa **Run (`▶`)** sobre un dispositivo físico o emulador.

| Función en Android | Android 8 a 13 | Android 14 o superior |
| :--- | :---: | :---: |
| Monitoreo de RAM, Caché Kernel, Swap / ZRAM y temperatura de la batería | ✅ Sí | ✅ Sí |
| Frecuencia media de CPU (`N/D` si el dispositivo bloquea `sysfs`) | ✅ Sí | ✅ Sí |
| Liberar RAM, purgar apps en caché y Auto-RAM | ✅ Sí | ❌ No lo permite el sistema |
| Cerrar una app concreta | ✅ Botón `Liberar` | ✅ Botón `Ajustes` (forzar detención a mano) |
| Lista de apps usadas recientemente | ✅ Con *Acceso a Uso* | ✅ Con *Acceso a Uso* |
| Limpieza de la caché de SylverOptimizer y acceso al gestor de almacenamiento | ✅ Sí | ✅ Sí |

> **💡 Consejo:** para ver la lista de apps usadas recientemente, toca el botón **`🛡️ Acceso a Uso`** arriba a la derecha y autoriza a **SylverOptimizer** en la pantalla del sistema que se abre.

---

## 3. Barra Superior y Navegación Global

En la parte superior de la pantalla encontrarás los controles globales:

1. **Título de la aplicación**: icono con degradado `⚡` y el nombre **SylverOptimizer**.
2. **Selector de vista (`📊 Panel Principal` | `⚙️ Configuración`)**: alterna entre la pantalla de monitoreo y el panel de personalización.
3. **Interruptor rápido `Auto-liberar RAM (>85%)` (Windows) / `Auto-RAM (>85%)` (Android 13 o anterior)**: activa o desactiva la liberación automática de RAM al superar el umbral. En Android 14 o superior no aparece.
4. **Botón de privilegios / permisos**:
   - **En Windows:** **`🛡️ Elevar a Administrador`** reinicia la app con permisos de Administrador (con confirmación de UAC) para habilitar la limpieza de `C:\Windows\Temp` y la purga de la *Standby List*. Con permisos activos muestra **`⚡ Modo Administrador Activo`**.
   - **En Android:** **`🛡️ Acceso a Uso`** abre los ajustes del permiso `PACKAGE_USAGE_STATS`, necesario para la lista de apps usadas recientemente. Con el permiso concedido muestra **`⚡ Uso Activo`**.

---

## 4. Banner de Estado del Sistema y Optimización 1-Clic

### Indicador de Estado del Sistema
Un punto de color y un título resumen el estado en cada lectura:
- **En Windows**, según la RAM y el uso de CPU:
  - 🟢 **Rendimiento Óptimo**: RAM menor al `68%` y CPU menor al `70%`.
  - 🟡 **Carga Moderada**: RAM entre `68%` y `84%`, o CPU entre `70%` y `89%`.
  - 🔴 **Carga Elevada**: RAM igual o superior al `85%`, o CPU igual o superior al `90%`.
- **En Android**, solo según la RAM (mismos umbrales: `68%` y `85%`), porque la frecuencia del procesador no indica la carga. El título muestra además la frecuencia media de CPU.

### Contadores de Sesión
- **`RAM LIBERADA (SESIÓN)`**: suma de la memoria disponible ganada, medida antes y después de cada acción, desde que abriste la aplicación. La caché en espera descartada no se suma, porque ya contaba como disponible.
- **`CACHÉ LIMPIADA (SESIÓN)`**: espacio en disco recuperado al borrar archivos temporales durante la sesión.

### Botón principal
- **En Windows — `🚀 OPTIMIZAR TODO (1-CLIC)`**: ejecuta en secuencia:
  1. **Liberación de RAM** (*Working Sets*).
  2. **Purga de la *Standby List*** solo si la app corre como Administrador **y** activaste esa opción en Configuración (viene desactivada).
  3. **Limpieza de temporales** con más de 7 días (`%TEMP%`, `C:\Windows\Temp` como Administrador, caché de miniaturas) y, si está activado, vaciado de la caché DNS.
  4. **Actualización** de medidores, lista de procesos y contadores.
- **En Android 13 o anterior — `🚀 OPTIMIZAR TODO (1-CLIC)`**: pide el cierre de procesos en segundo plano, purga las apps de usuario en caché (si está activado en Configuración) y limpia la caché de SylverOptimizer.
- **En Android 14 o superior — `📦 LIBERAR ESPACIO (ANDROID)`**: abre el gestor de almacenamiento de Android, que es lo que de verdad puede liberar espacio en el teléfono.

---

## 5. Módulo de Memoria RAM Física y Caché

### Elementos Visuales
- **Cabecera**: memoria física total instalada (por ejemplo, `16.0 GB Totales`).
- **Medidor circular de RAM**: porcentaje de memoria en uso y `GB usados / GB totales`. Cambia a ámbar o rojo con presión alta de memoria.
- **Historial RAM (60s)**: evolución del uso de memoria durante el último minuto.

### Cuadrícula de Detalles
1. **En Uso**: RAM ocupada por el sistema y las aplicaciones.
2. **Disponible**: RAM que puede asignarse de inmediato (incluye la caché en espera).
3. **Caché / Standby** *(Windows)* | **Caché Kernel** *(Android, `Cached + Buffers` de `/proc/meminfo`)*: memoria usada como caché de disco.
4. **Commit (Pag.)** *(Windows)* | **Swap / ZRAM** *(Android)*: memoria virtual comprometida en Windows o memoria comprimida de intercambio en Android.

### Botones de Acción
- **En Windows:**
  - **`🧹 Liberar RAM (Working Sets)`**: recorta los *Working Sets* y muestra cuánto subió la memoria disponible.
  - **`⚡ Purgar Caché RAM (Standby)`**: vacía la *Standby List* (requiere Administrador). No recomendado: obliga a las apps a releer sus datos del disco.
- **En Android 13 o anterior:** **`🧹 Liberar RAM (2º Plano)`** y **`⚡ Purgar Caché RAM`** piden a Android el cierre de procesos en segundo plano. Un aviso recuerda que cerrar apps suele gastar más CPU y batería.
- **En Android 14 o superior:** en lugar de los botones aparece un aviso que explica que el sistema no permite cerrar procesos de otras apps.

---

## 6. Módulo de Procesador (CPU / SoC) y Caché

### Elementos Visuales
- **Botón de información (`ⓘ`)**: muestra el modelo del procesador o SoC, los núcleos lógicos, la arquitectura (`x64` / `arm64-v8a`) y, en Android, la temperatura de la batería.
- **Medidor circular**:
  - **En Windows**: uso de CPU (%) calculado con `GetSystemTimes`.
  - **En Android**: frecuencia media de los núcleos como porcentaje de su máximo (*"de frec. máx."*). No es el uso de CPU: Android no deja que las apps lo lean. Muestra `N/D` si el dispositivo bloquea la lectura.
- **Historial (60s)**: uso de CPU en Windows o frecuencia media en Android.

### Cuadrícula de Detalles
- **En Windows**: **Procesos**, **Hilos (Threads)**, **Handles** y **Caché Temporal** (tamaño de los temporales con más de 7 días).
- **En Android**: **Núcleos**, **Temp. Batería (`°C`, o `N/D` si el sistema no la informa)** y **Caché App** (tamaño de la caché de SylverOptimizer).

### Botones de Limpieza
- **En Windows:**
  - **`🔍 Analizar Caché`**: calcula cuántos archivos temporales con más de 7 días hay y cuánto ocupan, **sin borrar nada**.
  - **`🗑️ Limpiar Caché Temporal (+ DNS)`**: borra esos archivos (los que están en uso o son de solo lectura se omiten) y, si está activado, vacía la caché DNS.
- **En Android:**
  - **`🔍 Analizar`** y **`🗑️ Limpiar caché de la app`**: miden y borran la caché de SylverOptimizer.
  - **`📦 Liberar espacio (Ajustes de Android)`** (Android 13 o anterior; en Android 14+ es el botón principal): abre el gestor de almacenamiento del sistema.

---

## 7. Panel de Procesos (Windows) y Apps Usadas Recientemente (Android)

### En Windows: procesos con mayor uso de RAM
- Lista los **12 procesos** con mayor *Working Set*: nombre, `PID` y RAM en `MB`.
- **Botón `Liberar`**: recorta solo ese proceso y muestra cuánto bajó su *Working Set* y cuánto subió la memoria disponible. Mientras trabaja, los demás botones quedan deshabilitados.
- **Botón `🔄 Actualizar`**: refresca la lista (además se actualiza sola cada 4 ciclos del monitor).

### En Android: apps usadas recientemente (12 h)
- Requiere el permiso **Acceso a Uso**. Sin él, la lista queda vacía y explica cómo concederlo.
- Muestra las apps que se pueden abrir y se usaron en las últimas 12 horas, con el tiempo desde su último uso (*"hace 5 min"*). Android no permite ver cuánta RAM usa cada app.
- **Botón por app**: **`Liberar`** en Android 13 o anterior (pide cerrar sus procesos en segundo plano) o **`Ajustes`** en Android 14 o superior (abre la app en los ajustes del sistema para forzar su detención).
- **Botón `🔄 Actualizar`**: refresca la lista (además se actualiza sola cada 30 segundos y al volver a la app).

---

## 8. Registro de Optimización y Eventos (Log)

Consola de eventos con marca de tiempo (`[HH:mm:ss]`):

- Registra el inicio de la aplicación, el estado de permisos, la memoria disponible ganada, los resultados de limpieza y las decisiones de la **Auto-Optimización** (por ejemplo, cuando la RAM sigue alta o la espera entre recortes aumenta).
- **En Windows**, los errores inesperados aparecen como `⚠️ Error inesperado` en el banner y en el registro, sin cerrar la app, y se guardan con su detalle en `%LocalAppData%\SylverOptimizer\errors.log`.
- **Botón `Limpiar Log`**: vacía el historial visible de la consola.

---

## 9. Sección de Configuración y Temas de Color

Al abrir **`⚙️ Configuración`**, los cambios se aplican al instante y **se guardan automáticamente**.

### 🎨 1. Los 8 Temas de Color (idénticos en Windows y Android)
1. **Esmeralda Cyber *(Predeterminado)***: oscuro profundo con acentos verde neón (`#00E676`) y azul cian (`#00B0FF`).
2. **Océano Ártico *(Azul / Cian)***: azul marino profundo con acentos turquesa eléctrico y azul zafiro.
3. **Amatista Neón *(Púrpura / Synth)***: estética *synthwave* violeta oscuro con acentos púrpura neón y magenta.
4. **Carmesí Gaming *(Rojo / Gaming)***: negro obsidiana de alto contraste con acentos rojo rubí y naranja.
5. **Solar Dorado *(Ámbar / Oro)***: carbón titanio con acentos en oro cálido y ámbar.
6. **Modo Claro Cristal *(Modo Claro)***: interfaz luminosa con tarjetas blancas y acentos verde esmeralda y azul.
7. **Gris Oscuro *(Gris / Grafito)***: tonos grafito y pizarra con acentos plata y acero.
8. **Gris Claro *(Gris / Plata)***: tonos gris perla y aluminio suave para reducir el cansancio visual.

### 🧠 2. Automatización y Preferencias
- **Liberar RAM automáticamente cuando supere el umbral** (Windows y Android 13 o anterior): tras cada recorte espera a que la RAM baje 5 puntos por debajo del umbral y, si el recorte no la baja de forma duradera, alarga la espera entre recortes de 60 segundos hasta 30 minutos.
- **Umbral de disparo de uso de RAM (`65%` a `95%`)**: `85%` por defecto.
- **Purgar la Standby List al usar 'Optimizar Todo (1-Clic)'** *(Windows)*: desactivada por defecto y no recomendada. Si la usabas en una versión anterior, se desactivó una vez al actualizar; puedes volver a activarla.
- **Purgar caché de RAM en espera al usar 'Optimizar Todo (1-Clic)'** *(Android 13 o anterior)*: incluye la purga de apps de usuario en caché en el 1-Clic.
- **Vaciar caché DNS al limpiar caché** *(Windows)*: ejecuta `ipconfig /flushdns` junto con la limpieza de temporales.
- **Frecuencia de actualización de la telemetría**: **`⚡ 0.5s`** (rápido), **`⏱️ 1.0s`** (estándar) o **`🍃 2.0s`** (ahorro de energía).
- **Persistencia local**:
  - **En Windows**: `%LocalAppData%\SylverOptimizer\settings.json`.
  - **En Android**: `SharedPreferences` privadas de la aplicación (`sylver_optimizer_settings`).
- **Botón `🔄 Restaurar Predeterminados` / `🔄 Restaurar`**: vuelve al tema *Esmeralda Cyber* y a todos los valores de fábrica.

---

## 10. Preguntas Frecuentes y Consejos de Uso (FAQ)

### ❓ ¿Se cerrará algún programa o perderé mis datos al pulsar "Liberar RAM"?
- **En Windows:** **no**. `EmptyWorkingSet` no cierra aplicaciones ni borra documentos; solo saca páginas del conjunto de trabajo, que vuelven a cargarse cuando el programa las necesita.
- **En Android 13 o anterior:** `killBackgroundProcesses` solo cierra procesos en segundo plano; la app que ves en pantalla y tus datos guardados no se tocan. La app cerrada tardará un poco más en abrir la próxima vez.

### ❓ ¿Por qué la "RAM liberada" a veces es pequeña o cero?
Porque es una medición real del aumento de memoria disponible. La caché en espera ya contaba como disponible, y las páginas recortadas que tenían cambios sin guardar en disco no pasan a estar disponibles de inmediato. Que la cifra sea pequeña no es un error.

### ❓ ¿Por qué en Android 14 o superior no aparecen "Liberar RAM" ni "Auto-RAM"?
Desde Android 14, el sistema solo deja que una app cierre sus propios procesos. Android administra la memoria de las demás apps y la libera cuando la necesita. Para cerrar una app concreta, usa el botón **`Ajustes`** de la lista y elige *Forzar detención*.

### ❓ ¿Por qué Android muestra la frecuencia de CPU y no el uso?
Desde Android 8, las apps no pueden leer el uso real del procesador (`/proc/stat`). La frecuencia media respecto del máximo es el dato real más cercano disponible. Si el dispositivo tampoco permite leerla, verás `N/D`.

### ❓ ¿Para qué sirve el botón "🛡️ Acceso a Uso" en Android?
Por privacidad, Android solo deja saber qué apps se usaron recientemente si autorizas el permiso **Acceso a datos de uso (`PACKAGE_USAGE_STATS`)**. SylverOptimizer lo usa para la lista de apps usadas recientemente.

### ❓ ¿Por qué la limpieza no borra todos los archivos temporales?
Para no romper nada: solo borra archivos con más de 7 días (un temporal reciente puede seguir haciendo falta, por ejemplo a un instalador pendiente de reinicio) y omite los que están en uso o son de solo lectura. Tampoco toca `C:\Windows\Prefetch`, que Windows usa para que las apps arranquen más rápido.

### ❓ ¿Qué significa "Swap / ZRAM" en Android?
La mayoría de los dispositivos Android reservan un bloque de memoria comprimida llamado **ZRAM** para guardar páginas poco usadas. Ver `Swap / ZRAM` te indica cuánto está usando el dispositivo esa memoria virtual, igual que `Commit (Pag.)` en Windows.

### ❓ ¿Cuándo conviene "Purgar Caché RAM (Standby)" en Windows?
Casi nunca. La *Standby List* es la caché de disco de Windows y ya cuenta como memoria disponible; vaciarla obliga a releer datos del disco. Solo tiene sentido para pruebas puntuales, como medir tiempos de carga en frío.
